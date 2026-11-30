package app.rly3h.mirelia.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackResolverTest {
    private fun items(vararg ids: String) = ids.map { MediaItem.Builder().setMediaId(it).build() }

    private fun start(ids: List<String>, resolved: List<MediaItem>, index: Int, positionMs: Long = 5000) =
        withStart(ids, resolved, index, positionMs).let { it.startIndex to it.startPositionMs }

    @Test
    fun startIsKeptWhenNothingIsDropped() {
        assertEquals(2 to 5000L, start(listOf("a", "b", "c"), items("a", "b", "c"), 2))
    }

    @Test
    fun startIndexShiftsPastDroppedItemsBeforeIt() {
        assertEquals(1 to 5000L, start(listOf("x", "a", "y", "b", "c"), items("a", "b", "c"), 3))
    }

    @Test
    fun droppedStartItemFallsToNextKeptItemFromItsDefaultPosition() {
        assertEquals(1 to C.TIME_UNSET, start(listOf("a", "x", "b"), items("a", "b"), 1))
    }

    @Test
    fun droppedStartItemAtTheEndClampsToLastKeptItem() {
        assertEquals(1 to C.TIME_UNSET, start(listOf("a", "b", "x"), items("a", "b"), 2))
    }

    @Test
    fun repeatedItemsAreMatchedInOrder() {
        assertEquals(1 to 5000L, start(listOf("a", "x", "a", "b"), items("a", "a", "b"), 2))
    }

    @Test
    fun unsetStartIndexStaysUnset() {
        assertEquals(C.INDEX_UNSET to C.TIME_UNSET, start(listOf("a", "x"), items("a"), C.INDEX_UNSET))
    }

    @Test
    fun emptyResultHasNoStart() {
        assertEquals(C.INDEX_UNSET to C.TIME_UNSET, start(emptyList(), emptyList(), 0))
    }
}
