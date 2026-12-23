package io.github.cloudlessride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two altitude columns become one line: no jump when GPS sets the level. */
class ElevationJoinTest {
    private val N = Float.NaN

    @Test fun settlingStretchIsShiftedOntoTheGpsLevel() {
        // Barometer says -10, -9, -8, -7; GPS level is set at index 2 (barometer + 40)
        val r = ElevationJoin.join(floatArrayOf(N, N, 32f, 33f), floatArrayOf(-10f, -9f, -8f, -7f))
        assertEquals(2, r.settledAt)
        assertEquals(30f, r.elev[0], 1e-4f); assertEquals(31f, r.elev[1], 1e-4f)
        assertEquals(32f, r.elev[2], 1e-4f); assertEquals(33f, r.elev[3], 1e-4f)
        for (i in 1 until 4) assertTrue("no jump", r.elev[i] - r.elev[i - 1] < 1.5f)
    }

    @Test fun neverSetUsesTheBarometerAsItIs() {
        val r = ElevationJoin.join(floatArrayOf(N, N, N), floatArrayOf(5f, 6f, 7f))
        assertEquals(-1, r.settledAt)
        assertEquals(6f, r.elev[1], 1e-4f)
    }

    @Test fun importedRideHasNoShift() {
        val r = ElevationJoin.join(floatArrayOf(100f, 101f), floatArrayOf(100f, 101f))
        assertEquals(0, r.settledAt)
        assertEquals(101f, r.elev[1], 1e-4f)
    }

    @Test fun laterGapUsesTheLatestDifference() {
        val r = ElevationJoin.join(floatArrayOf(50f, N, 52f), floatArrayOf(10f, 11f, 12f))
        assertEquals(51f, r.elev[1], 1e-4f)
    }

    @Test fun noReadingStaysEmpty() {
        val r = ElevationJoin.join(floatArrayOf(N, 20f), floatArrayOf(N, 0f))
        assertTrue(r.elev[0].isNaN())
    }
}
