package app.rly3h.mirelia.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.rly3h.mirelia.R
import app.rly3h.mirelia.engine.UsbDacOptions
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        val viewModel = SettingsViewModel(settings, flowOf(null), scan)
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
                        onSetUsbOutputRate = viewModel::setUsbOutputRate,
                        onSetUsbOutputBits = viewModel::setUsbOutputBits,
                        onSetEngineResampleOther = viewModel::setEngineResampleOther,
                        onSetOtherOutputRate = viewModel::setOtherOutputRate,
                    ),
                )
            }
        }
        return viewModel
    }

    /** The calls the output settings made, as `name(value)`. */
    private val calls = CopyOnWriteArrayList<String>()

    private fun showState(initial: SettingsState): MutableState<SettingsState> {
        val state = mutableStateOf(initial)
        compose.setContent {
            MireliaTheme {
                SettingsScreen(
                    state.value,
                    SettingsActions(
                        onBack = {},
                        onSaveRemap = { _, _ -> },
                        onDeleteRemap = {},
                        onSetCharsetHint = {},
                        onRescan = {},
                        onSetUsbOutputRate = { calls += "usbRate($it)" },
                        onSetUsbOutputBits = { calls += "usbBits($it)" },
                        onSetEngineResampleOther = { calls += "resampleOther($it)" },
                        onSetOtherOutputRate = { calls += "otherRate($it)" },
                    ),
                )
            }
        }
        return state
    }

    // The list is lazy, so a row below the fold exists only after it is scrolled to.
    private fun scrollTo(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
    }

    /** The row labelled [label] in the group under [header]: the first match after the header. */
    private fun row(header: Int, label: Int, other: Boolean = false): SemanticsNodeInteraction {
        scrollTo(string(header))
        scrollTo(string(label))
        val index = if (other) 1 else 0
        return compose.onAllNodesWithText(string(label))[index]
    }

    // The rows behind a dialog carry the same texts as its options.
    private fun option(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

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

    private val dac = UsbDacOptions(rates = listOf(44_100, 96_000), bits = listOf(16, 24))

    @Test
    fun usbPickersShowSavedValueAndAreDisabledWithoutDac() {
        showState(SettingsState(usbDac = null, usbOutputRate = 96_000, usbOutputBits = 24))

        row(R.string.usb_dac, R.string.output_rate).assertIsNotEnabled().assert(hasText("96 kHz"))
        row(R.string.usb_dac, R.string.bit_depth).assertIsNotEnabled().assert(hasText("24-bit"))
    }

    @Test
    fun usbPickersOfferDacValuesAndSave() {
        showState(SettingsState(usbDac = dac, usbOutputRate = 44_100, usbOutputBits = 24))

        row(R.string.usb_dac, R.string.output_rate).assertIsEnabled().performClick()
        // The dialog title repeats the row label; the options are the rest.
        option(string(R.string.auto)).assertExists()
        option("44.1 kHz").assertExists()
        option("96 kHz").performClick()
        assertEquals(listOf("usbRate(96000)"), calls.toList())

        row(R.string.usb_dac, R.string.bit_depth).performClick()
        option("16-bit").assertExists()
        option("24-bit").assertExists()
        option(string(R.string.auto)).performClick()
        assertEquals(listOf("usbRate(96000)", "usbBits(0)"), calls.toList())
    }

    @Test
    fun unlistedSavedUsbValueShowsAuto() {
        showState(SettingsState(usbDac = dac, usbOutputRate = 192_000, usbOutputBits = 32))

        row(R.string.usb_dac, R.string.output_rate).assert(hasText(string(R.string.auto)))
        row(R.string.usb_dac, R.string.bit_depth).assert(hasText(string(R.string.auto)))
    }

    @Test
    fun otherRatePickerFollowsSwitch() {
        val state = showState(SettingsState(engineResampleOther = false, otherOutputRate = 48_000))

        row(R.string.other_outputs, R.string.output_rate, other = true).assertIsNotEnabled()
        compose.onNodeWithText(string(R.string.resample_in_app)).performClick()
        assertEquals(listOf("resampleOther(true)"), calls.toList())

        state.value = state.value.copy(engineResampleOther = true)
        compose.waitForIdle()
        row(R.string.other_outputs, R.string.output_rate, other = true).assertIsEnabled().performClick()
        listOf(string(R.string.auto), "44.1 kHz", "48 kHz", "88.2 kHz", "96 kHz", "176.4 kHz", "192 kHz").forEach {
            option(it).assertExists()
        }
        // The last of seven rows is below the dialog's visible part.
        option("192 kHz").performScrollTo().performClick()
        assertEquals(listOf("resampleOther(true)", "otherRate(192000)"), calls.toList())
    }

    @Test
    fun noBitDepthRowForOtherOutputs() {
        showState(SettingsState(usbDac = dac))

        scrollTo(string(R.string.resample_in_app))
        val headerTop = compose.onNodeWithText(string(R.string.other_outputs)).fetchSemanticsNode().boundsInRoot.top
        // Rows of the USB group may still be composed above the header; none may be below it.
        compose.onAllNodesWithText(string(R.string.bit_depth)).fetchSemanticsNodes().forEach {
            assertTrue(it.boundsInRoot.top < headerTop)
        }
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
