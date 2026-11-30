package app.rly3h.mirelia.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun TestScope.dataStore() = PreferenceDataStoreFactory.create(
        scope = backgroundScope,
        produceFile = { folder.newFile("settings.preferences_pb").also { it.delete() } },
    )

    private fun TestScope.store() = SettingsStore(dataStore())

    @Test
    fun remapsRoundTripInOrder() = runTest {
        val store = store()
        assertEquals(emptyList<RootRemap>(), store.remaps.first())

        val remaps = listOf(
            RootRemap("D:" + "\\Music\\", "/storage/emulated/0/Music/"),
            RootRemap("/Users/example-user/Music/", "/storage/1234-ABCD/Music/"),
            RootRemap("D:" + "\\Music\\Live\\", "/storage/emulated/0/Live/"),
        )
        store.setRemaps(remaps)
        assertEquals(remaps, store.remaps.first())
    }

    @Test
    fun invalidRemapRejected() = runTest {
        val store = store()
        val valid = listOf(RootRemap("/a/", "/b/"))
        store.setRemaps(valid)

        val invalid = listOf(
            RootRemap("", "/b/"),
            RootRemap("   ", "/b/"),
            RootRemap("/a\n/", "/b/"),
            RootRemap("/a/", "/b\n/"),
            RootRemap("/a\r/", "/b/"),
        )
        for (remap in invalid) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { store.setRemaps(valid + remap) }
            }
        }
        assertEquals(valid, store.remaps.first())
    }

    @Test
    fun charsetHintDefaultsToAuto() = runTest {
        val dataStore = dataStore()
        val store = SettingsStore(dataStore)
        assertEquals(CharsetHint.AUTO, store.charsetHint.first())

        store.setCharsetHint(CharsetHint.KOREAN)
        assertEquals(CharsetHint.KOREAN, store.charsetHint.first())

        dataStore.edit { it[stringPreferencesKey("charset_hint")] = "NO_SUCH_HINT" }
        assertEquals(CharsetHint.AUTO, store.charsetHint.first())
    }

    @Test
    fun autoHintFromLocale() {
        fun tld(tag: String) = CharsetHint.tldFor(Locale.forLanguageTag(tag))

        assertEquals("jp", tld("ja"))
        assertEquals("jp", tld("ja-JP"))
        assertEquals("cn", tld("zh-CN"))
        assertEquals("cn", tld("zh-Hans"))
        assertEquals("cn", tld("zh"))
        assertEquals("cn", tld("zh-SG"))
        assertEquals("tw", tld("zh-TW"))
        assertEquals("tw", tld("zh-HK"))
        assertEquals("tw", tld("zh-MO"))
        assertEquals("tw", tld("zh-Hant"))
        assertEquals("tw", tld("zh-Hant-CN"))
        assertEquals("cn", tld("zh-Hans-TW"))
        assertEquals("kr", tld("ko"))
        for (language in listOf("ru", "uk", "bg", "be", "sr")) assertEquals("ru", tld(language))
        assertNull(tld("en"))
        assertNull(tld("de-DE"))
        assertNull(CharsetHint.tldFor(Locale.ROOT))
    }

    @Test
    fun explicitHintIgnoresLocale() {
        val japan = Locale.forLanguageTag("ja")
        assertEquals("jp", CharsetHint.AUTO.resolveTld(japan))
        assertEquals("tw", CharsetHint.CHINESE_TRADITIONAL.resolveTld(japan))
        assertNull(CharsetHint.WESTERN.resolveTld(japan))
    }

    @Test
    fun generationsRoundTrip() = runTest {
        val store = store()
        assertEquals(emptyMap<String, Long>(), store.mediaGenerations())

        val generations = mapOf("external_primary" to 42L, "1234-abcd" to 9_000_000_000L)
        store.setMediaGenerations(generations)
        assertEquals(generations, store.mediaGenerations())

        store.setMediaGenerations(emptyMap())
        assertEquals(emptyMap<String, Long>(), store.mediaGenerations())
    }

    @Test
    fun savedQueueStateRoundTrip() = runTest {
        val store = store()
        assertNull(store.savedQueueState())

        val state = SavedQueueState(index = 3, positionMs = 123_456L, shuffle = true, repeat = "ALL")
        store.setSavedQueueState(state)
        assertEquals(state, store.savedQueueState())

        store.setSavedQueueState(null)
        assertNull(store.savedQueueState())
    }
}
