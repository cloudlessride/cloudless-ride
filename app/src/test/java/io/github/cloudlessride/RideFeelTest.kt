package io.github.cloudlessride

import io.github.cloudlessride.RideFeel.Effort
import io.github.cloudlessride.RideFeel.Feel
import io.github.cloudlessride.RideFeel.Tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a ride felt: the stored value round-trips, clears to nothing, and survives damaged input. */
class RideFeelTest {

    @Test fun encodesAsInTheSpecAndReadsBack() {
        val f = Feel(Effort.STEADY, setOf(Tag.HOT, Tag.WINDY))
        val s = RideFeel.encode(f)
        assertEquals("{\"e\":\"STEADY\",\"t\":[\"WINDY\",\"HOT\"]}", s)   // tags in a fixed order
        assertEquals(f, RideFeel.decode(s))
        assertEquals("Steady (Windy, Hot)", f.line())
    }

    @Test fun effortOnlyAndTagsOnly() {
        assertEquals(Feel(Effort.VERY_HARD), RideFeel.decode(RideFeel.encode(Feel(Effort.VERY_HARD))))
        assertEquals(Feel(tags = setOf(Tag.TIRED)), RideFeel.decode(RideFeel.encode(Feel(tags = setOf(Tag.TIRED)))))
        assertEquals("Tired", Feel(tags = setOf(Tag.TIRED)).line())
    }

    @Test fun recoveryIsATagAndOlderValuesStillRead() {
        val f = Feel(Effort.EASY, setOf(Tag.RECOVERY, Tag.TIRED))
        assertEquals("{\"e\":\"EASY\",\"t\":[\"TIRED\",\"RECOVERY\"]}", RideFeel.encode(f))
        assertEquals(f, RideFeel.decode(RideFeel.encode(f)))
        assertEquals("Easy (Tired, Recovery)", f.line())
        // A value saved by 0.30 (no RECOVERY) reads the same as before
        assertEquals(Feel(Effort.HARD, setOf(Tag.WINDY)), RideFeel.decode("{\"e\":\"HARD\",\"t\":[\"WINDY\"]}"))
    }

    @Test fun clearingEverythingStoresNothing() {
        assertNull(RideFeel.encode(Feel()))
        assertNull(Feel().line())
        assertTrue(RideFeel.decode(null).isEmpty)
    }

    @Test fun damagedOrUnknownValuesAreIgnored() {
        assertTrue(RideFeel.decode("not json at all").isEmpty)
        assertTrue(RideFeel.decode("{\"e\":").isEmpty)
        assertEquals(Feel(Effort.HARD, setOf(Tag.STRONG)),
            RideFeel.decode("{\"e\":\"HARD\",\"t\":[\"STRONG\",\"SNOWY\",42],\"x\":1}"))
        assertEquals(Feel(tags = setOf(Tag.HOT)), RideFeel.decode("{ \"e\" : \"MAXIMAL\" , \"t\" : [ \"HOT\" ] }"))
    }
}
