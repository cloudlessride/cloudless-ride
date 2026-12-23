package io.github.cloudlessride

import org.junit.Assert.assertEquals
import org.junit.Test

/** Zone colouring of chart lines: segments split exactly at the band edges, gaps left open. */
class ZoneSplitTest {
    private fun t(vararg x: Float) = x

    @Test fun insideStaysOnePiece() {
        val p = ZoneSplit.pieces(t(0f, 10f), t(120f, 130f), 2, 110f, 140f)
        assertEquals(1, p.size)
    }

    @Test fun crossingBothEdgesMakesThreePieces() {
        // 100 to 160 over 60 s, band 110..140: crosses 110 at 10 s and 140 at 40 s
        val p = ZoneSplit.pieces(t(0f, 60f), t(100f, 160f), 2, 110f, 140f)
        assertEquals(3, p.size)
        assertEquals(10f, p[0].t1, 1e-4f); assertEquals(110f, p[0].v1, 1e-4f)
        assertEquals(40f, p[1].t1, 1e-4f); assertEquals(140f, p[1].v1, 1e-4f)
        assertEquals(60f, p[2].t1, 1e-4f)
    }

    @Test fun fallingThroughIsInTimeOrder() {
        val p = ZoneSplit.pieces(t(0f, 60f), t(160f, 100f), 2, 110f, 140f)
        assertEquals(3, p.size)
        assertEquals(20f, p[0].t1, 1e-4f); assertEquals(140f, p[0].v1, 1e-4f)
        assertEquals(50f, p[1].t1, 1e-4f); assertEquals(110f, p[1].v1, 1e-4f)
    }

    @Test fun gapsAreNotBridged() {
        val p = ZoneSplit.pieces(t(0f, 10f, 20f, 30f), t(120f, Float.NaN, 125f, 128f), 4, 110f, 140f)
        assertEquals(1, p.size)
        assertEquals(20f, p[0].t0, 1e-4f)
    }

    @Test fun touchingAnEdgeDoesNotSplit() {
        assertEquals(1, ZoneSplit.pieces(t(0f, 10f), t(110f, 100f), 2, 110f, 140f).size)
    }
}
