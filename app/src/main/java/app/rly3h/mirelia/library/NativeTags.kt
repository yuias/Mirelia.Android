package app.rly3h.mirelia.library

import app.rly3h.mirelia.engine.NativeEngine

/** What a tag read returns. A missing number is null; [sampleRate] and [channels] are 0 when unknown. */
internal data class TagResult(
    val title: String?,
    val artist: String?,
    val album: String?,
    val albumArtist: String?,
    val genre: String?,
    val year: Int?,
    val trackNumber: Int?,
    val discNumber: Int?,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int?,
    val hasArtwork: Boolean,
    /** WHATWG name of the charset the legacy text was decoded with, or null. */
    val legacyEncoding: String?,
) {
    companion object {
        /** Builds a result from the arrays `NativeTags.readTags` filled. */
        fun from(texts: Array<String?>, numbers: LongArray) = TagResult(
            title = texts[NativeTags.TEXT_TITLE],
            artist = texts[NativeTags.TEXT_ARTIST],
            album = texts[NativeTags.TEXT_ALBUM],
            albumArtist = texts[NativeTags.TEXT_ALBUM_ARTIST],
            genre = texts[NativeTags.TEXT_GENRE],
            year = numbers[NativeTags.NUM_YEAR].toNullableInt(),
            trackNumber = numbers[NativeTags.NUM_TRACK].toNullableInt(),
            discNumber = numbers[NativeTags.NUM_DISC].toNullableInt(),
            durationMs = numbers[NativeTags.NUM_DURATION_MS],
            sampleRate = numbers[NativeTags.NUM_SAMPLE_RATE].toInt(),
            channels = numbers[NativeTags.NUM_CHANNELS].toInt(),
            bitDepth = numbers[NativeTags.NUM_BIT_DEPTH].toNullableInt(),
            hasArtwork = numbers[NativeTags.NUM_HAS_ARTWORK] != 0L,
            legacyEncoding = texts[NativeTags.TEXT_LEGACY_ENCODING],
        )

        private fun Long.toNullableInt(): Int? = if (this < 0) null else toInt()
    }
}

/** JNI entry points for tag reading, in the library `NativeEngine` loads. */
internal object NativeTags {
    init {
        // JNI_OnLoad looks up NativeEngine.onNativeWake, so it initializes NativeEngine, whose
        // initializer calls System.loadLibrary. Loading the library from here would nest
        // that load inside this one; initializing NativeEngine first keeps it single.
        NativeEngine.ensureLoaded()
    }

    const val TEXT_TITLE = 0
    const val TEXT_ARTIST = 1
    const val TEXT_ALBUM = 2
    const val TEXT_ALBUM_ARTIST = 3
    const val TEXT_GENRE = 4
    const val TEXT_LEGACY_ENCODING = 5
    const val TEXT_COUNT = 6

    const val NUM_RESULT_CODE = 0
    const val NUM_YEAR = 1
    const val NUM_TRACK = 2
    const val NUM_DISC = 3
    const val NUM_DURATION_MS = 4
    const val NUM_SAMPLE_RATE = 5
    const val NUM_CHANNELS = 6
    const val NUM_BIT_DEPTH = 7
    const val NUM_HAS_ARTWORK = 8
    const val NUM_COUNT = 9

    /** Reads the tags and stream properties of [path]; null if the file cannot be read.
     *  [hintTld] is a charset hint such as "jp", or null. */
    fun read(path: String, hintTld: String?): TagResult? {
        val numbers = LongArray(NUM_COUNT)
        val texts = readTags(path, hintTld, numbers) ?: return null
        return TagResult.from(texts, numbers)
    }

    // hintTld: a CharsetHint TLD or null. Rust lower-cases it and treats anything not
    // matching [a-z]+ as null (chardetng panics otherwise), so any String is safe here.
    /** Returns null on failure (result code in numbers[NUM_RESULT_CODE]: -1 invalid argument,
     *  -2 unsupported file, -6 I/O error, -7 malformed file, -99 internal error); otherwise
     *  strings at the TEXT_* indices. [numbers] needs NUM_COUNT elements, filled at the NUM_*
     *  indices: year, track, disc and bitDepth are -1 when missing; sampleRate and channels
     *  are 0 when unknown. */
    @JvmStatic external fun readTags(path: String, hintTld: String?, numbers: LongArray): Array<String?>?

    /** The front cover, else the first picture; null if there is none or the read fails. */
    @JvmStatic external fun readArtwork(path: String): ByteArray?

    /** One field through decode_legacy (m3u text); no encoding is returned. Empty on failure. */
    @JvmStatic external fun decodeLegacy(bytes: ByteArray, hintTld: String?): String
}
