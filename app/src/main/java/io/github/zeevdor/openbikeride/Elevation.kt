package io.github.zeevdor.openbikeride

import android.content.Context
import android.location.Location
import android.location.altitude.AltitudeConverter
import java.util.concurrent.Executors

/**
 * Elevation above sea level for the CLIMB cell.
 *
 * The barometer is very steady from second to second but doesn't know true sea level
 * (it shifts with the weather). GPS knows sea level but jumps around by several metres.
 * So: GPS sets the level (average of the first 20 good fixes), the barometer carries
 * every change, and GPS slowly corrects weather drift during the ride.
 */
class Elevation(private val ctx: Context) {
    var metres: Double? = null; private set
    var calibrated = false; private set

    private var offset: Double? = null
    private val samples = mutableListOf<Double>()
    private var lastGpsMsl: Double? = null
    private var fixCount = 0
    private val worker = Executors.newSingleThreadExecutor()
    private val converter by lazy { AltitudeConverter() }

    /** Every GPS fix. Converts GPS height to height above sea level in the background. */
    fun onLocation(loc: Location, onMsl: (Double) -> Unit) {
        fixCount++
        // Once the level is set, one check every 5 s is plenty.
        if (calibrated && fixCount % 5 != 0) return
        if (!loc.hasAltitude() || loc.accuracy > 20f) return
        if (loc.hasMslAltitude()) { onMsl(loc.mslAltitudeMeters); return }
        val copy = Location(loc)
        try {
            worker.execute {
                try {
                    converter.addMslAltitudeToLocation(ctx, copy)
                    if (copy.hasMslAltitude()) onMsl(copy.mslAltitudeMeters)
                } catch (_: Exception) { }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The ride just stopped and the worker is shut down: nothing to do.
        }
    }

    /** Main thread: a GPS sea-level height, with the barometer height at the same moment. */
    fun onMsl(msl: Double, baro: Double?) {
        lastGpsMsl = msl
        if (baro == null) return
        val diff = msl - baro
        val o = offset
        if (!calibrated) {
            samples.add(diff)
            if (samples.size >= 20) {
                offset = samples.sorted()[samples.size / 2]  // median: ignores odd jumps
                calibrated = true
                DebugLog.add("elevation set from GPS: offset ${"%.1f".format(offset)} m")
            }
        } else if (o != null) {
            offset = o + 0.02 * (diff - o)   // slow weather-drift correction
        }
    }

    /** Called once a second with the barometer height. */
    fun update(baro: Double?) {
        val o = offset
        metres = when {
            baro != null && o != null -> baro + o
            baro == null -> lastGpsMsl          // no barometer: plain GPS
            else -> null                        // still setting the level
        }
    }

    fun close() = worker.shutdownNow()
}
