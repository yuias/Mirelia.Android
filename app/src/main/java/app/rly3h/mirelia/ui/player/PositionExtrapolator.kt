package app.rly3h.mirelia.ui.player

/**
 * The playback position read as [positionMs] at [atElapsedMs] (`SystemClock.elapsedRealtime`),
 * moved forward by the clock while [isPlaying]. [durationMs] is not positive when unknown.
 */
data class PositionExtrapolator(
    val positionMs: Long,
    val atElapsedMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
) {
    private val hasDuration get() = durationMs > 0

    /** The position at [nowElapsedMs]: frozen while paused, never past a known duration. */
    fun at(nowElapsedMs: Long): Long {
        val position = if (isPlaying) positionMs + (nowElapsedMs - atElapsedMs).coerceAtLeast(0) else positionMs
        return if (hasDuration) position.coerceAtMost(durationMs) else position
    }

    /**
     * Milliseconds from [nowElapsedMs] until the position next crosses a whole second, or the
     * duration if that comes first. Null when no tick is due: paused, or already at the
     * duration (where a delay would shrink towards zero and spin).
     */
    fun delayToNextSecondMs(nowElapsedMs: Long): Long? {
        if (!isPlaying) return null
        val position = at(nowElapsedMs)
        if (hasDuration && position >= durationMs) return null
        val toSecond = 1000 - position.mod(1000L)
        return if (hasDuration) minOf(toSecond, durationMs - position) else toSecond
    }
}
