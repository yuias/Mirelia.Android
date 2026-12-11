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
 * no integer entry. The device callback can fire before the media route reaches a newly
 * connected DAC, so the result may stay null until the next device change or until the flow is
 * collected again.
 */
fun usbDacOptionsFlow(source: AudioRouteSource, dispatcher: CoroutineDispatcher): Flow<UsbDacOptions?> =
    routeFlow(source, dispatcher) { source.usbMediaDeviceId()?.let { usbDacOptionsOf(source.mixerEntries(it)) } }

/**
 * The rate "Output rate: Auto" of the other outputs resolves to, as the engine computes it from
 * [probe] of the OS route (device 0); 0 while a USB DAC is routed (those settings do not apply
 * there) or when the probe gives no usable rate. Emits now and after each device change. A
 * change that adds or removes no device, such as a new Bluetooth codec setting, is seen only
 * when the flow is collected again.
 */
fun otherAutoRateFlow(
    source: AudioRouteSource,
    probe: (deviceId: Int) -> ProbedOutput?,
    dispatcher: CoroutineDispatcher,
): Flow<Int> = routeFlow(source, dispatcher) { if (source.usbMediaDeviceId() != null) 0 else autoOutputRate(probe(0)) }

/**
 * [read] now and after each device change. Registers [source]'s route listener while collected
 * and removes it on cancel; [read] runs on [dispatcher], because it makes binder calls.
 */
private fun <T> routeFlow(source: AudioRouteSource, dispatcher: CoroutineDispatcher, read: () -> T): Flow<T> =
    callbackFlow {
        source.setRouteListener { trySend(Unit) }
        trySend(Unit)
        awaitClose { source.setRouteListener(null) }
    }
        .conflate()
        .map { read() }
        .flowOn(dispatcher)
