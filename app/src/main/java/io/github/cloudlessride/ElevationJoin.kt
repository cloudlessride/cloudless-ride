package io.github.cloudlessride

/**
 * Joins a ride's two altitude columns into one line on one scale.
 *
 * `elevation_m` is height above sea level, but only after GPS has set the level (about the first 20 good
 * fixes). `altitude_m` is the barometer's own height, steady but with its own zero. Taking whichever is present
 * mixes two scales and makes a jump (tens of metres) when the level is set, which looks like a climb.
 *
 * So before the level is set, the barometer heights are shifted by the difference at the first moment both
 * exist; later gaps in [cal] are filled the same way with the latest difference. Without any [cal] the
 * barometer line is used as it is (one scale throughout). Imported rides have both columns equal: no shift.
 */
object ElevationJoin {
    class Result(val elev: FloatArray, /** First index on the GPS-set level; > 0 means a settling stretch before it, -1 never set. */ val settledAt: Int)

    fun join(cal: FloatArray, raw: FloatArray): Result {
        val n = minOf(cal.size, raw.size)
        val k = (0 until n).firstOrNull { !cal[it].isNaN() && !raw[it].isNaN() }
        if (k == null) {
            // Never both: use whichever exists (all barometer, or all calibrated)
            return Result(FloatArray(n) { i -> if (!cal[i].isNaN()) cal[i] else raw[i] }, if ((0 until n).any { !cal[it].isNaN() }) 0 else -1)
        }
        val out = FloatArray(n)
        var offset = cal[k] - raw[k]
        for (i in 0 until n) {
            if (i >= k && !cal[i].isNaN()) {
                out[i] = cal[i]
                if (!raw[i].isNaN()) offset = cal[i] - raw[i]
            } else out[i] = if (raw[i].isNaN()) Float.NaN else raw[i] + offset
        }
        return Result(out, k)
    }
}
