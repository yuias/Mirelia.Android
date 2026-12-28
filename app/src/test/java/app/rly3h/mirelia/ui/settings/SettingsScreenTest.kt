package app.rly3h.mirelia.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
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
            MireliaTheme { SettingsScreen(state, viewModel.actions(onOpen = {}, onBack = {}), VERSION) }
        }
        // The rows appear once the stores are read.
        waitForText(string(R.string.add_remap))
        return viewModel
    }

    /** The calls the screen made, as `name(value)`. */
    private val calls = CopyOnWriteArrayList<String>()

    private val recording = SettingsActions(
        onOpen = { calls += "open(${it::class.simpleName})" },
        onBack = {},
        onSaveRemap = { _, _ -> },
        onDeleteRemap = {},
        onSetCharsetHint = {},
        onRescan = {},
        onSetUsbOutputRate = { calls += "usbRate($it)" },
        onSetUsbOutputBits = { calls += "usbBits($it)" },
        onSetEngineResampleOther = { calls += "resampleOther($it)" },
        onSetOtherOutputRate = { calls += "otherRate($it)" },
    )

    /** Shows [screen] with [initial] and records its calls; the returned state can be changed. */
    private fun showState(
        initial: SettingsState,
        screen: @Composable (SettingsState, SettingsActions) -> Unit,
    ): MutableState<SettingsState> {
        val state = mutableStateOf(initial)
        compose.setContent { MireliaTheme { screen(state.value, recording) } }
        return state
    }

    private fun showTop(initial: SettingsState) =
        showState(initial) { state, actions -> SettingsScreen(state, actions, VERSION) }

    private fun showUsb(initial: SettingsState) =
        showState(initial) { state, actions -> UsbDacSettingsScreen(state, actions) }

    private fun showOther(initial: SettingsState) =
        showState(initial) { state, actions -> OtherOutputSettingsScreen(state, actions) }

    // The list is lazy, so a row below the fold exists only after it is scrolled to.
    private fun scrollTo(text: String, substring: Boolean = false) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text, substring = substring))
    }

    /** The row whose label is [label]; the page title is never a row label. */
    private fun row(label: Int): SemanticsNodeInteraction {
        scrollTo(string(label))
        return compose.onNodeWithText(string(label))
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
        showUsb(SettingsState(usbDac = null, usbOutputRate = 96_000, usbOutputBits = 24))

        row(R.string.output_rate).assertIsNotEnabled().assert(hasText("96 kHz"))
        row(R.string.bit_depth).assertIsNotEnabled().assert(hasText("24-bit"))
    }

    @Test
    fun usbPickersOfferDacValuesAndSave() {
        showUsb(SettingsState(usbDac = dac, usbOutputRate = 44_100, usbOutputBits = 24))

        row(R.string.output_rate).assertIsEnabled().performClick()
        // The dialog title repeats the row label; the options are the rest.
        option(string(R.string.auto)).assertExists()
        option("44.1 kHz").assertExists()
        option("96 kHz").performClick()
        assertEquals(listOf("usbRate(96000)"), calls.toList())

        row(R.string.bit_depth).performClick()
        option("16-bit").assertExists()
        option("24-bit").assertExists()
        option(string(R.string.auto)).performClick()
        assertEquals(listOf("usbRate(96000)", "usbBits(0)"), calls.toList())
    }

    @Test
    fun unlistedSavedUsbValueShowsAuto() {
        showUsb(SettingsState(usbDac = dac, usbOutputRate = 192_000, usbOutputBits = 32))

        row(R.string.output_rate).assert(hasText(string(R.string.auto)))
        row(R.string.bit_depth).assert(hasText(string(R.string.auto)))
    }

    @Test
    fun otherAutoShowsTheResolvedRate() {
        val state = showOther(SettingsState(engineResampleOther = true, otherAutoRate = 48_000))

        row(R.string.output_rate).assert(hasText("Auto (48 kHz)")).performClick()
        option("Auto (48 kHz)").performClick()
        assertEquals(listOf("otherRate(0)"), calls.toList())

        state.value = state.value.copy(otherAutoRate = 0)
        compose.waitForIdle()
        row(R.string.output_rate).assert(hasText(string(R.string.auto)))
        state.value = state.value.copy(otherOutputRate = 96_000, otherAutoRate = 48_000)
        compose.waitForIdle()
        row(R.string.output_rate).assert(hasText("96 kHz"))
    }

    @Test
    fun otherRatePickerFollowsSwitch() {
        val state = showOther(SettingsState(engineResampleOther = false, otherOutputRate = 48_000))

        row(R.string.output_rate).assertIsNotEnabled()
        compose.onNodeWithText(string(R.string.resample_in_app)).performClick()
        assertEquals(listOf("resampleOther(true)"), calls.toList())

        state.value = state.value.copy(engineResampleOther = true)
        compose.waitForIdle()
        row(R.string.output_rate).assertIsEnabled().performClick()
        listOf(string(R.string.auto), "44.1 kHz", "48 kHz", "88.2 kHz", "96 kHz", "176.4 kHz", "192 kHz").forEach {
            option(it).assertExists()
        }
        // The last of seven rows is below the dialog's visible part.
        option("192 kHz").performScrollTo().performClick()
        assertEquals(listOf("resampleOther(true)", "otherRate(192000)"), calls.toList())
    }

    @Test
    fun noBitDepthRowForOtherOutputs() {
        showOther(SettingsState(usbDac = dac, engineResampleOther = true))

        compose.onNodeWithText(string(R.string.resample_in_app)).assertExists()
        compose.onNodeWithText(string(R.string.bit_depth)).assertDoesNotExist()
    }

    @Test
    fun outputRowsSummariseTheirPagesAndOpenThem() {
        // The unlisted 32-bit shows as Auto, as on the USB page.
        val state = showTop(SettingsState(usbDac = dac, usbOutputRate = 96_000, usbOutputBits = 32))

        row(R.string.usb_dac).assert(hasText("96 kHz · ${string(R.string.auto)}")).performClick()
        row(R.string.other_outputs).assert(hasText(string(R.string.off)))
        state.value = state.value.copy(engineResampleOther = true, otherOutputRate = 48_000)
        compose.waitForIdle()
        row(R.string.other_outputs).assert(hasText("${string(R.string.on)} · 48 kHz")).performClick()
        row(R.string.licenses).performClick()
        assertEquals(
            listOf("open(UsbDacSettings)", "open(OtherOutputSettings)", "open(Licenses)"),
            calls.toList(),
        )
    }

    @Test
    fun rowsWaitForTheStores() {
        // The switch would show off and then turn on when the stored value arrives.
        val state = showOther(SettingsState(loaded = false, engineResampleOther = true))

        compose.onNodeWithText(string(R.string.other_outputs)).assertExists()
        compose.onNodeWithText(string(R.string.resample_in_app)).assertDoesNotExist()
        state.value = state.value.copy(loaded = true)
        compose.waitForIdle()
        compose.onNodeWithText(string(R.string.resample_in_app)).assertExists()
    }

    @Test
    fun versionIsTheLastItem() {
        showTop(SettingsState())

        val text = "${string(R.string.app_name)} $VERSION"
        scrollTo(text)
        val versionTop = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
        val licensesTop = compose.onNodeWithText(string(R.string.licenses)).fetchSemanticsNode().boundsInRoot.top
        assertTrue(licensesTop < versionTop)
    }

    @Test
    fun licensesShowEveryNotice() {
        compose.setContent { MireliaTheme { LicensesRoute(onBack = {}) } }

        val notices = readNotices(compose.activity.assets)
        notices.forEach { scrollTo(it.names.joinToString()) }
        // One name from each source the build collects from.
        val names = notices.flatMap { it.names }
        assertTrue(names.containsAll(listOf("r8brain-free-src", "Ooura FFT", "androidx.compose.ui")))
        assertTrue(names.any { it.startsWith("symphonia-core ") })
        // The file breaks the line after "to deal"; the page joins the lines of a paragraph.
        scrollTo("to deal in the Software", substring = true)
    }

    @Test
    fun reflowJoinsLinesAndDropsRules() {
        val text = """
            1. Definitions
            --------------

            1.1. "Contributor"
                means each

            *************
            *           *
            *  6. Box   *
            *  -------  *
            *************

            conditions:
                * First
            item
                * Second
        """.trimIndent()
        assertEquals(
            listOf("1. Definitions", "1.1. \"Contributor\" means each", "6. Box", "conditions:\n* First item\n* Second"),
            reflow(text),
        )
    }

    private companion object {
        const val WAIT_MS = 10_000L
        const val VERSION = "0.1.0 (abc1234)"
    }
}
