package app.rly3h.mirelia.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.rly3h.mirelia.engine.OutputSelection
import app.rly3h.mirelia.library.AlbumSortField
import app.rly3h.mirelia.library.ArtistSortField
import app.rly3h.mirelia.library.SongSortField
import app.rly3h.mirelia.library.SortOrder
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Rewrites paths under [from] to the same place under [to] when resolving playlist entries. */
@Serializable
data class RootRemap(val from: String, val to: String)

/** Which legacy charset family the tag reader assumes for text that is not valid UTF-8. */
enum class CharsetHint(val tld: String?) {
    AUTO(null),
    JAPANESE("jp"),
    CHINESE_SIMPLIFIED("cn"),
    CHINESE_TRADITIONAL("tw"),
    KOREAN("kr"),
    CYRILLIC("ru"),
    WESTERN(null),
    ;

    /** The TLD to pass to the tag reader: [AUTO] derives it from [locale], the others use [tld]. */
    fun resolveTld(locale: Locale = Locale.getDefault()): String? = if (this == AUTO) tldFor(locale) else tld

    companion object {
        /**
         * The TLD [AUTO] resolves to for [locale], or null for languages without a legacy
         * charset family. A bare `zh` counts as Simplified, as in CLDR's likely subtags.
         * A script subtag wins over the region, so `zh-Hant-CN` is Traditional.
         */
        fun tldFor(locale: Locale): String? = when (locale.language) {
            "ja" -> "jp"
            "ko" -> "kr"
            "ru", "uk", "bg", "be", "sr" -> "ru"
            "zh" -> when {
                locale.script == "Hant" -> "tw"
                locale.script == "Hans" -> "cn"
                locale.country in setOf("TW", "HK", "MO") -> "tw"
                else -> "cn"
            }
            else -> null
        }
    }
}

@Serializable
data class SavedQueueState(val index: Int, val positionMs: Long, val shuffle: Boolean, val repeat: String)

class SettingsStore(private val dataStore: DataStore<Preferences>) {
    private val json = Json { ignoreUnknownKeys = true }

    val remaps: Flow<List<RootRemap>> = dataStore.data.map { prefs ->
        prefs[REMAPS]?.let { json.decodeFromString<List<RootRemap>>(it) } ?: emptyList()
    }

    /**
     * Replaces the remap list.
     *
     * @throws IllegalArgumentException if a `from` is blank or a `from` or `to` contains a
     * newline; the stored list is left unchanged.
     */
    suspend fun setRemaps(list: List<RootRemap>) {
        for (remap in list) {
            require(remap.from.isNotBlank()) { "Remap source must not be blank" }
            require('\n' !in remap.from && '\r' !in remap.from && '\n' !in remap.to && '\r' !in remap.to) {
                "Remap paths must not contain a newline"
            }
        }
        dataStore.edit { it[REMAPS] = json.encodeToString(list) }
    }

    val charsetHint: Flow<CharsetHint> = dataStore.data.map { prefs ->
        CharsetHint.entries.firstOrNull { it.name == prefs[CHARSET_HINT] } ?: CharsetHint.AUTO
    }

    suspend fun setCharsetHint(hint: CharsetHint) {
        dataStore.edit { it[CHARSET_HINT] = hint.name }
    }

    /** Output rate for USB DACs in Hz; 0 is Auto. A stored value outside the valid set reads as 0. */
    val usbOutputRate: Flow<Int> = dataStore.data.map { prefs ->
        prefs[USB_OUTPUT_RATE]?.takeIf(::isValidUsbRate) ?: 0
    }

    /** @throws IllegalArgumentException unless [hz] is 0 or within [OutputSelection.USB_RATE_RANGE]. */
    suspend fun setUsbOutputRate(hz: Int) {
        require(isValidUsbRate(hz)) { "Unsupported USB output rate: $hz" }
        dataStore.edit { it[USB_OUTPUT_RATE] = hz }
    }

    /** Output bit depth for USB DACs; 0 is Auto. A stored value outside the valid set reads as 0. */
    val usbOutputBits: Flow<Int> = dataStore.data.map { prefs ->
        prefs[USB_OUTPUT_BITS]?.takeIf(::isValidUsbBits) ?: 0
    }

    /** @throws IllegalArgumentException unless [bits] is 0, 16, 24 or 32. */
    suspend fun setUsbOutputBits(bits: Int) {
        require(isValidUsbBits(bits)) { "Unsupported USB output bit depth: $bits" }
        dataStore.edit { it[USB_OUTPUT_BITS] = bits }
    }

    /** Whether the engine resamples to a fixed rate on routes other than USB DACs. */
    val engineResampleOther: Flow<Boolean> = dataStore.data.map { prefs -> prefs[ENGINE_RESAMPLE_OTHER] ?: false }

    suspend fun setEngineResampleOther(on: Boolean) {
        dataStore.edit { it[ENGINE_RESAMPLE_OTHER] = on }
    }

    /** Fixed output rate on other routes in Hz; 0 is Auto. A stored value outside the valid set reads as 0. */
    val otherOutputRate: Flow<Int> = dataStore.data.map { prefs ->
        prefs[OTHER_OUTPUT_RATE]?.takeIf(::isValidOtherRate) ?: 0
    }

    /** @throws IllegalArgumentException unless [hz] is 0 or one of [OTHER_OUTPUT_RATES]. */
    suspend fun setOtherOutputRate(hz: Int) {
        require(isValidOtherRate(hz)) { "Unsupported output rate: $hz" }
        dataStore.edit { it[OTHER_OUTPUT_RATE] = hz }
    }

    val songSort: Flow<SortOrder<SongSortField>> = sortOrder(SONG_SORT, SongSortField.TITLE)

    suspend fun setSongSort(order: SortOrder<SongSortField>) = setSortOrder(SONG_SORT, order)

    val albumSort: Flow<SortOrder<AlbumSortField>> = sortOrder(ALBUM_SORT, AlbumSortField.TITLE)

    suspend fun setAlbumSort(order: SortOrder<AlbumSortField>) = setSortOrder(ALBUM_SORT, order)

    val artistSort: Flow<SortOrder<ArtistSortField>> = sortOrder(ARTIST_SORT, ArtistSortField.NAME)

    suspend fun setArtistSort(order: SortOrder<ArtistSortField>) = setSortOrder(ARTIST_SORT, order)

    // Stored as "FIELD" or "FIELD,desc". A field this version does not know reads as the default.
    private inline fun <reified F : Enum<F>> sortOrder(key: Preferences.Key<String>, default: F): Flow<SortOrder<F>> =
        dataStore.data.map { prefs ->
            val parts = prefs[key]?.split(',').orEmpty()
            val field = enumValues<F>().firstOrNull { it.name == parts.firstOrNull() }
            if (field == null) SortOrder(default) else SortOrder(field, descending = parts.getOrNull(1) == "desc")
        }

    private suspend fun setSortOrder(key: Preferences.Key<String>, order: SortOrder<*>) {
        dataStore.edit { it[key] = order.field.name + if (order.descending) ",desc" else "" }
    }

    /** MediaStore generation per volume name at the last completed scan. */
    suspend fun mediaGenerations(): Map<String, Long> =
        dataStore.data.first()[MEDIA_GENERATIONS]?.let { json.decodeFromString<Map<String, Long>>(it) }
            ?: emptyMap()

    suspend fun setMediaGenerations(generations: Map<String, Long>) {
        dataStore.edit { it[MEDIA_GENERATIONS] = json.encodeToString(generations) }
    }

    suspend fun savedQueueState(): SavedQueueState? =
        dataStore.data.first()[SAVED_QUEUE_STATE]?.let { json.decodeFromString<SavedQueueState>(it) }

    /** Stores [state], or clears it when null. */
    suspend fun setSavedQueueState(state: SavedQueueState?) {
        dataStore.edit {
            if (state == null) it.remove(SAVED_QUEUE_STATE) else it[SAVED_QUEUE_STATE] = json.encodeToString(state)
        }
    }

    companion object {
        /** The fixed rates offered for routes other than USB DACs. */
        val OTHER_OUTPUT_RATES = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)

        private fun isValidUsbRate(hz: Int) = hz == 0 || hz in OutputSelection.USB_RATE_RANGE
        private fun isValidUsbBits(bits: Int) = bits == 0 || bits == 16 || bits == 24 || bits == 32
        private fun isValidOtherRate(hz: Int) = hz == 0 || hz in OTHER_OUTPUT_RATES

        private val REMAPS = stringPreferencesKey("remaps")
        private val CHARSET_HINT = stringPreferencesKey("charset_hint")
        private val MEDIA_GENERATIONS = stringPreferencesKey("media_generations")
        private val SAVED_QUEUE_STATE = stringPreferencesKey("saved_queue_state")
        private val USB_OUTPUT_RATE = intPreferencesKey("usb_output_rate")
        private val USB_OUTPUT_BITS = intPreferencesKey("usb_output_bits")
        private val ENGINE_RESAMPLE_OTHER = booleanPreferencesKey("engine_resample_other")
        private val OTHER_OUTPUT_RATE = intPreferencesKey("other_output_rate")
        private val SONG_SORT = stringPreferencesKey("song_sort")
        private val ALBUM_SORT = stringPreferencesKey("album_sort")
        private val ARTIST_SORT = stringPreferencesKey("artist_sort")
    }
}
