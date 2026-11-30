package app.rly3h.mirelia.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TagResultTest {
    @Test
    fun mapsTextsAndNumbersByIndex() {
        val texts = arrayOf<String?>("Title", "Artist", "Album", "Album Artist", "Genre", "Shift_JIS")
        val numbers = longArrayOf(0, 1999, 7, 2, 215_000, 96_000, 2, 24, 1)

        assertEquals(
            TagResult(
                title = "Title", artist = "Artist", album = "Album", albumArtist = "Album Artist",
                genre = "Genre", year = 1999, trackNumber = 7, discNumber = 2,
                durationMs = 215_000, sampleRate = 96_000, channels = 2, bitDepth = 24,
                hasArtwork = true, legacyEncoding = "Shift_JIS",
            ),
            TagResult.from(texts, numbers),
        )
    }

    @Test
    fun missingValuesBecomeNullAndUnknownRateStaysZero() {
        val texts = arrayOfNulls<String>(NativeTags.TEXT_COUNT)
        val numbers = longArrayOf(0, -1, -1, -1, 1_000, 0, 0, -1, 0)

        val result = TagResult.from(texts, numbers)

        assertNull(result.title)
        assertNull(result.legacyEncoding)
        assertNull(result.year)
        assertNull(result.trackNumber)
        assertNull(result.discNumber)
        assertNull(result.bitDepth)
        assertEquals(0, result.sampleRate)
        assertEquals(0, result.channels)
        assertFalse(result.hasArtwork)
        assertEquals(1_000L, result.durationMs)
    }
}
