package app.rly3h.mirelia.engine

const val END_SLACK_MS = 300L
const val MIN_WAKE_MS = 250L
const val MAX_WAKE_MS = 30_000L
const val STALL_WAKE_MS = 2_000L

/**
 * Delay until the next poll, or null when no poll is needed.
 *
 * [positionMs] is the wrapper's trusted position, never a raw engine frame: right after a
 * load the published frame and total still belong to the previous track.
 * [durationMs] is the current item's duration if > 0, else the engine's total converted to ms
 * when the engine token matches the current item, else -1.
 */
fun nextWakeDelayMs(state: EngineState, positionMs: Long, durationMs: Long): Long? = when {
    state == EngineState.PLAYING && durationMs > 0 ->
        (durationMs - positionMs + END_SLACK_MS).coerceIn(MIN_WAKE_MS, MAX_WAKE_MS)
    state == EngineState.PLAYING -> MAX_WAKE_MS
    state == EngineState.STALLED -> STALL_WAKE_MS
    else -> null
}
