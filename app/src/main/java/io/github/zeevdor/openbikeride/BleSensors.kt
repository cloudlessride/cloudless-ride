package io.github.zeevdor.openbikeride

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.util.UUID

/**
 * Connects to the paired sensors during a ride, using only the public Bluetooth standards:
 * one heart rate source (Fitbit Air or chest strap), a cadence sensor and a speed sensor
 * (two Magene S3+, one in each mode, or one combined sensor in both roles).
 *
 * Power saving:
 * - Paired sensors are reconnected by the Bluetooth chip itself (autoConnect), no scanning.
 * - Scanning happens only when no heart rate or cadence sensor is paired yet, and stops once found.
 *   A speed sensor is only added on the Sensors screen, so a ride never picks up someone else's.
 * - Once connected, the link is set to low power mode (data only arrives about once a second).
 */
@SuppressLint("MissingPermission")
class BleSensors(private val ctx: Context, private val cb: Callback) {

    interface Callback {
        fun onHeartRate(bpm: Int)
        /** Speed/cadence data from one sensor; the service keeps one calculator per sensor. */
        fun onCscData(address: String, value: ByteArray)
        /** Status per role: SensorStore.HR, CAD or SPD. */
        fun onStatus(role: String, connected: Boolean, text: String)
        fun onBattery(role: String, percent: Int)
    }

    companion object {
        private fun uuid16(x: Int) = UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", x))
        val HR_SERVICE: UUID = uuid16(0x180D)
        val HR_MEASUREMENT: UUID = uuid16(0x2A37)
        val CSC_SERVICE: UUID = uuid16(0x1816)
        val CSC_MEASUREMENT: UUID = uuid16(0x2A5B)
        val CCCD: UUID = uuid16(0x2902)
        val BATTERY_SERVICE: UUID = uuid16(0x180F)
        val BATTERY_LEVEL: UUID = uuid16(0x2A19)
        private const val BATTERY_EVERY_MS = 20 * 60_000L
        private const val FAST_SCAN_MS = 20_000L
        // Kind of device, from its Bluetooth service
        private const val KIND_HR = "hr"
        private const val KIND_CSC = "csc"

        /** What a speed/cadence message carries, from its flags. */
        fun hasWheel(v: ByteArray) = v.isNotEmpty() && v[0].toInt() and 1 != 0
        fun hasCrank(v: ByteArray) = v.isNotEmpty() && v[0].toInt() and 2 != 0
    }

    private val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())
    private val ignored = mutableSetOf<String>()
    private val gatts = mutableMapOf<String, BluetoothGatt>()      // by address
    private val kinds = mutableMapOf<String, String>()             // address -> KIND_HR / KIND_CSC
    private val connected = mutableSetOf<String>()                 // addresses sending data
    private val roleChecked = mutableSetOf<String>()
    private var scanning = false
    private var running = false
    private val seen = mutableSetOf<String>()
    private val packets = mutableMapOf<String, Int>()
    private val subscribeRetried = mutableSetOf<String>()
    private val batteryTries = mutableMapOf<String, Int>()

    private fun roles(address: String) = SensorStore.rolesOf(ctx, address)
    private fun status(address: String, ok: Boolean, text: String) = roles(address).forEach { cb.onStatus(it, ok, text) }
    private fun short(a: String) = a.takeLast(5)

    fun start() {
        running = true
        SensorStore.migrate(ctx)
        DebugLog.add("Bluetooth start, paired: " + SensorStore.ROLES.joinToString { "$it=${SensorStore.address(ctx, it) ?: "none"}" })
        if (adapter == null || !adapter.isEnabled) {
            SensorStore.ROLES.forEach { cb.onStatus(it, false, if (it == SensorStore.SPD) "off" else "Bluetooth off") }
            return
        }
        val hr = SensorStore.address(ctx, SensorStore.HR)
        if (hr != null) connectKnown(hr, KIND_HR) else cb.onStatus(SensorStore.HR, false, "searching")
        val cad = SensorStore.address(ctx, SensorStore.CAD)
        val spd = SensorStore.address(ctx, SensorStore.SPD)
        if (cad != null) connectKnown(cad, KIND_CSC) else cb.onStatus(SensorStore.CAD, false, "searching")
        if (spd != null && spd != cad) connectKnown(spd, KIND_CSC)
        if (spd == null) cb.onStatus(SensorStore.SPD, false, "off")
        startScanIfNeeded()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        stopScan()
        gatts.values.forEach { it.close() }
        gatts.clear(); connected.clear(); kinds.clear()
    }

    /**
     * Let the Bluetooth chip reconnect a paired sensor whenever it comes into range.
     * During a ride the app only connects to your paired sensors (plus a first heart rate or
     * cadence sensor when none is paired yet), so someone else's sensor can't take over.
     */
    private fun connectKnown(address: String, kind: String) {
        if (gatts.containsKey(address)) return
        val device = try { adapter?.getRemoteDevice(address) } catch (_: Exception) { null } ?: return
        status(address, false, "waiting for sensor")
        DebugLog.add("${roles(address)}: waiting for paired ${short(address)}")
        kinds[address] = kind
        gatts[address] = device.connectGatt(ctx, true, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    /** A connected speed/cadence sensor that isn't in any role yet (waiting for its first data). */
    private fun pendingCsc() = gatts.keys.any { kinds[it] == KIND_CSC && roles(it).isEmpty() }
    private fun pendingHr() = gatts.keys.any { kinds[it] == KIND_HR }
    private fun wantHr() = SensorStore.address(ctx, SensorStore.HR) == null && !pendingHr()
    private fun wantCad() = SensorStore.address(ctx, SensorStore.CAD) == null && !pendingCsc()

    private fun startScanIfNeeded() {
        if (!running || scanning || !(wantHr() || wantCad())) return
        val scanner = adapter?.bluetoothLeScanner ?: return
        // Fast scan for 20 s, then a low duty cycle scan so a missing sensor
        // (for example the Air not sharing) doesn't drain the battery all ride.
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(scanFilters, settings, scanCallback)
        scanning = true
        DebugLog.add("scanning for heart rate / cadence sensors")
        main.postDelayed(slowDown, FAST_SCAN_MS)
    }

    private val slowDown = Runnable {
        if (!scanning) return@Runnable
        val scanner = adapter?.bluetoothLeScanner ?: return@Runnable
        try { scanner.stopScan(scanCallback) } catch (_: Exception) {}
        val slow = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        scanner.startScan(scanFilters, slow, scanCallback)
    }

    // Filtered scans keep working with the screen off (Android pauses unfiltered ones).
    private val scanFilters = listOf(
        ScanFilter.Builder().setServiceUuid(ParcelUuid(HR_SERVICE)).build(),
        ScanFilter.Builder().setServiceUuid(ParcelUuid(CSC_SERVICE)).build()
    )

    private fun stopScan() {
        if (!scanning) return
        main.removeCallbacks(slowDown)
        try { adapter?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}
        scanning = false
    }

    private fun stopScanIfDone() { if (!wantHr() && !wantCad()) stopScan() }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device
            val addr = dev.address
            val uuids = result.scanRecord?.serviceUuids ?: emptyList()
            // The scan only reports devices announcing one of the two services.
            val looksCsc = uuids.contains(ParcelUuid(CSC_SERVICE))
            val looksHr = !looksCsc && uuids.contains(ParcelUuid(HR_SERVICE))
            if (seen.add(addr))
                DebugLog.add("seen ${short(addr)} '${result.scanRecord?.deviceName}' rssi ${result.rssi} services ${uuids.joinToString { it.uuid.toString().substring(4, 8) }}")
            if (addr in ignored || gatts.containsKey(addr) || roles(addr).isNotEmpty()) return
            val kind = when {
                looksHr && wantHr() -> KIND_HR
                looksCsc && wantCad() -> KIND_CSC
                else -> return
            }
            if (kind == KIND_HR) cb.onStatus(SensorStore.HR, false, "connecting")
            else cb.onStatus(SensorStore.CAD, false, "connecting")
            DebugLog.add("$kind: connecting to new ${short(addr)}")
            kinds[addr] = kind
            gatts[addr] = dev.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            stopScanIfDone()
        }
    }

    /** Called on the main thread when a link ends or the device turned out to be the wrong kind. */
    private fun dropped(g: BluetoothGatt, address: String, wanted: Boolean) {
        connected.remove(address); subscribeRetried.remove(address); batteryTries.remove(address)
        roleChecked.remove(address)
        g.close(); gatts.remove(address)
        if (!running) return
        if (roles(address).isNotEmpty()) {
            status(address, false, "lost, reconnecting")
            // Short pause, so repeated instant failures (error 133) can't spin.
            val kind = kinds[address] ?: KIND_CSC
            main.postDelayed({ if (running && !gatts.containsKey(address) && roles(address).isNotEmpty()) connectKnown(address, kind) }, 2000)
        } else {
            kinds.remove(address)
            if (!wanted && ignored.size < 64) ignored.add(address)
            if (SensorStore.address(ctx, SensorStore.HR) == null) cb.onStatus(SensorStore.HR, false, "searching")
            if (SensorStore.address(ctx, SensorStore.CAD) == null) cb.onStatus(SensorStore.CAD, false, "searching")
            startScanIfNeeded()
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                val address = g.device.address
                if (gatts[address] !== g) { g.close(); return@post }
                DebugLog.add("${short(address)}: link state $newState (2=connected, 0=lost) status $status")
                if (newState == BluetoothProfile.STATE_CONNECTED) g.discoverServices()
                else if (newState == BluetoothProfile.STATE_DISCONNECTED) dropped(g, address, wanted = true)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                val address = g.device.address
                if (gatts[address] !== g) return@post
                val kind = kinds[address] ?: return@post
                DebugLog.add("${short(address)}: services status $status: ${g.services.joinToString { it.uuid.toString().substring(4, 8) }}")
                val service = g.getService(if (kind == KIND_HR) HR_SERVICE else CSC_SERVICE)
                val ch = service?.getCharacteristic(if (kind == KIND_HR) HR_MEASUREMENT else CSC_MEASUREMENT)
                if (ch == null) {
                    // Not the device we wanted: skip it. Only rule it out when discovery
                    // actually worked; a Bluetooth hiccup just means retry.
                    dropped(g, address, wanted = status != BluetoothGatt.GATT_SUCCESS)
                    return@post
                }
                // A new heart rate source is paired at once. A new speed/cadence sensor waits
                // for its first data, which tells whether it measures cadence or speed.
                if (kind == KIND_HR && roles(address).isEmpty()) {
                    SensorStore.set(ctx, SensorStore.HR, address, g.device.name)
                    stopScanIfDone()
                }
                subscribe(address, g, ch)
            }
        }

        // "Connected" is only shown once the sensor has confirmed it will send data.
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            main.post {
                val address = g.device.address
                if (gatts[address] !== g) return@post
                DebugLog.add("${short(address)}: subscribe result $status (0 = ok)")
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    subscribeRetried.remove(address)
                    connected.add(address)
                    status(address, true, "connected")
                    roles(address).forEach { SensorStore.noteSeen(ctx, it) }
                    // Only now, with nothing else pending, switch the link to low power.
                    g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
                    readBattery(address, g)
                } else {
                    retrySubscribe(address, g, d.characteristic, status)
                }
            }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (ch.uuid != BATTERY_LEVEL) return
            val pct = if (status == BluetoothGatt.GATT_SUCCESS && value.isNotEmpty()) value[0].toInt() and 0xFF else null
            main.post {
                val address = g.device.address
                if (gatts[address] !== g) return@post
                DebugLog.add("${short(address)}: battery ${pct ?: "read failed ($status)"}${if (pct != null) " %" else ""}")
                if (pct != null && pct in 0..100) roles(address).forEach {
                    cb.onBattery(it, pct); SensorStore.noteBattery(ctx, it, pct)
                }
                // Check again later in the ride.
                main.postDelayed({ if (gatts[address] === g && address in connected) readBattery(address, g) }, BATTERY_EVERY_MS)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            val v = value.copyOf()
            main.post {
                val address = g.device.address
                if (gatts[address] !== g) return@post
                val n = (packets[address] ?: 0) + 1
                packets[address] = n
                val isCsc = ch.uuid == CSC_MEASUREMENT
                if (n <= 3 || n % 300 == 0) DebugLog.add("${short(address)}: packet #$n  ${v.hex()}${if (isCsc) "  " + describeCsc(v) else ""}")
                when (ch.uuid) {
                    HR_MEASUREMENT -> parseHeartRate(v)?.let { if (it in 25..250) cb.onHeartRate(it) }
                    CSC_MEASUREMENT -> {
                        if (address !in roleChecked && !checkRole(g, address, v)) return@post
                        cb.onCscData(address, v)
                    }
                }
            }
        }
    }

    /**
     * On a speed/cadence sensor's first data: give a new sensor its role, or correct the
     * role of a paired one whose mode was changed (or the two S3+ were swapped).
     * Returns false if the sensor isn't wanted (dropped).
     */
    private fun checkRole(g: BluetoothGatt, address: String, v: ByteArray): Boolean {
        val wheel = hasWheel(v); val crank = hasCrank(v)
        if (!wheel && !crank) return true   // no data flags yet, look again next time
        roleChecked.add(address)
        val cad = SensorStore.address(ctx, SensorStore.CAD)
        val spd = SensorStore.address(ctx, SensorStore.SPD)
        val name = g.device.name
        val mine = roles(address)
        if (mine.isEmpty()) {
            // A new sensor found during a ride (only while no cadence sensor is paired).
            // Only one that measures cadence is taken; a speed-only sensor is paired on the
            // Sensors screen, so a ride never picks up someone else's.
            if (crank && cad == null) {
                SensorStore.set(ctx, SensorStore.CAD, address, name)
                if (wheel && spd == null) SensorStore.set(ctx, SensorStore.SPD, address, name)   // combined sensor
            } else {
                DebugLog.add("${short(address)}: not a cadence sensor, skipped"); dropped(g, address, wanted = false); return false
            }
            DebugLog.add("${short(address)}: paired as ${roles(address)}")
            // Subscribing happened before it had a role: record it now, and read the battery again
            // (the first read was dropped for lack of a role).
            roles(address).forEach { SensorStore.noteSeen(ctx, it) }
            readBattery(address, g)
        } else if (mine == listOf(SensorStore.CAD) && wheel && !crank) {
            // The cadence sensor now sends speed: its mode was changed.
            if (spd == null) SensorStore.move(ctx, SensorStore.CAD, SensorStore.SPD)
            else SensorStore.swap(ctx, SensorStore.CAD, SensorStore.SPD)
            DebugLog.add("${short(address)}: sends speed, moved to the speed role")
        } else if (mine == listOf(SensorStore.SPD) && crank && !wheel) {
            if (cad == null) SensorStore.move(ctx, SensorStore.SPD, SensorStore.CAD)
            else SensorStore.swap(ctx, SensorStore.SPD, SensorStore.CAD)
            DebugLog.add("${short(address)}: sends cadence, moved to the cadence role")
        } else return true
        // Roles changed: tell the service where each role stands now.
        announceAll()
        stopScanIfDone()
        startScanIfNeeded()
        return true
    }

    private fun announceAll() {
        for (role in SensorStore.ROLES) {
            val a = SensorStore.address(ctx, role)
            when {
                a != null && a in connected -> cb.onStatus(role, true, "connected")
                a != null -> cb.onStatus(role, false, "waiting for sensor")
                role == SensorStore.SPD -> cb.onStatus(role, false, "off")
                else -> cb.onStatus(role, false, "searching")
            }
            if (a != null) SensorStore.battery(ctx, role)?.let { if (a in connected) cb.onBattery(role, it) }
        }
    }

    /**
     * Battery level, for sensors that offer the standard Battery service (the S3+ does).
     * The Fitbit Air doesn't offer it over Bluetooth; Google Health shows its battery.
     */
    private fun readBattery(address: String, g: BluetoothGatt) {
        val ch = g.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_LEVEL)
        if (ch == null) { DebugLog.add("${short(address)}: no battery service"); return }
        if (g.readCharacteristic(ch)) { batteryTries.remove(address); return }
        // Bluetooth busy (often right after subscribing): try again shortly, a few times.
        val tries = (batteryTries[address] ?: 0) + 1
        batteryTries[address] = tries
        DebugLog.add("${short(address)}: battery read not started, try $tries")
        if (tries <= 3) main.postDelayed({ if (gatts[address] === g && address in connected) readBattery(address, g) }, 5000)
    }

    /** Ask the sensor to start sending its measurements. */
    private fun subscribe(address: String, g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        val okLocal = g.setCharacteristicNotification(ch, true)
        val d = ch.getDescriptor(CCCD)
        if (d == null) { DebugLog.add("${short(address)}: sensor has no subscribe switch"); status(address, false, "no data switch"); return }
        val r = g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        DebugLog.add("${short(address)}: subscribe requested (local $okLocal, request $r, 0 = ok)")
        status(address, false, "subscribing")
        // If Android refused the request outright, no answer will ever come: retry ourselves.
        if (r != BluetoothStatusCodes.SUCCESS) retrySubscribe(address, g, ch, r)
    }

    private fun retrySubscribe(address: String, g: BluetoothGatt, ch: BluetoothGattCharacteristic, code: Int) {
        if (subscribeRetried.add(address)) {
            main.postDelayed({ if (gatts[address] === g) subscribe(address, g, ch) }, 1000)
        } else {
            status(address, false, "subscribe failed ($code)")
        }
    }

    /** Which mode the S3+ is in, from the flags of its message. */
    private fun describeCsc(v: ByteArray): String = when {
        v.isEmpty() -> "empty"
        hasWheel(v) && hasCrank(v) -> "speed+cadence data"
        hasCrank(v) -> "cadence mode"
        hasWheel(v) -> "speed mode"
        else -> "no data flags"
    }
}
