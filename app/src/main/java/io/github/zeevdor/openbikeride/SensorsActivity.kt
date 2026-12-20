package io.github.zeevdor.openbikeride

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Paired sensors (heart rate, cadence, speed) with battery and when last connected,
 * plus finding and pairing new ones. A new speed/cadence sensor is connected briefly:
 * its first data tells whether it is in cadence or speed mode.
 */
@SuppressLint("MissingPermission")
class SensorsActivity : Activity() {

    private val dp by lazy { resources.displayMetrics.density }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var body: LinearLayout
    private val adapter by lazy { getSystemService(BluetoothManager::class.java)?.adapter }

    // Finding
    private class Found(val address: String, var name: String?, val isCsc: Boolean, var rssi: Int)
    private val found = linkedMapOf<String, Found>()
    private var scanning = false
    private var pairing: BluetoothGatt? = null
    private var pairingStatus: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SensorStore.migrate(this)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(body)
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding((14 * dp).toInt(), b.top + (10 * dp).toInt(), (14 * dp).toInt(), b.bottom + (10 * dp).toInt())
                insets
            }
        })
        render()
    }

    override fun onPause() {
        super.onPause()
        stopScan(); cancelPairing()
        pairingStatus = null
        render()
    }

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        fontFeatureSettings = "tnum"
        setPadding(0, (3 * dp).toInt(), 0, (3 * dp).toInt())
    }

    private fun render() {
        body.removeAllViews()
        body.addView(text("\u2190 Back", 17f, Color.LTGRAY).apply {
            setPadding(0, (6 * dp).toInt(), (24 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener { finish() }
        })
        body.addView(text("SENSORS", 20f, bold = true))
        body.addView(text("Shared by all bikes. Speed sensor optional: without one, GPS gives speed.", 14f, Color.LTGRAY))

        val df = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.getDefault())
        for (role in SensorStore.ROLES) {
            val addr = SensorStore.address(this, role)
            body.addView(text(SensorStore.label(role).uppercase(Locale.US), 13f, Color.GRAY, bold = true).apply {
                setPadding(0, (14 * dp).toInt(), 0, 0)
            })
            if (addr == null) {
                body.addView(text(when (role) {
                    SensorStore.SPD -> "None. Speed comes from GPS."
                    else -> "None paired yet."
                }, 16f, Color.LTGRAY))
                continue
            }
            val shared = SensorStore.rolesOf(this, addr).size > 1
            body.addView(text((SensorStore.name(this, role) ?: "Sensor") + "  \u00B7  \u2026" + addr.takeLast(5) +
                (if (shared) "  (speed and cadence)" else ""), 16f))
            val bat = SensorStore.battery(this, role)?.let { "battery $it%" }
            val seen = SensorStore.seenMs(this, role).takeIf { it > 0 }?.let {
                "last connected " + Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(df)
            }
            body.addView(text(listOfNotNull(bat, seen).joinToString("  \u00B7  ").ifEmpty { "Not connected since pairing" },
                14f, Color.LTGRAY))
            if (role == SensorStore.SPD) BikeStore.active(this).let {
                body.addView(text("${it.name}: on the ${it.wheelLabel} wheel, ${it.circumferenceMm} mm (set in Bikes)", 14f, Color.LTGRAY))
            }
            body.addView(Button(this).apply {
                text = "Forget"
                setOnClickListener { SensorStore.forget(this@SensorsActivity, role); render() }
            })
        }

        body.addView(text("ADD A SENSOR", 13f, Color.GRAY, bold = true).apply { setPadding(0, (18 * dp).toInt(), 0, 0) })
        if (RideState.recording) {
            body.addView(text("Stop the ride to find new sensors.", 15f, Zones.AMBER))
            return
        }
        pairingStatus?.let { body.addView(text(it, 15f, Zones.AMBER)) }
        if (!scanning) {
            body.addView(text("Wake the sensor first: spin the crank or wheel. Fitbit Air: turn on heart rate sharing.", 14f, Color.LTGRAY))
            body.addView(Button(this).apply { text = "Find sensors"; setOnClickListener { startScan() } })
        } else {
            body.addView(text("Looking for sensors\u2026 tap one to pair it.", 14f, Color.LTGRAY))
            body.addView(Button(this).apply { text = "Stop looking"; setOnClickListener { stopScan(); render() } })
        }
        for (f in found.values.sortedByDescending { it.rssi }) {
            val roles = SensorStore.rolesOf(this, f.address)
            val kind = if (f.isCsc) "speed/cadence" else "heart rate"
            val already = if (roles.isNotEmpty()) "  (paired: ${roles.joinToString { SensorStore.label(it).lowercase(Locale.US) }})" else ""
            body.addView(text("${f.name ?: "Unnamed"}  \u00B7  $kind  \u00B7  \u2026${f.address.takeLast(5)}$already", 16f, Zones.BLUE).apply {
                setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
                isClickable = true
                setOnClickListener { pair(f) }
            })
        }
        body.addView(Button(this).apply {
            text = "Forget all sensors"
            setOnClickListener {
                AlertDialog.Builder(this@SensorsActivity)
                    .setMessage("Forget all paired sensors? The next ride pairs the first heart rate and cadence sensors it finds.")
                    .setPositiveButton("Forget all") { _, _ -> SensorStore.forgetAll(this@SensorsActivity); render() }
                    .setNegativeButton("Cancel", null).show()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (20 * dp).toInt()
        })
    }

    private fun permitted() = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        .all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun startScan() {
        if (!permitted()) return toast("Allow Nearby devices first (Settings > Apps > Open Bike Ride > Permissions).")
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return toast("Turn Bluetooth on first.")
        found.clear(); pairingStatus = null
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(BleSensors.HR_SERVICE)).build(),
            ScanFilter.Builder().setServiceUuid(ParcelUuid(BleSensors.CSC_SERVICE)).build())
        scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb)
        scanning = true
        main.postDelayed(scanTimeout, 30_000)
        render()
    }

    private val scanTimeout = Runnable { stopScan(); render() }

    private fun stopScan() {
        main.removeCallbacks(scanTimeout)
        if (!scanning) return
        try { adapter?.bluetoothLeScanner?.stopScan(scanCb) } catch (_: Exception) {}
        scanning = false
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val uuids = result.scanRecord?.serviceUuids ?: emptyList()
            val isCsc = uuids.contains(ParcelUuid(BleSensors.CSC_SERVICE))
            val name = result.scanRecord?.deviceName ?: result.device.name
            main.post {
                if (!scanning) return@post   // a late result after Stop or after tapping a sensor
                val f = found[result.device.address]
                if (f == null) { found[result.device.address] = Found(result.device.address, name, isCsc, result.rssi); render() }
                else { f.rssi = result.rssi; if (f.name == null) f.name = name }
            }
        }
    }

    private fun pair(f: Found) {
        stopScan()
        if (!f.isCsc) {
            SensorStore.set(this, SensorStore.HR, f.address, f.name)
            toast("Paired as your heart rate sensor.")
            found.clear(); render(); return
        }
        // Speed/cadence: connect and wait for its first data to see which mode it is in.
        cancelPairing()
        val device: BluetoothDevice = adapter?.getRemoteDevice(f.address) ?: return
        pairingStatus = "Connecting to ${f.name ?: "the sensor"}\u2026 spin the crank or the wheel."
        render()
        pairing = device.connectGatt(this, false, gattCb, BluetoothDevice.TRANSPORT_LE)
        main.postDelayed(pairTimeout, 20_000)
    }

    private val pairTimeout = Runnable {
        // onPause already cancels this; the guard is a second line of defence.
        if (isFinishing || isDestroyed) return@Runnable
        val g = pairing ?: return@Runnable
        val f = found[g.device.address]
        cancelPairing()
        // No data: ask instead.
        val roles = arrayOf("Cadence (on the crank)", "Speed (on the wheel hub)")
        AlertDialog.Builder(this)
            .setTitle("No data from the sensor. Use it for:")
            .setItems(roles) { _, i -> assign(g.device.address, f?.name, if (i == 0) listOf(SensorStore.CAD) else listOf(SensorStore.SPD)) }
            .setNegativeButton("Cancel", null)
            .show()
        pairingStatus = null; render()
    }

    private fun cancelPairing() {
        main.removeCallbacks(pairTimeout)
        pairing?.let { try { it.disconnect(); it.close() } catch (_: Exception) {} }
        pairing = null
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (pairing !== g) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) g.discoverServices()
                else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    cancelPairing(); pairingStatus = "Lost the sensor. Wake it and try again."; render()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                if (pairing !== g) return@post
                val ch = g.getService(BleSensors.CSC_SERVICE)?.getCharacteristic(BleSensors.CSC_MEASUREMENT)
                val d = ch?.getDescriptor(BleSensors.CCCD)
                if (ch == null || d == null) { cancelPairing(); pairingStatus = "That device doesn't send speed or cadence."; render(); return@post }
                g.setCharacteristicNotification(ch, true)
                g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            val wheel = BleSensors.hasWheel(value); val crank = BleSensors.hasCrank(value)
            if (!wheel && !crank) return
            main.post {
                if (pairing !== g) return@post
                val f = found[g.device.address]
                cancelPairing()
                val roles = when {
                    wheel && crank -> listOf(SensorStore.CAD, SensorStore.SPD)
                    crank -> listOf(SensorStore.CAD)
                    else -> listOf(SensorStore.SPD)
                }
                assign(g.device.address, f?.name, roles)
            }
        }
    }

    /** Pair the sensor in its role(s), replacing whatever was there. */
    private fun assign(address: String, name: String?, roles: List<String>) {
        // If this sensor was in the other role before (mode changed), clear that.
        for (r in listOf(SensorStore.CAD, SensorStore.SPD))
            if (r !in roles && SensorStore.address(this, r) == address) SensorStore.forget(this, r)
        roles.forEach { SensorStore.set(this, it, address, name) }
        pairingStatus = null
        found.clear()
        toast("Paired as your " + roles.joinToString(" and ") { SensorStore.label(it).lowercase(Locale.US) } + " sensor.")
        render()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
