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
 * Connects to one heart rate source (Fitbit Air or chest strap) and one speed/cadence
 * sensor (Magene S3+) using only the public Bluetooth standards.
 *
 * Power saving:
 * - Known sensors are reconnected by the Bluetooth chip itself (autoConnect), no scanning.
 * - Scanning happens only for sensors not found yet, and stops as soon as both are connected.
 * - Once connected, the link is set to low power mode (data only arrives about once a second).
 */
@SuppressLint("MissingPermission")
class BleSensors(private val ctx: Context, private val cb: Callback) {

    interface Callback {
        fun onHeartRate(bpm: Int)
        fun onCscData(value: ByteArray)
        fun onStatus(kind: String, connected: Boolean, text: String)
        fun onBattery(kind: String, percent: Int)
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
        const val HR = "hr"
        const val CSC = "csc"
        private const val FAST_SCAN_MS = 20_000L

        fun forget(ctx: Context) = ctx.getSharedPreferences("sensors", 0).edit().clear().apply()
    }

    private val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private val prefs = ctx.getSharedPreferences("sensors", 0)
    private val main = Handler(Looper.getMainLooper())
    private val ignored = mutableSetOf<String>()
    private val gatts = mutableMapOf<String, BluetoothGatt>()
    private val connected = mutableSetOf<String>()
    private var scanning = false
    private var running = false
    private val seen = mutableSetOf<String>()
    private val packets = mutableMapOf<String, Int>()
    private val subscribeRetried = mutableSetOf<String>()
    private val batteryTries = mutableMapOf<String, Int>()

    fun start() {
        running = true
        DebugLog.add("Bluetooth start, paired: hr=${prefs.getString(HR, "none")} csc=${prefs.getString(CSC, "none")}")
        if (adapter == null || !adapter.isEnabled) {
            cb.onStatus(HR, false, "Bluetooth off"); cb.onStatus(CSC, false, "Bluetooth off"); return
        }
        for (kind in listOf(HR, CSC)) {
            val saved = prefs.getString(kind, null)
            if (saved != null) connectKnown(kind, adapter.getRemoteDevice(saved))
            else cb.onStatus(kind, false, "searching")
        }
        startScanIfNeeded()
    }

    fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        stopScan()
        gatts.values.forEach { it.close() }
        gatts.clear(); connected.clear()
    }

    /**
     * Let the Bluetooth chip reconnect a paired sensor whenever it comes into range.
     * During a ride the app only ever connects to your paired sensors, so someone
     * else's sensor at a group ride can't take over. Use "Pair new sensors" to change them.
     */
    private fun connectKnown(kind: String, device: BluetoothDevice) {
        cb.onStatus(kind, false, "waiting for sensor")
        DebugLog.add("$kind: waiting for paired ${device.address}")
        gatts[kind] = device.connectGatt(ctx, true, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun startScanIfNeeded() {
        if (!running || scanning || (gatts.containsKey(HR) && gatts.containsKey(CSC))) return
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

    private fun accept(kind: String, address: String): Boolean {
        if (address in ignored || gatts.containsKey(kind)) return false
        // Only pair with a new sensor when none is paired for that kind.
        return prefs.getString(kind, null) == null
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device
            val uuids = result.scanRecord?.serviceUuids ?: emptyList()
            // The scan only reports devices announcing one of the two services.
            val looksCsc = uuids.contains(ParcelUuid(CSC_SERVICE))
            val looksHr = !looksCsc && uuids.contains(ParcelUuid(HR_SERVICE))
            if (seen.add(dev.address))
                DebugLog.add("seen ${dev.address} '${result.scanRecord?.deviceName}' rssi ${result.rssi} services ${uuids.joinToString { it.uuid.toString().substring(4, 8) }}")

            val kind = when {
                looksHr && accept(HR, dev.address) -> HR
                looksCsc && accept(CSC, dev.address) -> CSC
                else -> null
            } ?: return
            cb.onStatus(kind, false, "connecting")
            DebugLog.add("$kind: connecting to ${dev.address}")
            gatts[kind] = dev.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (gatts.containsKey(HR) && gatts.containsKey(CSC)) stopScan()
        }
    }

    private fun kindOf(g: BluetoothGatt) = gatts.entries.firstOrNull { it.value == g }?.key

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                val kind = kindOf(g) ?: run { g.close(); return@post }
                DebugLog.add("$kind: link state $newState (2=connected, 0=lost) status $status")
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connected.remove(kind)
                    subscribeRetried.remove(kind)
                    batteryTries.remove(kind)
                    g.close()
                    gatts.remove(kind)
                    if (!running) return@post
                    val saved = prefs.getString(kind, null)
                    if (saved == g.device.address) {
                        cb.onStatus(kind, false, "lost, reconnecting")
                        // Short pause, so repeated instant failures (error 133) can't spin.
                        val dev = g.device
                        main.postDelayed({
                            if (running && !gatts.containsKey(kind)) connectKnown(kind, dev)
                        }, 2000)
                    } else {
                        cb.onStatus(kind, false, "searching")
                        startScanIfNeeded()
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                val kind = kindOf(g) ?: return@post
                DebugLog.add("$kind: services status $status: ${g.services.joinToString { it.uuid.toString().substring(4, 8) }}")
                val service = g.getService(if (kind == HR) HR_SERVICE else CSC_SERVICE)
                val ch = service?.getCharacteristic(if (kind == HR) HR_MEASUREMENT else CSC_MEASUREMENT)
                if (ch == null) {
                    gatts.remove(kind); g.close()
                    val dev = g.device
                    if (prefs.getString(kind, null) == dev.address) {
                        // Your paired sensor: a discovery hiccup, just reconnect to it.
                        cb.onStatus(kind, false, "lost, reconnecting")
                        main.postDelayed({
                            if (running && !gatts.containsKey(kind)) connectKnown(kind, dev)
                        }, 2000)
                    } else {
                        // Not the device we wanted: skip it and keep looking. Only rule it out
                        // when discovery actually worked, a Bluetooth hiccup just means retry.
                        if (status == BluetoothGatt.GATT_SUCCESS && ignored.size < 64) ignored.add(dev.address)
                        cb.onStatus(kind, false, "searching")
                        startScanIfNeeded()
                    }
                    return@post
                }
                prefs.edit().putString(kind, g.device.address).apply()
                if (gatts.containsKey(HR) && gatts.containsKey(CSC)) stopScan()
                subscribe(kind, g, ch)
            }
        }

        // "Connected" is only shown once the sensor has confirmed it will send data.
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            main.post {
                val kind = kindOf(g) ?: return@post
                DebugLog.add("$kind: subscribe result $status (0 = ok)")
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    subscribeRetried.remove(kind)
                    connected.add(kind)
                    cb.onStatus(kind, true, "connected")
                    // Only now, with nothing else pending, switch the link to low power.
                    g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
                    readBattery(kind, g)
                } else {
                    retrySubscribe(kind, g, d.characteristic, status)
                }
            }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (ch.uuid != BATTERY_LEVEL) return
            val pct = if (status == BluetoothGatt.GATT_SUCCESS && value.isNotEmpty()) value[0].toInt() and 0xFF else null
            main.post {
                val kind = kindOf(g) ?: return@post
                DebugLog.add("$kind: battery ${pct ?: "read failed ($status)"}${if (pct != null) " %" else ""}")
                if (pct != null && pct in 0..100) cb.onBattery(kind, pct)
                // Check again later in the ride.
                main.postDelayed({ if (gatts[kind] == g && kind in connected) readBattery(kind, g) }, BATTERY_EVERY_MS)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            val v = value.copyOf()
            main.post {
                val kind = if (ch.uuid == HR_MEASUREMENT) HR else CSC
                val n = (packets[kind] ?: 0) + 1
                packets[kind] = n
                if (n <= 3 || n % 300 == 0) DebugLog.add("$kind: packet #$n  ${v.hex()}${if (kind == CSC) "  " + describeCsc(v) else ""}")
                when (ch.uuid) {
                    HR_MEASUREMENT -> parseHeartRate(v)?.let { if (it in 25..250) cb.onHeartRate(it) }
                    CSC_MEASUREMENT -> cb.onCscData(v)
                }
            }
        }
    }

    /**
     * Battery level, for sensors that offer the standard Battery service (the S3+ does).
     * The Fitbit Air doesn't offer it over Bluetooth; Google Health shows its battery.
     */
    private fun readBattery(kind: String, g: BluetoothGatt) {
        val ch = g.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_LEVEL)
        if (ch == null) { DebugLog.add("$kind: no battery service"); return }
        val r = g.readCharacteristic(ch)
        if (r) { batteryTries.remove(kind); return }
        // Bluetooth busy (often right after subscribing): try again shortly, a few times.
        val tries = (batteryTries[kind] ?: 0) + 1
        batteryTries[kind] = tries
        DebugLog.add("$kind: battery read not started, try $tries")
        if (tries <= 3) main.postDelayed({ if (gatts[kind] == g && kind in connected) readBattery(kind, g) }, 5000)
    }

    /** Ask the sensor to start sending its measurements. */
    private fun subscribe(kind: String, g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        val okLocal = g.setCharacteristicNotification(ch, true)
        val d = ch.getDescriptor(CCCD)
        if (d == null) { DebugLog.add("$kind: sensor has no subscribe switch"); cb.onStatus(kind, false, "no data switch"); return }
        val r = g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        DebugLog.add("$kind: subscribe requested (local $okLocal, request $r, 0 = ok)")
        cb.onStatus(kind, false, "subscribing")
        // If Android refused the request outright, no answer will ever come: retry ourselves.
        if (r != BluetoothStatusCodes.SUCCESS) retrySubscribe(kind, g, ch, r)
    }

    private fun retrySubscribe(kind: String, g: BluetoothGatt, ch: BluetoothGattCharacteristic, code: Int) {
        if (subscribeRetried.add(kind)) {
            main.postDelayed({ if (gatts[kind] == g) subscribe(kind, g, ch) }, 1000)
        } else {
            cb.onStatus(kind, false, "subscribe failed ($code)")
        }
    }

    /** Which mode the S3+ is in, from the flags of its message. */
    private fun describeCsc(v: ByteArray): String {
        if (v.isEmpty()) return "empty"
        val f = v[0].toInt()
        return when {
            f and 3 == 3 -> "speed+cadence data"
            f and 2 != 0 -> "cadence mode"
            f and 1 != 0 -> "SPEED mode (no cadence)"
            else -> "no data flags"
        }
    }
}
