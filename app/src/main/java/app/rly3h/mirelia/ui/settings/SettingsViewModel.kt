package app.rly3h.mirelia.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rly3h.mirelia.R
import app.rly3h.mirelia.engine.UsbDacOptions
import app.rly3h.mirelia.settings.CharsetHint
import app.rly3h.mirelia.settings.RootRemap
import app.rly3h.mirelia.settings.SettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsState(
    val remaps: List<RootRemap> = emptyList(),
    val charsetHint: CharsetHint = CharsetHint.AUTO,
    val scanning: Boolean = false,
    /** What the connected USB DAC lists; null when none is connected. */
    val usbDac: UsbDacOptions? = null,
    /** Saved values; 0 is Auto. They may differ from what the DAC lists. */
    val usbOutputRate: Int = 0,
    val usbOutputBits: Int = 0,
    val engineResampleOther: Boolean = false,
    val otherOutputRate: Int = 0,
    /** The rate Auto resolves to for the other outputs; 0 when unknown or a USB DAC is routed. */
    val otherAutoRate: Int = 0,
    /** False until the stores are read, so a page does not show the defaults first. */
    val loaded: Boolean = true,
)

/** Why a remap cannot be saved. The rules are those of [SettingsStore.setRemaps]. */
enum class RemapError(@StringRes val message: Int) {
    BLANK_FROM(R.string.remap_from_blank),
    NEWLINE(R.string.remap_single_line),
}

fun validateRemap(remap: RootRemap): RemapError? = when {
    remap.from.isBlank() -> RemapError.BLANK_FROM
    remap.from.any { it == '\n' || it == '\r' } || remap.to.any { it == '\n' || it == '\r' } -> RemapError.NEWLINE
    else -> null
}

/**
 * The settings the Settings screen edits. Changing the charset hint only stores it: the
 * activity re-reads the legacy rows when it sees the stored hint change. [scan] is called with
 * `force = true` by [rescan]. [usbDacOptions] emits what the connected USB DAC lists,
 * [otherAutoRate] the rate Auto resolves to for the other outputs.
 */
class SettingsViewModel(
    private val settings: SettingsStore,
    usbDacOptions: Flow<UsbDacOptions?>,
    private val scan: suspend (force: Boolean) -> Unit,
    otherAutoRate: Flow<Int> = flowOf(0),
) : ViewModel() {
    private val scanning = MutableStateFlow(false)

    val state: StateFlow<SettingsState> = combine(settings.remaps, settings.charsetHint, scanning) { remaps, hint, scanning ->
        SettingsState(remaps = remaps, charsetHint = hint, scanning = scanning)
    }
        .combine(usbDacOptions) { state, usbDac -> state.copy(usbDac = usbDac) }
        .combine(settings.usbOutputRate) { state, hz -> state.copy(usbOutputRate = hz) }
        .combine(settings.usbOutputBits) { state, bits -> state.copy(usbOutputBits = bits) }
        .combine(settings.engineResampleOther) { state, on -> state.copy(engineResampleOther = on) }
        .combine(settings.otherOutputRate) { state, hz -> state.copy(otherOutputRate = hz) }
        .combine(otherAutoRate) { state, hz -> state.copy(otherAutoRate = hz) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SettingsState(loaded = false))

    /** Appends [remap], or replaces the one at [index] when it is not null. An invalid remap is ignored. */
    fun saveRemap(index: Int?, remap: RootRemap) {
        if (validateRemap(remap) != null) return
        viewModelScope.launch {
            // Read again, so two quick edits both apply.
            val list = settings.remaps.first().toMutableList()
            if (index == null) list.add(remap) else if (index in list.indices) list[index] = remap else return@launch
            settings.setRemaps(list)
        }
    }

    fun deleteRemap(index: Int) {
        viewModelScope.launch {
            val list = settings.remaps.first().toMutableList()
            if (index !in list.indices) return@launch
            list.removeAt(index)
            settings.setRemaps(list)
        }
    }

    fun setCharsetHint(hint: CharsetHint) {
        viewModelScope.launch { settings.setCharsetHint(hint) }
    }

    fun setUsbOutputRate(hz: Int) {
        viewModelScope.launch { settings.setUsbOutputRate(hz) }
    }

    fun setUsbOutputBits(bits: Int) {
        viewModelScope.launch { settings.setUsbOutputBits(bits) }
    }

    fun setEngineResampleOther(on: Boolean) {
        viewModelScope.launch { settings.setEngineResampleOther(on) }
    }

    fun setOtherOutputRate(hz: Int) {
        viewModelScope.launch { settings.setOtherOutputRate(hz) }
    }

    fun rescan() {
        if (!scanning.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                scan(true)
            } finally {
                scanning.value = false
            }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
