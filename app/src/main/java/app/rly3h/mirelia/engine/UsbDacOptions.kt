package app.rly3h.mirelia.engine

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * What the connected USB DAC lists, for the output pickers: the distinct rates and bit depths
 * over its integer mixer entries, ascending.
 */
data class UsbDacOptions(val rates: List<Int>, val bits: List<Int>)

/**
 * Distinct values over all integer entries, of any channel count and either tier, whose rate is
 * in [OutputSelection.USB_RATE_RANGE]. The pickers apply to every track, so an entry is listed
 * even when only some tracks (by channel count) can use it. Null when no entry is left.
 */
fun usbDacOptionsOf(entries: List<MixerEntry>): UsbDacOptions? {
    val usable = entries.filter { it.format != PcmFormat.FLOAT && it.sampleRate in OutputSelection.USB_RATE_RANGE }
    if (usable.isEmpty()) return null
    return UsbDacOptions(
        rates = usable.map { it.sampleRate }.distinct().sorted(),
        bits = usable.map { it.format.bits }.distinct().sorted(),
    )
}

/**
 * Emits now and after each device change: null when no USB media device is routed or it lists
 * no integer entry. Registers [source]'s route listener while collected and removes it on
 * cancel; the queries run on [dispatcher], because they are binder calls.
 *
 * The device callback can fire before the media route reaches a newly connected DAC, so the
 * result may stay null until the next device change or until the flow is collected again.
 */
fun usbDacOptionsFlow(source: AudioRouteSource, dispatcher: CoroutineDispatcher): Flow<UsbDacOptions?> =
    callbackFlow {
        source.setRouteListener { trySend(Unit) }
        trySend(Unit)
        awaitClose { source.setRouteListener(null) }
    }
        .conflate()
        .map { source.usbMediaDeviceId()?.let { usbDacOptionsOf(source.mixerEntries(it)) } }
        .flowOn(dispatcher)
