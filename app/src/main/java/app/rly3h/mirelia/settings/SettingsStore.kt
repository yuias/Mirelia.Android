package app.rly3h.mirelia.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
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

    private companion object {
        val REMAPS = stringPreferencesKey("remaps")
        val CHARSET_HINT = stringPreferencesKey("charset_hint")
        val MEDIA_GENERATIONS = stringPreferencesKey("media_generations")
        val SAVED_QUEUE_STATE = stringPreferencesKey("saved_queue_state")
    }
}
