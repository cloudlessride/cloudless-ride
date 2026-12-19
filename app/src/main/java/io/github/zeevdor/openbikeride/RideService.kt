package io.github.zeevdor.openbikeride

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Runs during a ride: reads sensors, updates the live screen, records once per second.
 * No wake lock: Bluetooth and GPS events wake the processor every second anyway.
 */
class RideService : Service(), BleSensors.Callback, LocationListener, SensorEventListener {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        private const val CHANNEL = "ride"
        // Wheel circumference, only used if the S3+ is switched to speed mode.
        // 29x2.25 front tyre is about 2.30 m. Best: measure one roll-out of the wheel.
        private const val WHEEL_CIRCUMFERENCE_M = 2.30
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var ble: BleSensors
    private var csc = CscCalc(WHEEL_CIRCUMFERENCE_M)
    private var grade = GradeCalc()
    private var file: RideFile? = null
    private val cadence = CadenceSamples()

    private var startElapsed = 0L
    private var lastTickElapsed = 0L
    private var nextTickAt = 0L
    private var hrBpm: Int? = null
    private var hrAt = 0L
    private var gpsSpeedKmh: Double? = null
    private var gpsAt = 0L
    private var lat: Double? = null
    private var lon: Double? = null
    private var cscConnected = false
    private var hrLinked = false
    private var hrBase = "off"
    private var cscBase = "off"
    private var cscAt = 0L
    private var hrLinkedAt = 0L
    private var cscLinkedAt = 0L
    private var gpsLogged = false
    private var rideName = ""
    private var distanceM = 0.0
    private var lastGrade: Double? = null
    private var stats = RideStats("", 0)
    private var elevation: Elevation? = null
    private var climbCheckedAt = 0L
    private var goalTracker: GoalTracker? = null
    private var seriesBuilder = RideSeries.Builder()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!RideState.recording) begin()
            ACTION_STOP -> if (RideState.recording) finish() else stopSelf()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun begin() {
        startForeground(
            1, buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )
        RideState.apply {
            recording = true; heartRate = null; this.cadence = null; speedKmh = null
            gradePct = null; distanceM = 0.0; elapsedS = 0; message = "Recording"
        }
        DebugLog.enabled = getSharedPreferences("app", 0).getBoolean("debug", false)
        DebugLog.reset()
        DebugLog.add("Open Bike Ride ${AppInfo.version(this)}, Android ${android.os.Build.VERSION.RELEASE}")
        rideName = "ride_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmm"))
        val name = "$rideName.csv"
        file = try { RideFile(this, name) } catch (e: Exception) { DebugLog.add("CSV file failed: ${e.message}"); null }
        DebugLog.add(if (file != null) "recording to Downloads/OpenBikeRide/$name" else "recording WITHOUT a file")
        file?.line("time,elapsed_s,heart_rate,cadence_rpm,speed_kmh,speed_source,distance_m,altitude_m,grade_pct,lat,lon,elevation_m")
        getSharedPreferences("app", 0).edit().putString("lastRide", file?.uri?.toString()).apply()

        // Fresh start for every ride, even if the service is reused.
        csc = CscCalc(WHEEL_CIRCUMFERENCE_M); grade = GradeCalc()
        distanceM = 0.0; lastGrade = null
        hrBpm = null; hrAt = 0; gpsSpeedKmh = null; gpsAt = 0
        lat = null; lon = null; cscConnected = false
        hrLinked = false; cscAt = 0; gpsLogged = false
        cadence.clear()
        stats = RideStats(rideName, System.currentTimeMillis())
        RideState.summary = null; RideState.hrBattery = null; RideState.cscBattery = null

        elevation?.close()
        elevation = Elevation(this)
        RideState.elevationM = null

        // Route reference, if one is loaded
        val route = RouteStore.load(this)
        RideState.route = route
        RideState.matcher = route?.let { RouteMatcher(it) }
        RideState.track.clear()
        RideState.posX = Float.NaN; RideState.posY = Float.NaN
        RideState.nextClimb = null; RideState.routeSummary = null

        // Goals: the ones set on the Goals screen (kept from the last ride)
        val goalSet = GoalStore.current(this).copy()
        goalTracker = if (goalSet.active.isNotEmpty()) GoalTracker(goalSet) else null
        RideState.goals = goalTracker?.progress(stats).orEmpty(); RideState.movingS = 0   // labels show at once
        RideState.banner = null; RideState.goalSummary = null
        RideState.goalLines = emptyList(); RideState.series = null
        seriesBuilder = RideSeries.Builder()
        DebugLog.add("goals: ${goalSet.shortText().ifEmpty { "none" }}")
        originLat = Double.NaN; originLon = Double.NaN
        DebugLog.add(if (route != null) "route: ${route.name}, ${"%.1f".format(route.totalM / 1000)} km" else "no route loaded")

        startElapsed = SystemClock.elapsedRealtime()
        lastTickElapsed = startElapsed
        // Handler timing runs on uptimeMillis, a different clock than elapsedRealtime.
        // Mixing them scheduled the tick ~20 minutes late (bug in 0.5).
        nextTickAt = SystemClock.uptimeMillis() + 1000

        ble = BleSensors(this, this)
        ble.start()

        // GPS once per second at full accuracy (the Pixel 7 uses dual-frequency GPS when available).
        val request = LocationRequest.Builder(1000L)
            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(1000L)
            .build()
        getSystemService(LocationManager::class.java)
            .requestLocationUpdates(LocationManager.GPS_PROVIDER, request, mainExecutor, this)

        // Barometer 5 times a second, delivered in batches so the processor can sleep in between.
        val sm = getSystemService(SensorManager::class.java)
        val baro = sm.getDefaultSensor(Sensor.TYPE_PRESSURE)
        baro?.let { sm.registerListener(this, it, 200_000, 1_000_000) }
        DebugLog.add(if (baro != null) "barometer on" else "no barometer, climb not available")

        handler.postAtTime(tick, nextTickAt)
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val wall = System.currentTimeMillis()
            val dt = (now - lastTickElapsed) / 1000.0
            lastTickElapsed = now
            csc.decay(now)

            // Speed: wheel sensor if present, otherwise GPS.
            val speed: Double?; val source: String
            if (cscConnected && csc.wheelSeen) { speed = csc.speedKmh; source = "wheel" }
            else if (now - gpsAt < 3000) { speed = gpsSpeedKmh; source = "GPS" }
            else { speed = null; source = "" }

            if (speed != null && speed > 1.0) distanceM += speed / 3.6 * dt
            val g = grade.onTick(distanceM)
            if (speed != null && speed > 3.0 && g != null) lastGrade = g

            val cad = if (cscConnected && csc.crankSeen) csc.cadence else null
            val hr = if (now - hrAt < 5000) hrBpm else null
            val elapsed = (now - startElapsed) / 1000

            RideState.heartRate = hr
            RideState.cadence = cad
            RideState.speedKmh = speed
            RideState.speedSource = source
            RideState.distanceM = distanceM
            RideState.gradePct = lastGrade
            RideState.elapsedS = elapsed
            elevation?.update(grade.altitudeM)
            RideState.elevationM = elevation?.metres
            // Tell apart "connected and sending" from "connected but silent".
            // 5 s grace after connecting, so there's no false warning before the first packet.
            RideState.hrStatus = if (hrLinked && now - maxOf(hrAt, hrLinkedAt) > 5000) "connected, no data" else hrBase
            RideState.cscStatus = if (cscConnected && now - maxOf(cscAt, cscLinkedAt) > 5000) "connected, no data" else cscBase

            file?.line(buildString {
                append(Instant.ofEpochMilli(wall)).append(',').append(elapsed).append(',')
                append(hr ?: "").append(',').append(cad ?: "").append(',')
                append(speed?.let { f2(it) } ?: "").append(',').append(source).append(',')
                append(f1(distanceM)).append(',')
                append(grade.altitudeM?.let { f1(it) } ?: "").append(',')
                append(lastGrade?.let { f1(it) } ?: "").append(',')
                append(lat ?: "").append(',').append(lon ?: "").append(',')
                append(RideState.elevationM?.let { f1(it) } ?: "")
            })
            if (elapsed % 15 == 0L) file?.flush()
            if (cad != null) cadence.add(wall, cad)
            stats.add(elapsed, hr, cad, speed, distanceM, grade.altitudeM)
            seriesBuilder.add(elapsed, hr, cad, speed, RideState.elevationM ?: grade.altitudeM, lat, lon)
            RideState.movingS = stats.movingSeconds
            goalTracker?.let { gt ->
                gt.update(stats, cad)?.let { (msg, pattern) ->
                    vibrate(pattern)
                    RideState.banner = msg; RideState.bannerUntil = now + 10_000
                    DebugLog.add("goal: $msg")
                }
                RideState.goals = gt.progress(stats)
            }

            // Fixed 1 s schedule that doesn't drift.
            val up = SystemClock.uptimeMillis()
            nextTickAt += 1000
            if (nextTickAt <= up) nextTickAt = up + 1000
            handler.postAtTime(this, nextTickAt)
        }
    }

    private fun f1(x: Double) = String.format(Locale.US, "%.1f", x)
    private fun f2(x: Double) = String.format(Locale.US, "%.2f", x)

    private fun finish() {
        handler.removeCallbacks(tick)
        stopSensors()
        RideState.recording = false
        file?.flush()   // a last write error shows up here, not hidden inside close()
        val csvSaved = file?.ok == true
        file?.close(); file = null
        val savedText = if (csvSaved) "Ride saved to Downloads/OpenBikeRide."
                        else "Warning: the ride file could NOT be saved (storage problem)."
        DebugLog.add("ride stopped")
        stats.hrBattery = RideState.hrBattery; stats.cscBattery = RideState.cscBattery
        goalTracker?.let { gt ->
            val ps = gt.progress(stats)
            stats.goalsMet = ps.count { it.done }; stats.goalsTotal = ps.size
            RideState.goalSummary = ps.joinToString("\n") { (if (it.done) "\u2713 " else "\u2717 ") + GoalTracker.label(it) }
            RideState.goalLines = ps.map { it.done to GoalTracker.label(it) }
        }
        RideState.matcher?.let { m ->
            RideState.routeSummary = String.format(java.util.Locale.US,
                "Route %s: %.1f of %.1f km ridden along it (%d%%)",
                m.route.name, m.coveredM / 1000, m.route.totalM / 1000,
                (m.coveredM * 100 / m.route.totalM).toInt().coerceAtMost(100))
        }
        RideState.series = seriesBuilder.finish(stats.seconds)
        RideState.summary = stats
        try { HistoryStore.append(this, stats) } catch (e: Exception) { DebugLog.add("history save failed: ${e.message}") }
        if (DebugLog.enabled) try {
            RideFile(this, "${rideName}_debug.txt", "text/plain").apply { line(DebugLog.all()); close() }
        } catch (_: Exception) {}
        RideState.message = "$savedText Sending cadence..."
        val samples = cadence.copy()
        cadence.clear()
        HealthConnectWriter.writeCadence(this, samples) { result ->
            // If a new ride was started meanwhile, leave it running.
            if (!RideState.recording) {
                RideState.message = "$savedText $result"
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopSensors() {
        elevation?.close()
        if (::ble.isInitialized) ble.stop()
        getSystemService(LocationManager::class.java).removeUpdates(this)
        getSystemService(SensorManager::class.java).unregisterListener(this)
        RideState.hrStatus = "off"; RideState.cscStatus = "off"
        RideState.gpsAccuracyM = null   // GPS is off after Stop: grey, not a stale fix or "GPS lost"
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        if (RideState.recording) { stopSensors(); file?.close(); RideState.recording = false }
        super.onDestroy()
    }

    // Sensor callbacks
    override fun onHeartRate(bpm: Int) { hrBpm = bpm; hrAt = SystemClock.elapsedRealtime() }
    override fun onCscData(value: ByteArray) {
        cscAt = SystemClock.elapsedRealtime()
        csc.update(value, cscAt)
    }
    override fun onStatus(kind: String, connected: Boolean, text: String) {
        val now = SystemClock.elapsedRealtime()
        if (kind == BleSensors.HR) {
            if (connected && !hrLinked) hrLinkedAt = now
            hrLinked = connected; hrBase = text; RideState.hrStatus = text
        } else {
            if (connected && !cscConnected) cscLinkedAt = now
            cscConnected = connected; cscBase = text; RideState.cscStatus = text
        }
    }
    override fun onBattery(kind: String, percent: Int) {
        if (kind == BleSensors.HR) RideState.hrBattery = percent else RideState.cscBattery = percent
    }
    override fun onLocationChanged(location: Location) {
        if (location.hasAccuracy()) RideState.gpsFix(location.accuracy)
        // Speed measured by the GPS chip itself (Doppler), quicker than position differences.
        // Readings the chip itself marks as unreliable are skipped.
        val reliable = !location.hasSpeedAccuracy() || location.speedAccuracyMetersPerSecond < 1.5f
        if (location.hasSpeed() && reliable) {
            gpsSpeedKmh = location.speed * 3.6
            gpsAt = SystemClock.elapsedRealtime()
        }
        lat = location.latitude; lon = location.longitude
        elevation?.let { el ->
            el.onLocation(location) { msl -> handler.post { el.onMsl(msl, grade.altitudeM) } }
        }
        if (!gpsLogged) { gpsLogged = true; DebugLog.add("first GPS fix, accuracy ${location.accuracy.toInt()} m") }
        trackAndMatch(location)
    }
    /** Your track and your place relative to the route (live reference only; the CSV records the ride). */
    private var originLat = Double.NaN
    private var originLon = Double.NaN
    private fun trackAndMatch(loc: Location) {
        if (loc.accuracy > 25f) return
        val route = RideState.route
        val x: Float; val y: Float
        if (route != null) { x = route.toX(loc.longitude); y = route.toY(loc.latitude) }
        else {
            if (originLat.isNaN()) { originLat = loc.latitude; originLon = loc.longitude }
            x = ((loc.longitude - originLon) * Math.cos(Math.toRadians(originLat)) * 111_320.0).toFloat()
            y = ((loc.latitude - originLat) * 110_540.0).toFloat()
        }
        val t = RideState.track
        val moved = t.size < 2 || Math.hypot((x - t[t.size - 2]).toDouble(), (y - t[t.size - 1]).toDouble()) >= 10
        if (moved) { t.add(x); t.add(y) }
        val heading = if (loc.hasBearing() && loc.speed > 1.5f) loc.bearing else null
        if (heading != null) RideState.headingDeg = heading
        RideState.posX = x; RideState.posY = y

        val m = RideState.matcher ?: return
        m.update(x, y, heading, if (loc.hasSpeed()) loc.speed else 0f, loc.accuracy, SystemClock.elapsedRealtime())
        when (m.event) {
            RouteMatcher.State.OFF -> vibrate(longArrayOf(0, 300, 150, 300))
            RouteMatcher.State.DONE -> vibrate(longArrayOf(0, 150))
            else -> {}
        }
        m.event = null
        val now = SystemClock.elapsedRealtime()
        if (now - climbCheckedAt > 10_000) { climbCheckedAt = now; RideState.nextClimb = m.nextClimb() }
    }

    private fun vibrate(pattern: LongArray) {
        try {
            getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
                ?.vibrate(android.os.VibrationEffect.createWaveform(pattern, -1))
        } catch (_: Exception) {}
    }

    override fun onSensorChanged(event: SensorEvent) { grade.onPressure(event.values[0]) }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Ride recording", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Ride recording")
            .setContentText("Heart rate, cadence, speed and climb")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}
