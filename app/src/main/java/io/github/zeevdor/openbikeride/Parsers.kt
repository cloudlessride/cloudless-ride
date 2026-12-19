package io.github.zeevdor.openbikeride

import android.hardware.SensorManager
import kotlin.math.roundToInt

private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
private fun u32(b: ByteArray, i: Int): Long =
    (u16(b, i).toLong()) or (u16(b, i + 2).toLong() shl 16)

/** Bluetooth Heart Rate Measurement (0x2A37). */
fun parseHeartRate(v: ByteArray): Int? {
    if (v.size < 2) return null
    val flags = v[0].toInt()
    return if (flags and 0x01 == 0) v[1].toInt() and 0xFF
    else if (v.size >= 3) u16(v, 1) else null
}

/**
 * Bluetooth Cycling Speed and Cadence Measurement (0x2A5B).
 * The sensor sends running totals (crank turns, wheel turns) and the time of the
 * last event in 1/1024 s. Cadence and speed are worked out from the differences.
 */
class CscCalc(private val wheelCircumferenceM: Double = 2.105) {
    var cadence: Int? = null; private set
    var speedKmh: Double? = null; private set
    var crankSeen = false; private set
    var wheelSeen = false; private set

    private var lastCrankRevs = -1
    private var lastCrankTime = 0
    private var lastCrankChangeMs = 0L
    private var lastWheelRevs = -1L
    private var lastWheelTime = 0
    private var lastWheelChangeMs = 0L

    /** nowMs must come from SystemClock.elapsedRealtime(). */
    fun update(v: ByteArray, nowMs: Long) {
        if (v.isEmpty()) return
        val flags = v[0].toInt()
        var i = 1
        if (flags and 0x01 != 0 && v.size >= i + 6) {
            val revs = u32(v, i); val t = u16(v, i + 4); i += 6
            wheelSeen = true
            if (lastWheelRevs >= 0) {
                val dRev = (revs - lastWheelRevs) and 0xFFFFFFFFL
                val dT = (t - lastWheelTime) and 0xFFFF
                if (dRev > 0) {
                    // After a pause the sensor's 64 s timer may have wrapped: re-baseline
                    // on the first turn and calculate from the next one.
                    if (nowMs - lastWheelChangeMs <= WRAP_GUARD_MS && dRev < 100 && dT > 0)
                        speedKmh = dRev * wheelCircumferenceM / (dT / 1024.0) * 3.6
                    lastWheelChangeMs = nowMs
                }
            }
            lastWheelRevs = revs; lastWheelTime = t
        }
        if (flags and 0x02 != 0 && v.size >= i + 4) {
            val revs = u16(v, i); val t = u16(v, i + 2)
            crankSeen = true
            if (lastCrankRevs >= 0) {
                val dRev = (revs - lastCrankRevs) and 0xFFFF
                val dT = (t - lastCrankTime) and 0xFFFF
                if (dRev > 0) {
                    // Same 64 s wrap protection as for the wheel.
                    if (nowMs - lastCrankChangeMs <= WRAP_GUARD_MS && dRev < 20 && dT > 0) {
                        val rpm = dRev * 60.0 * 1024.0 / dT
                        if (rpm <= 200) cadence = rpm.roundToInt()
                    }
                    lastCrankChangeMs = nowMs
                }
            }
            lastCrankRevs = revs; lastCrankTime = t
        }
        decay(nowMs)
    }

    /** No new turn for 4 s means you stopped pedaling (or the wheel stopped). */
    fun decay(nowMs: Long) {
        if (crankSeen && nowMs - lastCrankChangeMs > STOP_MS) cadence = 0
        if (wheelSeen && nowMs - lastWheelChangeMs > STOP_MS) speedKmh = 0.0
    }

    private companion object {
        // The sensor's timer wraps every 64 s. Gaps shorter than this are measured
        // normally, so slow grinding on steep climbs (under 20 rpm) still counts.
        const val WRAP_GUARD_MS = 50_000L
        const val STOP_MS = 4_000L
    }
}

/** Climbing angle from the barometer: height change over the last ~40 m of road. */
class GradeCalc {
    var altitudeM: Double? = null; private set
    private val history = ArrayDeque<Pair<Double, Double>>() // distance, altitude

    fun onPressure(hPa: Float) {
        val alt = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, hPa).toDouble()
        val prev = altitudeM
        altitudeM = if (prev == null) alt else prev + 0.15 * (alt - prev) // ~1.5 s smoothing at 5 Hz
    }

    fun onTick(distanceM: Double): Double? {
        val alt = altitudeM ?: return null
        // Only add a point every 2 m of road, so a long stop doesn't wipe the history.
        if (history.isEmpty() || distanceM - history.last().first >= 2.0) history.addLast(distanceM to alt)
        while (history.size > 1 && distanceM - history.first().first > 100.0) history.removeFirst()
        val ref = history.lastOrNull { distanceM - it.first >= 40.0 } ?: return null
        val grade = (alt - ref.second) / (distanceM - ref.first) * 100.0
        return grade.coerceIn(-30.0, 30.0)
    }
}
