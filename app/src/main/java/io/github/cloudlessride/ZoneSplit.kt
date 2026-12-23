package io.github.cloudlessride

/**
 * Cuts a line (times [t], values [v], NaN = no reading) into straight pieces that each lie wholly below,
 * inside or above the band [lo]..[hi], so a chart can colour each piece by zone. A segment that crosses
 * an edge is split at the crossing. Gaps (NaN) are not bridged.
 */
object ZoneSplit {
    data class Piece(val t0: Float, val v0: Float, val t1: Float, val v1: Float)

    fun pieces(t: FloatArray, v: FloatArray, n: Int, lo: Float, hi: Float): List<Piece> {
        val out = ArrayList<Piece>()
        for (i in 1 until n) {
            val a = v[i - 1]; val b = v[i]
            if (a.isNaN() || b.isNaN()) continue
            val ta = t[i - 1]; val tb = t[i]
            // Crossing points of the edges strictly inside the segment, in time order
            val cuts = ArrayList<Float>(2)
            for (edge in floatArrayOf(lo, hi)) {
                if ((a < edge && b > edge) || (a > edge && b < edge)) cuts.add((edge - a) / (b - a))
            }
            cuts.sort()
            var f0 = 0f
            for (f1 in cuts + 1f) {
                out.add(Piece(ta + (tb - ta) * f0, a + (b - a) * f0, ta + (tb - ta) * f1, a + (b - a) * f1))
                f0 = f1
            }
        }
        return out
    }
}
