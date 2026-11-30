package app.rly3h.mirelia.library

import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PathKeyTest {
    @Test
    fun nfdAndNfcEqual() {
        // Escapes keep the two forms distinct even if an editor re-normalizes the file.
        val nfc = "/Music/Caf\u00e9/Bj\u00f6rk.flac"
        val nfd = "/Music/Cafe\u0301/Bjo\u0308rk.flac"
        assertNotEquals(nfc, nfd)
        assertEquals(nfc, Normalizer.normalize(nfd, Normalizer.Form.NFC))
        assertEquals(PathKey.of(nfc), PathKey.of(nfd))
    }

    @Test
    fun backslashesNormalized() {
        val windows = "D:" + "\\Music\\Album\\01.flac"
        assertEquals("d:" + "/music/album/01.flac", PathKey.of(windows))
        assertEquals(PathKey.of("D:" + "/Music/Album/01.flac"), PathKey.of(windows))
    }

    @Test
    fun caseInsensitive() {
        assertEquals(PathKey.of("/Storage/Music/A.FLAC"), PathKey.of("/storage/music/a.flac"))
    }

    @Test
    fun dotSegmentsResolved() {
        assertEquals("/a/c", PathKey.of("/a/b/../c"))
        assertEquals("/a/b", PathKey.of("/a/./b/."))
        assertEquals("a/b", PathKey.of("./a/x/../b"))
    }

    @Test
    fun dotDotStopsAtAbsoluteRoot() {
        assertEquals("/a", PathKey.of("/../../a"))
    }

    @Test
    fun relativeKeepsLeadingDotDot() {
        assertEquals("../../a", PathKey.of("../x/../../a"))
    }

    @Test
    fun repeatedSlashesCollapsed() {
        assertEquals("/a/b/c", PathKey.of("/a//b///c"))
        assertEquals("/a/b", PathKey.of("\\a\\\\b"))
    }

    @Test
    fun trailingSlashStripped() {
        assertEquals("/a/b", PathKey.of("/a/b/"))
        assertEquals("/a/b", PathKey.of("/a/b//"))
        assertEquals("/a/b", PathKey.of("\\a\\b\\"))
    }

    @Test
    fun rootAndEmptyInput() {
        assertEquals("/", PathKey.of("/"))
        assertEquals("/", PathKey.of("//"))
        assertEquals("", PathKey.of(""))
        assertEquals("", PathKey.of("."))
    }

    @Test
    fun uncPrefixCollapsesToSingleSlash() {
        assertEquals("/host/share/a.flac", PathKey.of("\\\\Host\\Share\\a.flac"))
    }

    @Test
    fun segmentsSplitKey() {
        assertEquals(listOf("storage", "music", "a.flac"), PathKey.segments("/storage/music/a.flac"))
        assertEquals(listOf("a", "b"), PathKey.segments("a/b"))
        assertEquals(emptyList<String>(), PathKey.segments("/"))
        assertEquals(emptyList<String>(), PathKey.segments(""))
    }

    @Test
    fun parentDirIsNormalized() {
        assertEquals("/storage/music/album", PathKey.parentDir("/Storage/Music/Album/01.FLAC"))
        assertEquals("/a", PathKey.parentDir("\\a\\\\b.flac"))
        assertEquals("/", PathKey.parentDir("/b.flac"))
        assertEquals("", PathKey.parentDir("b.flac"))
        assertEquals("/", PathKey.parentDir("/"))
    }
}
