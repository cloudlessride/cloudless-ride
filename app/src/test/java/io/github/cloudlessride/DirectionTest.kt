package io.github.cloudlessride

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Direction of travel: compass letters at every edge, any angle in, freshness. */
class DirectionTest {
    @After fun clear() = Direction.reset()

    @Test fun compassLettersAndEdges() {
        assertEquals("N", Direction.compass(0f))
        assertEquals("N", Direction.compass(22.4f))
        assertEquals("NE", Direction.compass(22.5f))
        assertEquals("E", Direction.compass(90f))
        assertEquals("S", Direction.compass(180f))
        assertEquals("W", Direction.compass(270f))
        assertEquals("NW", Direction.compass(337.4f))
        assertEquals("N", Direction.compass(337.5f))
        assertEquals("N", Direction.compass(359.9f))
    }

    @Test fun anyAngleIn() {
        // Negative and over 360 used to index outside the letters
        assertEquals("NW", Direction.compass(-30f))
        assertEquals("N", Direction.compass(-10f))
        assertEquals("E", Direction.compass(450f))
        assertEquals(330f, Direction.normalize(-30f), 1e-4f)
        assertEquals(0f, Direction.normalize(360f), 1e-4f)
        assertEquals("north-east", Direction.spoken(45f))
        assertEquals("RouteMatcher uses the same letters", "SW", RouteMatcher.compass(225f))
    }

    @Test fun freshForFiveSecondsThenKeptButStale() {
        assertFalse(Direction.known())
        Direction.update(400f, Direction.Source.GPS, 10_000)
        assertTrue(Direction.known())
        assertEquals(40f, Direction.deg, 1e-4f)
        assertTrue(Direction.fresh(14_999))
        assertFalse(Direction.fresh(15_000))
        assertTrue(Direction.known())          // the last direction stays, dimmed on the tile
        Direction.update(Float.NaN, Direction.Source.GPS, 20_000)
        assertEquals(40f, Direction.deg, 1e-4f)   // a missing reading changes nothing
        Direction.reset()
        assertFalse(Direction.known())
    }
}
