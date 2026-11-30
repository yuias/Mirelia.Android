package app.rly3h.mirelia.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.settings.CharsetHint
import app.rly3h.mirelia.settings.RootRemap
import app.rly3h.mirelia.settings.SettingsStore
import app.rly3h.mirelia.ui.theme.MireliaTheme
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// No tall screen: under Robolectric at that size an AlertDialog with a text field never becomes idle.
@RunWith(RobolectricTestRunner::class)
class SettingsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private lateinit var settings: SettingsStore

    // The drive letter is concatenated so that the source holds no drive path.
    private val windowsMusic = "D:" + "\\Music\\"
    private val phoneMusic = "/storage/emulated/0/Music/"

    @Before
    fun setUp() {
        settings = SettingsStore(
            PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { folder.newFile("settings.preferences_pb").also { it.delete() } },
            ),
        )
    }

    @After
    fun tearDown() = scope.cancel()

    private fun string(id: Int) = compose.activity.getString(id)

    // DataStore and the IO dispatcher deliver on their own threads, which the Compose test clock
    // does not wait for, so this sleeps in real time between checks.
    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + WAIT_MS * 1_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "$what did not happen" }
            Thread.sleep(20)
            compose.waitForIdle()
        }
    }

    private fun waitForText(text: String) =
        waitFor("\"$text\" appearing") { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun show(scan: suspend (Boolean) -> Unit = {}): SettingsViewModel {
        val viewModel = SettingsViewModel(settings, scan)
        compose.setContent {
            val state by viewModel.state.collectAsState()
            MireliaTheme {
                SettingsScreen(
                    state,
                    SettingsActions(
                        onBack = {},
                        onSaveRemap = viewModel::saveRemap,
                        onDeleteRemap = viewModel::deleteRemap,
                        onSetCharsetHint = viewModel::setCharsetHint,
                        onRescan = viewModel::rescan,
                    ),
                )
            }
        }
        return viewModel
    }

    private fun fillRemap(from: String, to: String) {
        compose.onNodeWithText(string(R.string.add_remap)).performClick()
        compose.onNodeWithText(string(R.string.remap_from)).performTextInput(from)
        compose.onNodeWithText(string(R.string.remap_to)).performTextInput(to)
    }

    @Test
    fun addRemapSaves() {
        show()

        fillRemap(windowsMusic, phoneMusic)
        compose.onNodeWithText(string(R.string.save)).performClick()

        waitFor("the remap being stored") { runBlocking { settings.remaps.first() } == listOf(RootRemap(windowsMusic, phoneMusic)) }
        waitForText(windowsMusic)
        compose.onNodeWithText("→ $phoneMusic").assertExists()
        // The dialog closed, so its fields are gone.
        compose.onAllNodesWithText(string(R.string.remap_from)).fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    @Test
    fun blankFromShowsError() {
        show()

        fillRemap("  ", phoneMusic)
        compose.onNodeWithText(string(R.string.save)).performClick()

        compose.onNodeWithText(string(R.string.remap_from_blank)).assertExists()
        // The dialog stays open, and nothing was stored.
        compose.onNodeWithText(string(R.string.remap_from)).assertExists()
        Thread.sleep(200)
        compose.waitForIdle()
        assertEquals(emptyList<RootRemap>(), runBlocking { settings.remaps.first() })
    }

    @Test
    fun previewShowsMappedPath() {
        show()

        fillRemap(windowsMusic, phoneMusic)

        compose.onNodeWithText(windowsMusic + "Artist\\Album\\Track.flac").assertExists()
        compose.onNodeWithText("→ " + phoneMusic + "Artist/Album/Track.flac").assertExists()
    }

    @Test
    fun changingHintTriggersReread() {
        // The same collector as MainActivity's, with the re-read counted.
        val seen = AtomicInteger()
        val rereads = AtomicInteger()
        scope.launch {
            settings.charsetHint.onEach { seen.incrementAndGet() }.distinctUntilChanged().drop(1)
                .collect { rereads.incrementAndGet() }
        }
        waitFor("the first hint being read") { seen.get() > 0 }
        show()

        compose.onNodeWithText(string(R.string.tag_encoding)).performClick()
        compose.onNodeWithText(string(R.string.hint_japanese)).performClick()

        waitFor("the re-read") { rereads.get() == 1 }
        assertEquals(CharsetHint.JAPANESE, runBlocking { settings.charsetHint.first() })
        // The row shows the stored hint.
        waitFor("the row showing the hint") {
            compose.onAllNodesWithText(string(R.string.hint_japanese)).fetchSemanticsNodes().isNotEmpty()
        }

        // Picking the stored hint again changes nothing.
        compose.onNodeWithText(string(R.string.tag_encoding)).performClick()
        compose.onAllNodesWithText(string(R.string.hint_japanese))[1].performClick()
        Thread.sleep(200)
        compose.waitForIdle()
        assertEquals(1, rereads.get())
    }

    @Test
    fun rescanInvokesForcedScan() {
        val forced = CopyOnWriteArrayList<Boolean>()
        show { forced += it }

        compose.onNodeWithText(string(R.string.rescan_library)).performClick()

        waitFor("the scan") { forced.isNotEmpty() }
        assertEquals(listOf(true), forced.toList())
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
