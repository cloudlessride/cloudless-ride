package io.github.cloudlessride

/** Live values shared between the recording service and the screen. */
object RideState {
    @Volatile var recording = false
    @Volatile var heartRate: Int? = null
    @Volatile var cadence: Int? = null
    @Volatile var speedKmh: Double? = null
    @Volatile var speedSource = ""
    @Volatile var gradePct: Double? = null
    @Volatile var elevationM: Double? = null
    /** Latest GPS fix: accuracy in metres (Android's estimate, about 68% confidence) and when. */
    @Volatile var gpsAccuracyM: Float? = null
    @Volatile var gpsFixAt = 0L            // elapsedRealtime
    /** When each Bluetooth sensor last sent data (elapsedRealtime, 0 = none yet this ride); shown in the sensor details. */
    @Volatile var hrAtMs = 0L
    @Volatile var cscAtMs = 0L
    @Volatile var spdAtMs = 0L
    /** Called with every GPS fix, from the ride service or the pre-ride warm-up. */
    fun gpsFix(accuracyM: Float) { gpsAccuracyM = accuracyM; gpsFixAt = android.os.SystemClock.elapsedRealtime() }

    // Route reference (only when a route is loaded). All in the route's metres.
    @Volatile var route: Route? = null
    /** The ride whose summary the rider closed. Kept here, not on the screen, so Android rebuilding the screen can't bring it back. */
    @Volatile var summaryClosedFor: String? = null
    @Volatile var matcher: RouteMatcher? = null
    /** Your actual track this ride: x, y pairs every ~10 m. */
    val track = FloatList()
    @Volatile var posX = Float.NaN
    @Volatile var posY = Float.NaN
    @Volatile var nextClimb: Pair<Float, Float>? = null
    // Goals for this ride
    @Volatile var goals: List<GoalProgress> = emptyList()
    @Volatile var movingS = 0L
    /** Climbed so far (m) and average heart rate, for the extra tiles. */
    @Volatile var climbM = 0.0
    @Volatile var hrAvg: Int? = null
    @Volatile var banner: String? = null
    @Volatile var bannerUntil = 0L          // elapsedRealtime
    @Volatile var goalSummary: String? = null
    @Volatile var goalLines: List<Pair<Boolean, String>> = emptyList()
    /** 10-second picture of the ride, for the visual summary. */
    @Volatile var series: RideSeries? = null

    /** Route line for the summary, set at Stop. */
    @Volatile var routeSummary: String? = null
    @Volatile var distanceM = 0.0
    @Volatile var elapsedS = 0L
    @Volatile var hrStatus = "off"
    @Volatile var cscStatus = "off"        // the cadence sensor
    @Volatile var spdStatus = "off"        // the speed sensor, if one is paired
    @Volatile var spdPaired = false
    @Volatile var spdBattery: Int? = null
    /** The bike of the current or last ride, and the wheel size check after Stop. */
    @Volatile var bikeName = ""
    @Volatile var wheelCheck: WheelCheck? = null
    @Volatile var message = ""
    @Volatile var hrBattery: Int? = null
    @Volatile var cscBattery: Int? = null
    /** Totals of the ride that just ended, shown as the summary. */
    @Volatile var summary: RideStats? = null
}

/** Wheel distance compared with GPS distance over one ride (percent: + means the wheel reads long). */
data class WheelCheck(val bikeId: String, val bikeName: String, val currentMm: Int, val suggestedMm: Int,
                      val percent: Double, val gpsM: Double)

/** Growable list of floats without boxing (the track can reach thousands of points). */
class FloatList {
    @Volatile private var a = FloatArray(1024)
    @Volatile var size = 0; private set
    @Synchronized fun add(v: Float) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
    @Synchronized fun clear() { size = 0 }
    operator fun get(i: Int) = a[i]
}
