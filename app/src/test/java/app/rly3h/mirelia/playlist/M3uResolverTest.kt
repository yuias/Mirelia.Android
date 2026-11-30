package app.rly3h.mirelia.playlist

import app.rly3h.mirelia.library.PathKey
import app.rly3h.mirelia.settings.RootRemap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uResolverTest {
    private val library = listOf(
        "/storage/emulated/0/Music/Artist/Album/01 Song.flac",
        "/storage/emulated/0/Music/Artist/Album/02 Other.flac",
        "/storage/emulated/0/Music/Caf\u00E9/Bj\u00F6rk.flac",
        "/storage/emulated/0/Music/100%25/track.mp3",
        "/storage/emulated/0/Music/Mix/Dup.mp3",
        "/storage/emulated/0/Music/Other/Dup.mp3",
        "/storage/emulated/0/Playlists/Rock/Solo.mp3",
    )
    private val index = library.associateBy { PathKey.of(it) }
    private val windowsMusic = "D:" + "\\Music\\"
    private val musicRemap = RootRemap(windowsMusic, "/storage/emulated/0/Music/")

    private fun resolve(
        vararg raws: String,
        remaps: List<RootRemap> = emptyList(),
        baseDir: String? = null,
        index: Map<String, String> = this.index,
    ): M3uResolution = M3uResolver.resolve(
        raws.mapIndexed { i, raw -> M3uEntry(raw, null, null, i + 1) },
        index,
        remaps,
        baseDir,
    )

    @Test
    fun windowsAbsoluteWithRemap() {
        val result = resolve(
            windowsMusic + "Artist\\Album\\01 Song.flac",
            "d:" + "/music/artist/album/02 other.flac",
            remaps = listOf(musicRemap),
        )
        assertEquals(library.slice(0..1), result.resolved)
        assertTrue(result.unresolved.isEmpty())
    }

    @Test
    fun macAbsoluteWithRemapAndNfd() {
        val result = resolve(
            "/Users/example-user/Music/Cafe\u0301/Bjo\u0308rk.flac",
            remaps = listOf(RootRemap("/Users/example-user/Music", "/storage/emulated/0/Music")),
        )
        assertEquals(listOf(library[2]), result.resolved)
    }

    @Test
    fun longestRemapPrefixWins() {
        val remaps = listOf(
            RootRemap(windowsMusic, "/nowhere/"),
            RootRemap(windowsMusic + "Artist", "/storage/emulated/0/Music/Artist"),
        )
        val result = resolve(windowsMusic + "Artist\\Album\\01 Song.flac", remaps = remaps)
        assertEquals(listOf(library[0]), result.resolved)
        // The order of the list does not matter.
        assertEquals(
            listOf(library[0]),
            resolve(windowsMusic + "Artist\\Album\\01 Song.flac", remaps = remaps.reversed()).resolved,
        )
    }

    @Test
    fun relativeAgainstBaseDir() {
        val result = resolve(
            "Rock/Solo.mp3",
            "./Rock\\Solo.mp3",
            baseDir = "/storage/emulated/0/Playlists",
        )
        assertEquals(listOf(library[6], library[6]), result.resolved)
    }

    @Test
    fun dotDotRelative() {
        val result = resolve(
            "../Music/Artist/Album/01 Song.flac",
            baseDir = "/storage/emulated/0/Playlists/",
        )
        assertEquals(listOf(library[0]), result.resolved)
    }

    @Test
    fun fileUrlPercentDecoded() {
        val result = resolve(
            "file:///storage/emulated/0/Music/Artist/Album/01%20Song.flac",
            "file://localhost/storage/emulated/0/Music/Caf%C3%A9/Bj%C3%B6rk.flac",
            "file:///" + "D:" + "/Music/Artist/Album/02%20Other.flac",
            remaps = listOf(musicRemap),
        )
        assertEquals(listOf(library[0], library[2], library[1]), result.resolved)
    }

    @Test
    fun literalPercentInNameStillMatches() {
        val result = resolve(
            "/storage/emulated/0/Music/100%25/track.mp3",
        )
        // The library folder is literally named "100%25", so the undecoded form must be tried too.
        assertEquals(listOf(library[3]), result.resolved)
    }

    @Test
    fun caseAndSeparatorTolerant() {
        val result = resolve(
            "\\STORAGE\\emulated\\0\\music\\\\artist//ALBUM/01 SONG.FLAC",
            "/storage/emulated/0/Music/./Artist/x/../Album/02 Other.flac",
        )
        assertEquals(library.slice(0..1), result.resolved)
    }

    @Test
    fun uniqueTailMatchWithoutBaseDir() {
        val result = resolve(
            "E:" + "\\Elsewhere\\Artist\\Album\\01 Song.flac",
            "Rock/Solo.mp3",
            "Mix/Dup.mp3",
            "Dup.mp3",
            "Solo.mp3",
        )
        assertEquals(listOf(library[0], library[6], library[4]), result.resolved)
        // A single name is too weak to match.
        assertEquals(listOf(4, 5), result.unresolved.map { it.lineNumber })
    }

    @Test
    fun ambiguousTailUnresolved() {
        // Two library files end in "Dup.mp3", so neither tail names a single file.
        val ambiguous = resolve("X/Dup.mp3", "Music/Dup.mp3")
        assertTrue(ambiguous.resolved.isEmpty())
        assertEquals(listOf(1, 2), ambiguous.unresolved.map { it.lineNumber })
    }

    @Test
    fun unresolvedReportedWithLineNumbers() {
        val entries = listOf(
            M3uEntry("/storage/emulated/0/Music/Artist/Album/01 Song.flac", null, null, 2),
            M3uEntry("missing.mp3", "t", 3, 5),
        )
        val result = M3uResolver.resolve(entries, index, emptyList(), null)
        assertEquals(listOf(library[0]), result.resolved)
        assertEquals(listOf(UnresolvedEntry(5, "missing.mp3")), result.unresolved)
    }

    @Test
    fun remoteUrlsAndMalformedEscapesAreUnresolved() {
        val result = resolve(
            "https://example.com/Music/Artist/Album/01%20Song.flac",
            "file:///storage/%ZZ/%E3%81",
            "%",
            "%%%41",
            "",
        )
        assertTrue(result.resolved.isEmpty())
        assertEquals(5, result.unresolved.size)
    }

    @Test
    fun entryNeverResolvesOutsideTheIndex() {
        val result = resolve("/../../etc/passwd", "../../../etc/passwd", baseDir = "/a")
        assertTrue(result.resolved.isEmpty())
    }

    @Test
    fun remapKeepsTheCaseOfTheRest() {
        val remaps = listOf(
            RootRemap(windowsMusic, "/nowhere/"),
            RootRemap(windowsMusic + "Artist", "/storage/emulated/0/Music/Artist/"),
        )
        assertEquals(
            "/storage/emulated/0/Music/Artist/Album/01 Song.flac",
            M3uResolver.remap("d:" + "\\MUSIC\\Artist\\.\\Album\\01 Song.flac", remaps),
        )
        assertEquals("/nowhere/Other/Song.flac", M3uResolver.remap(windowsMusic + "Other\\Song.flac", remaps))
        assertEquals("/storage/emulated/0/Music/Artist", M3uResolver.remap(windowsMusic + "Artist", remaps))
        assertEquals(null, M3uResolver.remap("/somewhere/else.flac", remaps))
    }
}
