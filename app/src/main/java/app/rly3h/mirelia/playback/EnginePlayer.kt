package app.rly3h.mirelia.playback

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import app.rly3h.mirelia.engine.AudioEngine
import app.rly3h.mirelia.engine.EngineItem
import app.rly3h.mirelia.engine.OutputPath
import app.rly3h.mirelia.engine.OutputStatus
import app.rly3h.mirelia.engine.PlaybackSnapshot
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.random.Random

/**
 * A Media3 [Player] over [AudioEngine] and a [PlaybackQueue]. `MediaItem.mediaId` is the
 * absolute file path.
 *
 * Every handler updates local state, calls the engine and returns at once; what the engine
 * reports comes back through its listener (on [looper]) followed by [invalidateState]. The
 * engine is created through [engineFactory] because it needs this player's listener.
 *
 * [clock] must run on the same time base as the clock of the [AudioEngine] that
 * [engineFactory] builds (`SystemClock.elapsedRealtime` in production), because the engine's
 * snapshots carry `atElapsedRealtimeMs` and the position is extrapolated from it.
 *
 * Auto-advance is gapless: the entry [PlaybackQueue.autoAdvanceIndex] names is kept preloaded in
 * the engine's Next slot. When the engine cannot preload it (it rejects it, or none was set in
 * time), the entry is loaded as Current once the engine reports that the current one ended.
 *
 * With a [focus], a play requests audio focus first and a denied request leaves the player
 * paused. [AudioFocusPolicy] decides what each focus change does; the pauses it did not cause
 * (the user's, becoming noisy, device lost) are passed to it so that a later gain does not
 * resume them. Without a [focus], none of this happens.
 *
 * With an [artwork] loader, the current item's metadata carries the loaded picture as
 * `artworkData`; other items never do, so the queue sent to controllers stays small. The load
 * starts when the current item changes and the state is refreshed when it completes.
 */
@OptIn(UnstableApi::class)
class EnginePlayer(
    engineFactory: (AudioEngine.Listener) -> AudioEngine,
    private val clock: () -> Long,
    random: Random = Random.Default,
    looper: Looper = Looper.getMainLooper(),
    private val focus: AudioFocus? = null,
    private val artwork: ((path: String) -> ListenableFuture<ByteArray?>)? = null,
) : SimpleBasePlayer(looper) {
    private val queue = PlaybackQueue(random)

    /** The `MediaItem` of every queue entry, by uid. */
    private var mediaItems = emptyMap<Long, MediaItem>()

    // Artwork of the current entry. A load belongs to one uid; a result for another is dropped.
    private val loopHandler = Handler(looper)
    private var artworkUid: Long? = null
    private var artworkData: ByteArray? = null
    private var artworkLoad: ListenableFuture<ByteArray?>? = null

    private var prepared = false
    private var playWhenReady = false
    private var playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST

    /** The current entry finished with no entry to advance to. */
    private var ended = false
    private var error: PlaybackException? = null
    private var released = false

    /** Consecutive failed loads and playback errors. */
    private var failures = 0

    // Engine tokens: a fresh one per load, so a reload of the same entry is told apart from
    // the earlier load, and late callbacks of the earlier one are dropped. The map holds only
    // the current and the next token.
    private var lastToken = 0L
    private var currentToken = 0L

    /** Token of the Next load the engine holds; 0 when none, or when the engine rejected it. */
    private var nextToken = 0L

    /** The entry last handed to `setNext`, also after a rejection so that it is not retried. */
    private var preloadedUid = 0L
    private val tokenToUid = HashMap<Long, Long>()

    /** Latest engine snapshot of the current token; null until one arrives after a load. */
    private var snapshot: PlaybackSnapshot? = null
    private var loadStartMs = 0L

    // The extrapolation base: the position at clock reading positionAtMs.
    private var positionMs = 0L
    private var positionAtMs = 0L
    private var positionRuns = false

    private val policy = AudioFocusPolicy()

    /** The path of the last output status, which decides between a duck and a pause. */
    private var lastPath = OutputPath.NONE

    /** The gain last handed to the engine for ducking. */
    private var duckVolume = 1f

    /** Whether the last focus request was granted and not abandoned since. */
    private var holdsFocus = false

    /**
     * A focus gain would resume playback. [BecomingNoisyHandler] keeps its receiver registered
     * meanwhile, because an unplug during such a pause must not be followed by a resume on the
     * speaker.
     */
    internal val isFocusResumePending: Boolean get() = policy.resumePending

    private val engineListener = object : AudioEngine.Listener {
        override fun onSnapshot(s: PlaybackSnapshot) {
            if (!isCurrent(s.token)) return
            snapshot = s
            setPosition(s.positionMs, s.isPlaying && !s.isBuffering, s.atElapsedRealtimeMs)
            // Real progress, not just a successful load: a track that starts and then fails
            // must still count, or a queue of broken files would never stop.
            if (s.isPlaying && s.positionMs > loadStartMs) failures = 0
            invalidate()
        }

        override fun onAdvanced(token: Long) {
            // A user skip has promoted the preloaded entry already.
            if (released || token == currentToken) return
            if (token == nextToken) {
                val index = queue.entries.indexOfFirst { it.uid == preloadedUid }
                if (index >= 0) {
                    promoteNext(index)
                    syncNext()
                    invalidate()
                    return
                }
            }
            // The engine advanced into a Next that an edit had replaced meanwhile (an older
            // token), so audio and queue disagree. Treat it as the end of the current entry.
            if (token > currentToken && currentToken != 0L && !ended) {
                // With nothing to load, the engine would keep playing the replaced entry.
                if (queue.autoAdvanceIndex() == null) engine.stop()
                advanceOrEnd()
                invalidate()
            }
        }

        override fun onNextRejected(token: Long) {
            if (token == 0L || token != nextToken) return
            tokenToUid.remove(token)
            nextToken = 0
        }

        override fun onCurrentEnded(token: Long) {
            if (!isCurrent(token) || ended) return
            failures = 0
            advanceOrEnd()
            invalidate()
        }

        override fun onOutput(status: OutputStatus) {
            lastPath = status.path
        }

        override fun onError(token: Long, code: Int) {
            if (!isCurrent(token) || ended) return
            if (code == ERR_DEVICE_LOST) {
                // The engine's recovery (reopen and reload) failed and it stays paused, keeping
                // the item and position for a resume. The track is not at fault, so nothing is
                // counted or skipped. The output route disappearing is what "becoming noisy"
                // reports.
                setPosition(currentPositionMs(), false, clock())
                playWhenReady = false
                playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
                policy.pause()
                invalidate()
                return
            }
            if (++failures >= MAX_FAILURES) {
                setPosition(currentPositionMs(), false, clock())
                engine.stop()
                prepared = false
                dropCurrentToken()
                error = PlaybackException(
                    "Playback failed $failures times in a row (engine code $code)",
                    null,
                    PlaybackException.ERROR_CODE_DECODING_FAILED,
                )
            } else {
                advanceOrEnd()
            }
            invalidate()
        }
    }

    private val engine: AudioEngine = engineFactory(engineListener)

    init {
        focus?.setListener { change ->
            if (released) return@setListener
            applyFocusDecision(policy.focusChange(change, lastPath))
            invalidate()
        }
    }

    override fun getState(): State {
        val entries = queue.entries
        val currentUid = queue.current?.uid
        if (currentUid != artworkUid) startArtworkLoad(currentUid)
        val playlist = entries.map { entry ->
            val item = mediaItems.getValue(entry.uid)
            MediaItemData.Builder(entry.uid)
                .setMediaItem(item)
                .setMediaMetadata(metadataOf(entry.uid, item))
                .setIsSeekable(true)
                .apply { durationOf(item)?.let { setDurationUs(it * 1000) } }
                .build()
        }
        val playbackState = when {
            error != null || !prepared || entries.isEmpty() -> Player.STATE_IDLE
            ended -> Player.STATE_ENDED
            snapshot?.isBuffering == true -> Player.STATE_BUFFERING
            else -> Player.STATE_READY
        }
        val hasItems = entries.isNotEmpty()
        val commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_RELEASE,
            Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_SET_SHUFFLE_MODE,
            Player.COMMAND_SET_REPEAT_MODE,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
        ).apply {
            if (hasItems) {
                addAll(
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                    Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                    // Previous always works: past the restart threshold it restarts the item.
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                )
            }
            if (queue.previousIndex() != null) add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            if (queue.nextIndex() != null) {
                addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            }
        }.build()
        val currentItem = queue.current?.let { mediaItems.getValue(it.uid) }
        val playlistTimeline = State.Builder().setPlaylist(playlist).build().timeline
        val duration = currentItem?.let(::durationOf)
        val base = positionMs
        val at = positionAtMs
        val runs = positionRuns
        val position = PositionSupplier {
            val now = if (runs) base + (clock() - at).coerceAtLeast(0) else base
            if (duration != null && duration > 0) now.coerceAtMost(duration) else now
        }
        return State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(playWhenReady, playWhenReadyReason)
            .setPlaybackState(playbackState)
            .setPlayerError(error)
            // SimpleBasePlayer's own playlist timeline ignores the shuffle order ("TODO: Support
            // shuffle order"), so its next/previous/first/last would follow the list order.
            .setPlaylist(
                ShuffledTimeline(playlistTimeline, queue.shuffleOrder()),
                Tracks.EMPTY,
                currentUid?.let { metadataOf(it, currentItem!!) },
            )
            .setRepeatMode(
                when (queue.repeat) {
                    RepeatMode.OFF -> Player.REPEAT_MODE_OFF
                    RepeatMode.ALL -> Player.REPEAT_MODE_ALL
                    RepeatMode.ONE -> Player.REPEAT_MODE_ONE
                },
            )
            .setShuffleModeEnabled(queue.shuffle)
            .setCurrentMediaItemIndex(queue.currentIndex.coerceAtLeast(0))
            .setContentPositionMs(position)
            .build()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        val wasPrepared = prepared
        queue.set(mediaItems.map { it.mediaId }, startIndex.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0)))
        this.mediaItems = queue.entries.zip(mediaItems) { entry, item -> entry.uid to item }.toMap()
        val start = if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs
        ended = false
        error = null
        failures = 0
        snapshot = null
        setPosition(start, false, clock())
        when {
            queue.current == null -> {
                if (wasPrepared) engine.stop()
                dropCurrentToken()
            }
            wasPrepared -> load(start)
            else -> dropCurrentToken()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (prepared) return Futures.immediateVoidFuture()
        // A stop abandons focus but keeps playWhenReady, so the load below would play without it.
        if (playWhenReady && focus != null && !holdsFocus) requestFocusToPlay()
        prepared = true
        ended = false
        error = null
        failures = 0
        if (queue.current != null) load(currentPositionMs())
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        // A denied request keeps the player paused (or pauses it, when it was playing).
        if (playWhenReady && focus != null && !requestFocusToPlay()) return Futures.immediateVoidFuture()
        applyPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        if (!playWhenReady) policy.pause()
        return Futures.immediateVoidFuture()
    }

    /**
     * Pauses with the reason [Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY]; the
     * `Player` API has no way to pass a reason to `pause()`. Must be called on the player's
     * application looper. When already paused it keeps that pause's reason and only clears a
     * pending focus resume, so a later focus gain cannot resume on the new route.
     */
    internal fun pauseForBecomingNoisy() {
        if (released) return
        if (!playWhenReady) {
            // Paused by focus loss: the pause keeps its reason, but a gain must not resume it.
            if (focus != null) policy.pause()
            return
        }
        applyPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
        policy.pause()
        invalidate()
    }

    private fun applyPlayWhenReady(playWhenReady: Boolean, reason: Int) {
        this.playWhenReady = playWhenReady
        playWhenReadyReason = reason
        // At the end there is nothing to resume; replaying is an explicit seek.
        if (prepared && !ended && queue.current != null) {
            if (playWhenReady) engine.play() else engine.pause()
        }
    }

    /** Requests focus for a play and applies the decision; true when playing is allowed. */
    private fun requestFocusToPlay(): Boolean {
        val decision = policy.requestPlay(focus!!.request())
        holdsFocus = decision.allowPlay
        applyFocusDecision(decision)
        return decision.allowPlay
    }

    /**
     * Applies what [AudioFocusPolicy] decided after a play request or a focus change. The
     * decision of [AudioFocusPolicy.pause] is not applied: the caller has paused already, with
     * its own reason.
     */
    private fun applyFocusDecision(decision: FocusDecision) {
        if (decision.volume != duckVolume) {
            duckVolume = decision.volume
            engine.setVolume(decision.volume)
        }
        if (!decision.allowPlay && playWhenReady) {
            applyPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        } else if (decision.shouldResume && !playWhenReady) {
            applyPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        }
        if (decision.abandon) {
            holdsFocus = false
            focus?.abandon()
        }
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        // SimpleBasePlayer forwards out-of-range and C.INDEX_UNSET indices unchecked.
        if (mediaItemIndex !in queue.entries.indices) return Futures.immediateVoidFuture()
        val target = if (positionMs == C.TIME_UNSET) 0 else positionMs
        if (mediaItemIndex == queue.currentIndex && !ended) {
            setPosition(target, positionRuns, clock())
            if (prepared) engine.seekTo(target)
        } else if (prepared && !ended && target == 0L && nextToken != 0L &&
            queue.entries[mediaItemIndex].uid == preloadedUid
        ) {
            // The preloaded entry: the engine skips into it without a gap.
            failures = 0
            engine.skipToNext(promoteNext(mediaItemIndex), playWhenReady)
            syncNext()
        } else {
            // Another entry, or the same one after it ended: a new load with a new token.
            queue.jumpTo(mediaItemIndex)
            ended = false
            failures = 0
            snapshot = null
            setPosition(target, false, clock())
            if (prepared) load(target) else dropCurrentToken()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        val hadCurrent = queue.current != null
        val at = index.coerceIn(0, queue.entries.size)
        queue.add(at, mediaItems.map { it.mediaId })
        val added = queue.entries.subList(at, at + mediaItems.size).zip(mediaItems) { entry, item -> entry.uid to item }
        this.mediaItems += added
        // The first entries of an empty queue make the first of them current.
        if (!hadCurrent && queue.current != null) {
            ended = false
            failures = 0
            setPosition(0, false, clock())
            if (prepared) load(0)
        }
        syncNext()
        return Futures.immediateVoidFuture()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        val size = queue.entries.size
        val to = toIndex.coerceAtMost(size)
        if (fromIndex !in 0 until to) return Futures.immediateVoidFuture()
        val before = queue.current?.uid
        val wasEnded = ended
        val ranOffEnd = queue.remove(fromIndex, to)
        val uids = queue.entries.map { it.uid }.toSet()
        mediaItems = mediaItems.filterKeys { it in uids }
        if (queue.current?.uid != before) {
            // The current entry was removed; whatever the queue picked now starts from 0.
            failures = 0
            snapshot = null
            setPosition(0, false, clock())
            // ExoPlayer ends playback when the current entry is removed with nothing after it
            // under repeat OFF, but only from READY/BUFFERING: from IDLE it stays IDLE, and an
            // ended player stays ended instead of starting the entry that took over.
            val keepEnded = prepared && (ranOffEnd || wasEnded) && queue.current != null
            ended = keepEnded
            when {
                !prepared -> dropCurrentToken()
                queue.current == null -> {
                    engine.stop()
                    dropCurrentToken()
                }
                keepEnded -> {
                    // An ended player is already draining its tail; stopping would cut it.
                    if (!wasEnded) engine.stop()
                    dropCurrentToken()
                }
                else -> load(0)
            }
        }
        syncNext()
        return Futures.immediateVoidFuture()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        val size = queue.entries.size
        val to = toIndex.coerceAtMost(size)
        if (fromIndex !in 0 until to) return Futures.immediateVoidFuture()
        // The current entry moves with the queue, so the engine is untouched.
        queue.move(fromIndex, to, newIndex.coerceIn(0, size - (to - fromIndex)))
        syncNext()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        queue.shuffle = shuffleModeEnabled
        syncNext()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        queue.repeat = when (repeatMode) {
            Player.REPEAT_MODE_ALL -> RepeatMode.ALL
            Player.REPEAT_MODE_ONE -> RepeatMode.ONE
            else -> RepeatMode.OFF
        }
        syncNext()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        setPosition(currentPositionMs(), false, clock())
        engine.stop()
        prepared = false
        ended = false
        error = null
        failures = 0
        snapshot = null
        dropCurrentToken()
        if (focus != null) {
            // Nothing is left to resume, and no gain arrives after the abandon.
            policy.pause()
            holdsFocus = false
            focus.abandon()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        released = true
        artworkLoad?.cancel(true)
        artworkLoad = null
        focus?.setListener(null)
        focus?.abandon()
        engine.release()
        return Futures.immediateVoidFuture()
    }

    /** Loads the current entry as the engine's Current under a fresh token. */
    private fun load(startMs: Long) {
        val entry = queue.current ?: return
        dropCurrentToken()
        currentToken = ++lastToken
        tokenToUid[currentToken] = entry.uid
        loadStartMs = startMs
        snapshot = null
        setPosition(startMs, false, clock())
        engine.setCurrent(engineItem(currentToken, entry), startMs, playWhenReady)
        // A new engine session has no Next.
        syncNext()
    }

    private fun engineItem(token: Long, entry: QueueEntry) =
        EngineItem(token, entry.path, durationOf(mediaItems.getValue(entry.uid)) ?: 0)

    /**
     * Keeps the engine's Next slot on the entry that plays when the current one ends. Called
     * after every change of the current entry, the queue, shuffle or repeat. An entry that was
     * handed over already, or that the engine rejected, is not sent again.
     */
    private fun syncNext() {
        val wanted = queue.autoAdvanceIndex()
            ?.takeIf { prepared && !ended && currentToken != 0L }
            ?.let { queue.entries[it] }
        if ((wanted?.uid ?: 0L) == preloadedUid) return
        forgetNext()
        if (wanted == null) {
            engine.setNext(null)
            return
        }
        preloadedUid = wanted.uid
        nextToken = ++lastToken
        tokenToUid[nextToken] = wanted.uid
        engine.setNext(engineItem(nextToken, wanted))
    }

    /**
     * Makes the preloaded entry at [index] the current one under its own token. The engine
     * holds it as Current already (it advanced, or the caller asks it to skip).
     */
    private fun promoteNext(index: Int): EngineItem {
        val entry = queue.entries[index]
        queue.advanceTo(index)
        tokenToUid.remove(currentToken)
        currentToken = nextToken
        nextToken = 0
        preloadedUid = 0
        failures = 0
        loadStartMs = 0
        snapshot = null
        setPosition(0, false, clock())
        return engineItem(currentToken, entry)
    }

    /** Forgets the Next the engine holds, because the engine dropped it or it is replaced. */
    private fun forgetNext() {
        tokenToUid.remove(nextToken)
        nextToken = 0
        preloadedUid = 0
    }

    private fun dropCurrentToken() {
        tokenToUid.remove(currentToken)
        currentToken = 0
        forgetNext()
    }

    private fun isCurrent(token: Long) =
        !released && token != 0L && token == currentToken && tokenToUid[token] == queue.current?.uid

    /** After the current entry ended or failed: the next entry, or the end of the queue. */
    private fun advanceOrEnd() {
        val next = queue.autoAdvanceIndex()
        if (next == null) {
            setPosition(currentPositionMs(), false, clock())
            ended = true
            return
        }
        queue.advanceTo(next)
        load(0)
    }

    private fun setPosition(ms: Long, runs: Boolean, atMs: Long) {
        positionMs = ms
        positionAtMs = atMs
        positionRuns = runs
    }

    private fun currentPositionMs(): Long =
        if (positionRuns) positionMs + (clock() - positionAtMs).coerceAtLeast(0) else positionMs

    private fun durationOf(item: MediaItem): Long? = item.mediaMetadata.durationMs?.takeIf { it > 0 }

    private fun metadataOf(uid: Long, item: MediaItem): MediaMetadata {
        val data = artworkData?.takeIf { uid == artworkUid } ?: return item.mediaMetadata
        return item.mediaMetadata.buildUpon().setArtworkData(data, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build()
    }

    /** Called from [getState], the one place every change of the current entry passes through. */
    private fun startArtworkLoad(uid: Long?) {
        artworkLoad?.cancel(true)
        artworkLoad = null
        artworkUid = uid
        artworkData = null
        if (artwork == null || uid == null || released) return
        val future = artwork.invoke(mediaItems.getValue(uid).mediaId)
        artworkLoad = future
        Futures.addCallback(
            future,
            object : FutureCallback<ByteArray?> {
                override fun onSuccess(result: ByteArray?) {
                    if (released || result == null || artworkUid != uid || artworkLoad !== future) return
                    artworkData = result
                    invalidate()
                }

                // A failed or cancelled load leaves the item without artwork.
                override fun onFailure(t: Throwable) = Unit
            },
            { loopHandler.post(it) },
        )
    }

    private fun invalidate() {
        if (!released) invalidateState()
    }

    private companion object {
        const val MAX_FAILURES = 3

        /** `AudioEngine`'s code for a lost or changed output device. */
        const val ERR_DEVICE_LOST = -3
    }
}

/**
 * [base] with [order] (a permutation of the window indices) as the shuffled play order.
 * Media3 asks for the shuffled order only with `shuffleModeEnabled` true, and navigates with
 * repeat ONE turned into OFF, so ONE keeps the plain [Timeline] meaning here.
 */
@OptIn(UnstableApi::class)
private class ShuffledTimeline(private val base: Timeline, private val order: IntArray) : Timeline() {
    private val positionOf = IntArray(order.size).also { positions ->
        order.forEachIndexed { position, window -> positions[window] = position }
    }

    override fun getWindowCount() = base.windowCount

    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window =
        base.getWindow(windowIndex, window, defaultPositionProjectionUs)

    override fun getPeriodCount() = base.periodCount

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
        base.getPeriod(periodIndex, period, setIds)

    override fun getIndexOfPeriod(uid: Any) = base.getIndexOfPeriod(uid)

    override fun getUidOfPeriod(periodIndex: Int): Any = base.getUidOfPeriod(periodIndex)

    override fun getFirstWindowIndex(shuffleModeEnabled: Boolean) =
        if (shuffleModeEnabled && order.isNotEmpty()) order.first() else super.getFirstWindowIndex(false)

    override fun getLastWindowIndex(shuffleModeEnabled: Boolean) =
        if (shuffleModeEnabled && order.isNotEmpty()) order.last() else super.getLastWindowIndex(false)

    override fun getNextWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int {
        if (!shuffleModeEnabled || repeatMode == Player.REPEAT_MODE_ONE) {
            return super.getNextWindowIndex(windowIndex, repeatMode, shuffleModeEnabled)
        }
        val position = positionOf[windowIndex]
        return when {
            position < order.lastIndex -> order[position + 1]
            repeatMode == Player.REPEAT_MODE_ALL -> order.first()
            else -> C.INDEX_UNSET
        }
    }

    override fun getPreviousWindowIndex(windowIndex: Int, repeatMode: Int, shuffleModeEnabled: Boolean): Int {
        if (!shuffleModeEnabled || repeatMode == Player.REPEAT_MODE_ONE) {
            return super.getPreviousWindowIndex(windowIndex, repeatMode, shuffleModeEnabled)
        }
        val position = positionOf[windowIndex]
        return when {
            position > 0 -> order[position - 1]
            repeatMode == Player.REPEAT_MODE_ALL -> order.last()
            else -> C.INDEX_UNSET
        }
    }
}
