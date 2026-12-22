package io.github.cloudlessride

import io.github.cloudlessride.RideIndex.FileInfo
import io.github.cloudlessride.RideIndex.Need
import io.github.cloudlessride.RideIndex.Row
import org.junit.Assert.assertEquals
import org.junit.Test

/** The ride index reads each ride file once, and again only when it changes (or the insight numbers are stale). */
class RideIndexTest {
    private val key = "1|115-130-80-95"
    private val file = FileInfo("ride", null, size = 1000, modified = 50)

    @Test fun newFileIsReadInFull() =
        assertEquals(Need.ALL, RideIndex.decide(null, file, key))

    @Test fun knownUnchangedFileIsNotRead() =
        assertEquals(Need.NOTHING, RideIndex.decide(Row(1000, 50, true, true, key), file, key))

    @Test fun changedFileKeepsItsSummaryButGetsNewNumbers() =
        assertEquals(Need.FEATURES, RideIndex.decide(Row(900, 50, true, true, key), file, key))

    @Test fun newZonesOrEngineMeanNewNumbersOnly() =
        assertEquals(Need.FEATURES, RideIndex.decide(Row(1000, 50, true, true, "1|110-125-80-95"), file, key))

    @Test fun unreadableFileIsNotTriedAgainUntilItChanges() {
        assertEquals(Need.NOTHING, RideIndex.decide(Row(1000, 50, false, false, null), file, key))
        assertEquals(Need.ALL, RideIndex.decide(Row(1000, 49, false, false, null), file, key))
    }

    @Test fun summaryFromHistoryWithoutFileDetailsIsReadOnceForNumbers() =
        // A ride moved over from history.csv: its summary stays (goals live only there), its numbers are worked out
        assertEquals(Need.FEATURES, RideIndex.decide(Row(null, null, true, true, null), file, key))

    @Test fun fileWithoutSummaryIsReadInFull() =
        assertEquals(Need.ALL, RideIndex.decide(Row(900, 50, true, false, key), file, key))
}
