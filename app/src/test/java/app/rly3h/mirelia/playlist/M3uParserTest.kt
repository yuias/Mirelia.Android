package app.rly3h.mirelia.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {
    @Test
    fun bomStripped() {
        val entries = M3uParser.parse("\uFEFF#EXTM3U\n/music/a.mp3\n")
        assertEquals(listOf("/music/a.mp3"), entries.map { it.raw })

        val noHeader = M3uParser.parse("\uFEFF/music/a.mp3")
        assertEquals(listOf("/music/a.mp3"), noHeader.map { it.raw })
    }

    @Test
    fun crlfAndCrHandled() {
        val expected = listOf("a.mp3", "b.mp3", "c.mp3")
        assertEquals(expected, M3uParser.parse("a.mp3\r\nb.mp3\r\nc.mp3").map { it.raw })
        assertEquals(expected, M3uParser.parse("a.mp3\rb.mp3\rc.mp3\r").map { it.raw })
        assertEquals(expected, M3uParser.parse("a.mp3\nb.mp3\r\nc.mp3\n").map { it.raw })
    }

    @Test
    fun extinfTitleAndDuration() {
        val entries = M3uParser.parse(
            "#EXTM3U\n" +
                "#EXTINF:215,Artist - Title, Part 2\n" +
                "a.mp3\n" +
                "#EXTINF:-1,Stream\n" +
                "b.mp3\n" +
                "#EXTINF:12.7 tvg-id=\"x\",Attr\n" +
                "c.mp3\n" +
                "d.mp3\n",
        )
        assertEquals("Artist - Title, Part 2", entries[0].title)
        assertEquals(215, entries[0].durationSec)
        assertEquals("Stream", entries[1].title)
        assertNull(entries[1].durationSec)
        assertEquals(12, entries[2].durationSec)
        assertEquals("Attr", entries[2].title)
        // An EXTINF applies to the next entry only.
        assertNull(entries[3].title)
        assertNull(entries[3].durationSec)
    }

    @Test
    fun commentsAndBlanksIgnored() {
        val entries = M3uParser.parse("#EXTM3U\n# a comment\n\n   \n  a.mp3  \t\n#EXTALB:x\n\tb.mp3\n")
        assertEquals(listOf("a.mp3", "b.mp3"), entries.map { it.raw })
    }

    @Test
    fun lineNumbersPreserved() {
        val entries = M3uParser.parse("#EXTM3U\n\n#EXTINF:1,x\na.mp3\r\n\r\nb.mp3\rc.mp3")
        assertEquals(listOf(4, 6, 7), entries.map { it.lineNumber })
    }

    @Test
    fun malformedInputNeverThrows() {
        assertTrue(M3uParser.parse("").isEmpty())
        assertTrue(M3uParser.parse("\uFEFF").isEmpty())
        assertTrue(M3uParser.parse("#EXTINF:").isEmpty())
        val entries = M3uParser.parse("#EXTINF:99999999999999999999,\na\u0000.mp3\n#EXTINF:abc\nb.mp3")
        assertEquals(2, entries.size)
        assertNull(entries[0].durationSec)
        assertNull(entries[0].title)
        assertNull(entries[1].durationSec)
    }

    @Test
    fun overlongLinesAreSkippedButCounted() {
        val long = "x".repeat(M3uParser.MAX_LINE_CHARS + 1)
        val entries = M3uParser.parse("$long\na.mp3\n")
        assertEquals(listOf("a.mp3"), entries.map { it.raw })
        assertEquals(2, entries[0].lineNumber)
    }

    @Test
    fun entryCountIsCapped() {
        val text = buildString { repeat(M3uParser.MAX_ENTRIES + 10) { append("a.mp3\n") } }
        assertEquals(M3uParser.MAX_ENTRIES, M3uParser.parse(text).size)
    }
}
