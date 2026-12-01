package app.rly3h.mirelia.engine

import java.util.concurrent.Executor

/**
 * [token] is fresh per `EnginePlayer` load and never 0. [AudioEngine] reuses it only when it
 * re-loads the same item itself (after a drain or a planned reopen).
 */
data class EngineItem(val token: Long, val path: String, val durationMs: Long)

data class PlaybackSnapshot(
    val token: Long,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val positionMs: Long,
    val atElapsedRealtimeMs: Long,
)

/**
 * Drives one [EngineApi]. The wrapper, not the engine, is the authority for the current and
 * next item, the position and the playing intent; engine readings are used only where they
 * are trustworthy (see [trustedPositionMs]).
 *
 * Every public method posts to [scheduler]; every [EngineApi] call runs on that thread.
 */
class AudioEngine(
    private val api: EngineApi,
    private val scheduler: EngineScheduler,
    private val clock: () -> Long,
    private val callbackExecutor: Executor,
    private val listener: Listener,
    private val routing: OutputRouting = OutputRouting.Default,
) {
    /** Invoked on the callback executor. */
    interface Listener {
        fun onSnapshot(s: PlaybackSnapshot)

        /**
         * The engine moved into a Next item: by itself, or because of [skipToNext]. Also fires
         * for a Next that was replaced or cleared while the engine was already taking it.
         */
        fun onAdvanced(token: Long)

        /** The current item finished and nothing was preloaded. */
        fun onCurrentEnded(token: Long)

        /**
         * Next was not preloaded (the engine refused it, or it does not fit the applied mixer
         * plan: on a USB resample plan, its own entry or its resample target is not the applied
         * entry); it can still be loaded as Current later.
         */
        fun onNextRejected(token: Long)

        fun onError(token: Long, code: Int)

        /**
         * The output changed: a stream was loaded or the device closed, or on a fixed-rate stream
         * the track's path changed (an advance to another rate, a gain change). Only posted on
         * change.
         */
        fun onOutput(status: OutputStatus) {}
    }

    private enum class Session {
        NONE,

        ACTIVE,

        /** The engine drained its queue and sits Idle with its worker alive. */
        DRAINED,

        /**
         * The device is closed; the current item, its rate and the position are kept so that
         * `play` can resume. Unrelated to [destroyed], which ends the whole wrapper.
         */
        RELEASED,
    }

    // Engine-thread state.
    private var session = Session.NONE
    private var currentItem: EngineItem? = null
    private var nextItem: EngineItem? = null

    /**
     * Next items that [setNext] replaced or cleared in this session. Upstream's worker takes
     * Next at the end of the decode, but publishes its token up to `decode_ahead_ms` later, so
     * an edit in that window leaves the engine playing an item that is no longer the Next.
     * Cleared by every new Current load and every advance.
     */
    private val supersededNext = mutableListOf<EngineItem>()

    /** Source rate of [currentItem], 0 until a load of it succeeded. */
    private var knownRate = 0
    private var positionMs = 0L

    /** The current item drained on its own and was not seeked since. */
    private var endReached = false
    private val frameAnchor = FrameAnchor()
    private var lastReadMs = 0L
    private var isPlaying = false
        set(value) {
            if (field != value) frameAnchor.onPlayingChanged(value, clock())
            field = value
        }

    /** The plan the open device was configured with; null while the device is closed. */
    private var applied: OutputPlan? = null

    /**
     * The fixed output rate the open device was asked for, 0 when it follows each source (also
     * after the fixed-rate fallback, so later tracks keep the device and do not retry the
     * failing open). Reset by every close.
     */
    private var appliedRate = 0

    /** What the open stream turned out to be; [OutputStatus.NONE] while the device is closed. */
    private var status = OutputStatus.NONE

    /** The last status handed to the listener. */
    private var postedStatus = OutputStatus.NONE

    /** The volume the caller asked for, which a bit-perfect output does not apply. */
    private var gain = 1f

    /** The volume the engine itself has, which is 1.0 until the first `setVolume`. */
    private var engineGain = 1f
    private var destroyed = false

    /**
     * Whether the retry that [RECOVERY_KEY] has pending resumes playback. Only meaningful while
     * that key is pending; every later command that touches the session cancels the retry.
     */
    private var recoveryResume = false

    init {
        onEngineThread { api.listenForWake { scheduler.post { if (!destroyed) poll() } } }
    }

    fun setCurrent(item: EngineItem, startMs: Long, play: Boolean) =
        onEngineThread { setCurrentNow(item, startMs.coerceAtLeast(0), play) }

    /** Null clears Next. */
    fun setNext(item: EngineItem?) = onEngineThread { setNextNow(item) }

    /**
     * Moves to [item], which the caller believes is the preloaded Next. When it still is, the
     * engine skips into it (upstream flushes the ring, so this is not gapless); otherwise (it
     * was rejected, a drain or release left it stored but not loaded, the skip failed, or the
     * current item is about to end and upstream would ignore the skip) it is loaded as Current,
     * through the planned open. A Next the engine holds always fits the applied output plan, so
     * a skip never needs a reopen.
     * [play] applies only to that fallback, because a skip keeps the engine's play state.
     */
    fun skipToNext(item: EngineItem, play: Boolean) = onEngineThread { skipToNextNow(item, play) }

    fun play() = onEngineThread { playNow() }

    fun pause() = onEngineThread { pauseNow() }

    fun seekTo(ms: Long) = onEngineThread { seekNow(ms.coerceAtLeast(0)) }

    fun stop() = onEngineThread { stopNow() }

    /**
     * The platform's output route changed. Callable from any thread and idempotent: when the
     * open device is no longer the one the route plans, the stream is reopened on the new route
     * and a second call finds the device already matching. An open engine-resample device on
     * `DEFAULT` with Auto rate is also reopened when the route's probed rate changed, which
     * costs one probe per call.
     */
    fun onOutputRouteChanged() = onEngineThread { routeChangedNow() }

    /**
     * Any scaling would change bit-perfect samples, so the gain is only stored on that path;
     * it applies as soon as the path is not bit-perfect.
     */
    fun setVolume(gain: Float) = onEngineThread {
        this.gain = gain
        if (status.path != OutputPath.BIT_PERFECT) {
            api.setVolume(gain)
            engineGain = gain
        }
        // On a fixed-rate device a track on its own entry is bit-perfect only at unity gain, so
        // the gain decides the path. The stream and the track did not change, so the read-back
        // and the status's source rate are reused (`knownRate` is 0 right after a skip).
        val info = status.info
        if (appliedRate > 0 && info != null) {
            val updated = statusOf(info, status.sourceRate)
            if (updated != status) {
                status = updated
                settle()
            }
        }
    }

    fun release() = onEngineThread {
        destroyed = true
        scheduler.cancel(WAKE_KEY)
        scheduler.cancel(RELEASE_KEY)
        scheduler.cancel(RECOVERY_KEY)
        api.listenForWake(null)
        api.release()
        // `api.release` destroys the stream without a `closeDevice`, so nothing is open here.
        applied = null
        appliedRate = 0
        status = OutputStatus.NONE
        routing.clear()
        session = Session.NONE
    }

    private fun onEngineThread(block: () -> Unit) {
        scheduler.post { if (!destroyed) block() }
    }

    private fun setCurrentNow(item: EngineItem, startMs: Long, play: Boolean) {
        val result = openAndLoadCurrent(item, startMs)
        if (result == ERR_DEVICE_LOST) {
            // The device vanished during the open or the load, which `EnginePlayer` treats as
            // "paused, item kept". Keep the item the same way, so a later `play()` still works,
            // and retry like a recovery does.
            scheduler.cancel(RELEASE_KEY)
            api.stop()
            if (applied != null) closeDevice(playOutTail = false)
            session = Session.RELEASED
            currentItem = item
            nextItem = null
            supersededNext.clear()
            knownRate = 0
            positionMs = startMs
            endReached = false
            isPlaying = false
            recoveryResume = play
            postRecoveryRetry()
            return settle()
        }
        if (result != 0) return failCurrent(item.token, result)
        // The new engine session has no Next; the caller sets it again.
        nextItem = null
        applyPlayIntent(play, item.token)
        settle()
    }

    private fun setNextNow(item: EngineItem?) {
        if (item == null && nextItem == null) return
        // The engine may have advanced into the old Next, or drained, without a poll seeing it.
        reconcile(api.position())
        if (session != Session.ACTIVE) {
            // A drained session must not load Next (upstream plays it and then sticks at the
            // end); `playNow` loads it after re-loading Current.
            supersede()
            nextItem = item
            return settle()
        }
        if (nextItem != null) api.clear(SLOT_NEXT)
        supersede()
        nextItem = item
        if (item != null) loadNext(item)
        settle()
    }

    private fun skipToNextNow(item: EngineItem, play: Boolean) {
        // The engine may have advanced into the Next item, or drained, without a poll seeing it.
        reconcile(api.position())
        if (currentItem?.token == item.token && session == Session.ACTIVE) return settle()
        val next = nextItem
        if (session != Session.ACTIVE || next?.token != item.token || !skipCanWork() ||
            api.skipToNext() != 0
        ) {
            return setCurrentNow(item, 0, play)
        }
        currentItem = next
        nextItem = null
        supersededNext.clear()
        // The published rate may still be the previous track's; a later load reads it again.
        knownRate = 0
        positionMs = 0
        endReached = false
        frameAnchor.set(0, isPlaying, clock())
        postToListener { listener.onAdvanced(next.token) }
        settle()
    }

    /**
     * Upstream ignores a skip once the worker has taken Next, which happens `DECODE_AHEAD_MS`
     * before the end of the current item. Without a known remaining time the skip is not
     * trusted either.
     */
    private fun skipCanWork(): Boolean {
        val current = currentItem ?: return false
        val duration = durationMs(current, api.position())
        return duration > 0 && duration - positionMs > DECODE_AHEAD_MS + SKIP_MARGIN_MS
    }

    private fun playNow() {
        reconcile(api.position())
        when (session) {
            Session.NONE -> {}
            Session.ACTIVE -> {
                scheduler.cancel(RELEASE_KEY)
                applyPlayIntent(true, currentItem?.token ?: 0)
            }
            // A play during a recovery's retry wait is the retry, with normal error reporting.
            Session.DRAINED, Session.RELEASED -> restartStored()
        }
        settle()
    }

    /**
     * This is also where a becoming-noisy pause plugs in: it reaches the engine as a
     * plain `pause()`, and a pause that arrives while a device-loss recovery waits for its
     * retry cancels the retry, so the recovery cannot resume what the user stopped.
     */
    private fun pauseNow() {
        scheduler.cancel(RECOVERY_KEY)
        // Upstream `pause()` overwrites Idle with Paused, which would hide a drain that no
        // poll has seen yet.
        reconcile(api.position())
        if (session == Session.ACTIVE) api.pause()
        isPlaying = false
        // A drained session keeps the shorter release its drain scheduled.
        if (session == Session.ACTIVE) scheduleIdleRelease()
        settle()
    }

    private fun seekNow(ms: Long) {
        // An unseen drain or advance must be handled before the target replaces the position.
        reconcile(api.position())
        positionMs = ms
        endReached = false
        if (session == Session.ACTIVE) {
            val rate = knownRate.takeIf { it > 0 } ?: api.position().sampleRate
            if (rate > 0) api.seek(ms * rate / 1000)
            frameAnchor.set(ms, isPlaying, clock())
        }
        settle()
    }

    private fun stopNow() {
        scheduler.cancel(RELEASE_KEY)
        scheduler.cancel(RECOVERY_KEY)
        api.stop()
        // An explicit stop cuts the tail, also after a drain.
        if (applied != null) closeDevice(playOutTail = false)
        session = Session.NONE
        currentItem = null
        nextItem = null
        supersededNext.clear()
        knownRate = 0
        positionMs = 0
        endReached = false
        isPlaying = false
        settle()
    }

    /**
     * The only place that calls `load(Current)`. Sets `ACTIVE` on success.
     *
     * The tail policy lives here: the device plays its tail out only when the session
     * drained on its own, and a skip or a user choice cuts it.
     */
    private fun loadCurrent(item: EngineItem, startMs: Long): Int {
        val rateKnown = item.token == currentItem?.token && knownRate > 0
        val startFrame = if (rateKnown) startMs * knownRate / 1000 else 0L
        val result = api.load(SLOT_CURRENT, item.path, startFrame, item.token, session == Session.DRAINED)
        if (result != 0) return result
        // The new load replaces any pending release or recovery retry.
        scheduler.cancel(RELEASE_KEY)
        scheduler.cancel(RECOVERY_KEY)
        if (!rateKnown) knownRate = 0
        currentItem = item
        supersededNext.clear()
        session = Session.ACTIVE
        positionMs = startMs
        endReached = false
        // Also covers a same-token re-load, which keeps the old frame published.
        frameAnchor.set(startMs, isPlaying, clock())
        // Upstream stores the source rate before `load` returns.
        val rate = api.position().sampleRate
        if (rate > 0) knownRate = rate
        // A new item's rate was unknown before the load, so seek instead of using start_frame.
        if (!rateKnown && startMs > 0 && knownRate > 0) api.seek(startMs * knownRate / 1000)
        // The stream opened inside the load, so this is the first moment its format is known.
        status = statusOf(api.outputInfo())
        applyStoredGain()
        return 0
    }

    /**
     * The status of the open stream for the current track. On a fixed-rate device the source
     * rate is part of it, because the path then differs per track. The engine scales samples
     * whenever its gain is not 1.0, which a bit-perfect path cannot allow: a bit-perfect result
     * at another gain (a duck on the previous, resampled track) is published as native rate, so
     * `setVolume` stays open to the gain that restores it.
     */
    private fun statusOf(
        info: OutputInfo?,
        sourceRate: Int = if (appliedRate > 0) knownRate else 0,
    ): OutputStatus {
        var path = classify(applied, info, sourceRate)
        if (path == OutputPath.BIT_PERFECT && engineGain != 1f) path = OutputPath.NATIVE_RATE
        return OutputStatus(path, applied, info, sourceRate)
    }

    /** The stored gain applies as soon as the path is not bit-perfect. */
    private fun applyStoredGain() {
        if (status.path != OutputPath.BIT_PERFECT && engineGain != gain) {
            api.setVolume(gain)
            engineGain = gain
        }
    }

    /** Records the Next item that is about to be replaced or cleared. */
    private fun supersede() {
        nextItem?.let { supersededNext += it }
    }

    private fun loadNext(item: EngineItem) {
        // A Next that needs another mixer plan cannot be played without a reopen, which only a
        // Current load may do; it is loaded as Current at its turn.
        val plan = applied
        if (plan?.mixer != null && !routing.fits(plan, item.path)) {
            nextItem = null
            postToListener { listener.onNextRejected(item.token) }
            return
        }
        // Next never drops a stream, so there is no tail to play out.
        val result = api.load(SLOT_NEXT, item.path, 0, item.token, false)
        if (result != 0) {
            nextItem = null
            postToListener { listener.onNextRejected(item.token) }
        }
    }

    /**
     * Keeps the open device when it already has the plan that [item] needs, otherwise reopens
     * it with that plan, then loads [item] as Current. The stream opens inside `load(Current)`,
     * and a refusal is reported there, so a failed load on a stream this call opened is retried
     * once, following the source: on a FLOAT stream when the plan had an integer format (a
     * passthrough or USB resample plan, which drops the entry and the fixed rate together), and
     * on the same plan without its fixed rate for a `DEFAULT` engine-resample plan. Returns 0 or
     * the failing result.
     */
    private fun openAndLoadCurrent(item: EngineItem, startMs: Long): Int {
        val plan = routing.planFor(item.path)
        val open = applied
        val keep = open != null && (
            plan == open ||
                (plan.deviceId == open.deviceId && open.mixer != null && routing.fits(open, item.path))
            )
        if (!keep) {
            val opened = reopenOutput(plan)
            if (opened != 0) return opened
        }
        val result = loadCurrent(item, startMs)
        val reopened = applied
        // A kept stream was not opened by this load, so its failure is not the format's.
        if (result == 0 || keep || reopened == null) return result
        val fallback = when {
            // Passthrough or USB resample plan: drop the entry and the fixed rate together.
            reopened.format != PcmFormat.FLOAT ->
                reopenOutput(OutputPlan(PcmFormat.FLOAT, reopened.deviceId, null))
            // A refused fixed rate: the plan stays, so later tracks keep this device.
            appliedRate > 0 -> reopenOutput(reopened, followSource = true)
            else -> return result
        }
        if (fallback != 0) return fallback
        return loadCurrent(item, startMs)
    }

    /**
     * Closes the device if it is open, applies [plan] (FLOAT without a mixer when the platform
     * refuses the mixer), sets the output format and rate and opens the device. Attributes must
     * not change while our stream is open, because that disconnects it. On failure [applied]
     * stays null and the device is closed. Returns 0 or the failing result.
     *
     * An engine-resample plan fixes the output rate, so the engine converts every track to it
     * and takes tracks at other rates as Next without a reopen: [OutputPlan.fixedRate], or the
     * route's probed rate when that is 0. Every other open requests 0 (follow the source) so a
     * fixed rate cannot leak into it, and so does [followSource], the fallback for a device that
     * refused the fixed rate.
     */
    private fun reopenOutput(plan: OutputPlan, followSource: Boolean = false): Int {
        if (applied != null) closeDevice(playOutTail = session == Session.DRAINED)
        var target = plan
        if (!routing.apply(target)) {
            target = OutputPlan(PcmFormat.FLOAT, target.deviceId, null)
            routing.apply(target)
        }
        val rate = when {
            !target.engineResample || followSource -> 0
            target.fixedRate > 0 -> target.fixedRate
            else -> rateFrom(api.probeOutput(target.deviceId))
        }
        val output = api.setOutput(target.format.aaudio, target.deviceId)
        if (output != 0) return output
        val rateResult = api.setOutputRate(rate)
        if (rateResult != 0) return rateResult
        val opened = api.openDevice()
        if (opened != 0) return opened
        // The render callback is built when the stream opens inside `load(Current)`, so the gain
        // is exact from the first sample and no ramp from the old gain touches the samples.
        if (target.mixer?.bitPerfect == true && engineGain != 1f) {
            api.setVolume(1f)
            engineGain = 1f
        }
        applied = target
        appliedRate = rate
        return 0
    }

    /**
     * The hardware rate of the route a probe reached, as the rate to open at: the stream rate
     * when the hardware rate is unusable, 0 (follow the source) when the probe failed or both
     * are out of the range `setOutputRate` accepts.
     */
    private fun rateFrom(probed: ProbedOutput?): Int = when {
        probed == null -> 0
        probed.hwSampleRate in OUTPUT_RATE_RANGE -> probed.hwSampleRate
        probed.sampleRate in OUTPUT_RATE_RANGE -> probed.sampleRate
        else -> 0
    }

    /**
     * Every close goes through here so that [applied] cannot go stale.
     *
     * The native event ring outlives the stream, so a loss that the closed stream queued would
     * make the next poll recover the stream opened after it. Once `api.closeDevice` returns no
     * more events of the closed stream can arrive, so the queue is drained here: errors are
     * still reported (except a plugin failure, see [reportError]), everything else belongs to
     * the stream that is gone.
     */
    private fun closeDevice(playOutTail: Boolean) {
        api.closeDevice(playOutTail)
        applied = null
        appliedRate = 0
        status = OutputStatus.NONE
        for (event in api.pollEvents().sortedBy { it.timeNs }) reportError(event)
    }

    /**
     * Closes the device and keeps the item, its rate and the position for a later `play`.
     * The tail plays out only when the session drained on its own.
     */
    private fun releaseNow() {
        scheduler.cancel(RELEASE_KEY)
        closeDevice(playOutTail = session == Session.DRAINED)
        // Nothing to resume without an item (a failed load clears it).
        session = if (currentItem == null) Session.NONE else Session.RELEASED
        isPlaying = false
        settle()
    }

    /**
     * Upstream trap: `play()` on a drained session reports Playing in silence, and Next
     * loaded there sticks at the end. So the current item is loaded again first. A released
     * session needs the same re-load, after its device is opened again.
     */
    private fun restartStored() {
        val item = currentItem ?: return
        scheduler.cancel(RECOVERY_KEY)
        val result = reopenCurrent(item)
        if (result != 0) return notifyError(item.token, result)
        applyPlayIntent(true, item.token)
    }

    /**
     * Plans and opens the device (see [openAndLoadCurrent]), loads [item] at the stored
     * position (`start_frame` when the rate is known) and then the stored Next. Returns the
     * first failing result, or 0. Shared by a resume and by device-loss recovery, so both
     * plan the output on the route of that moment.
     */
    private fun reopenCurrent(item: EngineItem): Int {
        val duration = item.durationMs
        val startMs = if (endReached || (duration > 0 && positionMs >= duration)) 0 else positionMs
        val result = openAndLoadCurrent(item, startMs)
        if (result != 0) {
            // Do not leave a device open that this call opened.
            if (applied != null && session == Session.RELEASED) closeDevice(playOutTail = false)
            return result
        }
        nextItem?.let(::loadNext)
        return 0
    }

    /**
     * The open stream of an `ACTIVE` session is dead or on the wrong route. Pauses so that the
     * pump stops consuming audio, closes the stream, and reopens on the planned route at the
     * stored position. The
     * session is `RELEASED` meanwhile, so seeks and Next edits only update stored state.
     * One retry follows after [RECOVERY_RETRY_MS]; if that fails too the session stays
     * paused and [ERR_DEVICE_LOST] is reported.
     */
    private fun recoverDevice(item: EngineItem) {
        val resume = isPlaying
        api.pause()
        isPlaying = false
        scheduler.cancel(RELEASE_KEY)
        // `positionMs` was reconciled by the caller (the poll or the route change). The session
        // is still ACTIVE here, so the tail policy cuts.
        closeDevice(playOutTail = session == Session.DRAINED)
        session = Session.RELEASED
        recoveryResume = resume
        reopenAfterLoss(item, retry = false)
    }

    private fun reopenAfterLoss(item: EngineItem, retry: Boolean) {
        val result = reopenCurrent(item)
        when {
            result == 0 -> applyPlayIntent(recoveryResume, item.token)
            !retry -> postRecoveryRetry()
            else -> notifyError(item.token, ERR_DEVICE_LOST)
        }
        settle()
    }

    private fun postRecoveryRetry() = scheduler.postDelayed(RECOVERY_KEY, RECOVERY_RETRY_MS) {
        currentItem?.let { reopenAfterLoss(it, retry = true) }
    }

    /**
     * Reopens the stream when the route now plans another device than the open one, or, on a
     * `DEFAULT` engine-resample device with Auto rate, when the route's probed rate changed
     * (Bluetooth connecting keeps device id 0 on both sides). Only an `ACTIVE` session has a
     * stream to move; the other sessions open on the route of their next open. A fixed rate
     * (a USB entry or an explicit setting) is never probed: it differs from the route's rate by
     * design and would reopen on every callback.
     */
    private fun routeChangedNow() {
        reconcile(api.position())
        val item = currentItem
        val open = applied
        if (session == Session.ACTIVE && item != null && open != null) {
            if (routing.planFor(item.path).deviceId != open.deviceId) return recoverDevice(item)
            if (open.engineResample && open.fixedRate == 0 && appliedRate > 0) {
                val rate = rateFrom(api.probeOutput(open.deviceId))
                if (rate > 0 && rate != appliedRate) return recoverDevice(item)
            }
        }
        settle()
    }

    /** After a load: Current keeps the engine's play state, so the intent is set explicitly. */
    private fun applyPlayIntent(play: Boolean, token: Long) {
        val result = if (play) api.play() else api.pause()
        isPlaying = play && result == 0
        if (result != 0) notifyError(token, result)
        if (!isPlaying) scheduleIdleRelease()
    }

    /** An open device that is not playing is released after [IDLE_RELEASE_MS]. */
    private fun scheduleIdleRelease() = scheduler.postDelayed(RELEASE_KEY, IDLE_RELEASE_MS) { releaseNow() }

    /**
     * A failed load leaves the engine as it was (upstream opens the decoder first); stop it.
     * Upstream `stop()` leaves the stream running, so the device is closed as well. The caller
     * has already tried the fallback reopen of [openAndLoadCurrent], where one applies.
     */
    private fun failCurrent(token: Long, code: Int) {
        scheduler.cancel(RELEASE_KEY)
        scheduler.cancel(RECOVERY_KEY)
        api.stop()
        if (applied != null) closeDevice(playOutTail = session == Session.DRAINED)
        session = Session.NONE
        currentItem = null
        nextItem = null
        supersededNext.clear()
        knownRate = 0
        positionMs = 0
        endReached = false
        isPlaying = false
        notifyError(token, code)
        settle()
    }

    private fun poll() {
        // The rings drop silently and a batch is not time-ordered.
        val events = api.pollEvents().sortedBy { it.timeNs }
        reconcile(api.position())
        for (event in events) reportError(event)
        val deviceEvent = events.firstOrNull {
            it.kind == EventKind.DEVICE_LOST || it.kind == EventKind.DEVICE_CHANGED
        }
        if (deviceEvent != null && session == Session.ACTIVE) {
            return recoverDevice(currentItem ?: return settle())
        } else if (deviceEvent != null && session == Session.DRAINED) {
            // A drained session has nothing to lose; its stream is dead, so this close is immediate.
            return releaseNow()
        }
        settle()
    }

    /**
     * Brings the wrapper in line with the engine's position. Events are hints, so this runs
     * on every reading, in this order.
     */
    private fun reconcile(pos: EnginePosition) {
        val next = nextItem
        // Any state: a short Next can drain completely between two polls.
        val advancedInto = when {
            next != null && pos.token == next.token -> next.also { nextItem = null }
            pos.token != 0L && pos.token != currentItem?.token ->
                supersededNext.firstOrNull { it.token == pos.token }
            else -> null
        }
        if (advancedInto != null) {
            currentItem = advancedInto
            supersededNext.clear()
            positionMs = 0
            if (pos.sampleRate > 0) knownRate = pos.sampleRate
            // The advance happened somewhere since the last reading.
            frameAnchor.set(0, isPlaying, clock(), playedMs = clock() - lastReadMs)
            postToListener { listener.onAdvanced(advancedInto.token) }
        }
        lastReadMs = clock()
        val current = currentItem ?: return
        // The tag updates the token and the rate together, so this is the current item's rate
        // (a skip leaves it unknown until the engine publishes it).
        if (pos.token == current.token && pos.sampleRate > 0) knownRate = pos.sampleRate
        if (pos.state == EngineState.IDLE && session == Session.ACTIVE && isPlaying) {
            session = Session.DRAINED
            endReached = true
            isPlaying = false
            positionMs = durationMs(current, pos).takeIf { it > 0 } ?: positionMs
            postToListener { listener.onCurrentEnded(current.token) }
            // Not at once: the device buffer still plays out, and replaying needs no reopen.
            scheduler.postDelayed(RELEASE_KEY, END_RELEASE_MS) { releaseNow() }
        }
        trustedPositionMs(pos)?.let { positionMs = it }
    }

    /**
     * The engine's frame is used only while it is Playing or Stalled and belongs to the
     * current item: `load(Current)` leaves the published token and frame of the previous
     * track, a paused engine keeps a stale frame, and a seek's rebase lands only once audio
     * flows ([FrameAnchor] covers that last case). Token 0 means nothing was published yet.
     */
    private fun trustedPositionMs(pos: EnginePosition): Long? {
        val current = currentItem ?: return null
        if (pos.state != EngineState.PLAYING && pos.state != EngineState.STALLED) return null
        if (pos.token == 0L || pos.token != current.token || pos.sampleRate <= 0) return null
        val frameMs = pos.frame * 1000 / pos.sampleRate
        return frameMs.takeIf { frameAnchor.accepts(it, clock()) }
    }

    private fun durationMs(item: EngineItem, pos: EnginePosition): Long = when {
        item.durationMs > 0 -> item.durationMs
        pos.token == item.token && pos.sampleRate > 0 && pos.totalFrames > 0 ->
            pos.totalFrames * 1000 / pos.sampleRate
        else -> -1
    }

    /**
     * Reconciles, publishes a snapshot and plans the next wake. Ends every state change.
     */
    private fun settle() {
        // Whatever closed the device left the mixer attributes this routing set; the next open
        // applies its plan again.
        if (applied == null) routing.clear()
        val pos = api.position()
        reconcile(pos)
        // An advance into a Next at another rate changes the path on a fixed-rate stream, which
        // itself did not change, so the kept read-back is reused.
        val info = status.info
        if (appliedRate > 0 && knownRate > 0 && knownRate != status.sourceRate && info != null) {
            status = statusOf(info)
            applyStoredGain()
        }
        val current = currentItem
        val snapshot = PlaybackSnapshot(
            token = current?.token ?: 0,
            isPlaying = isPlaying,
            isBuffering = pos.state == EngineState.STALLED,
            positionMs = positionMs,
            atElapsedRealtimeMs = clock(),
        )
        postToListener { listener.onSnapshot(snapshot) }
        // A close and reopen inside one command ends here with only the new status.
        if (status != postedStatus) {
            val changed = status
            postedStatus = changed
            postToListener { listener.onOutput(changed) }
        }
        val delay = nextWakeDelayMs(pos.state, positionMs, current?.let { durationMs(it, pos) } ?: -1)
        if (delay == null) scheduler.cancel(WAKE_KEY) else scheduler.postDelayed(WAKE_KEY, delay) { poll() }
    }

    /**
     * Passes on an `ERROR` event. A resampler plugin failure (`-11`) is dropped: the engine
     * continues the track on its built-in converter, but `EnginePlayer.onError` would count the
     * track as failed and skip it.
     */
    private fun reportError(event: EngineEvent) {
        if (event.kind == EventKind.ERROR && event.code != ERR_PLUGIN) notifyError(event.token, event.code)
    }

    private fun notifyError(token: Long, code: Int) = postToListener { listener.onError(token, code) }

    private fun postToListener(block: () -> Unit) = callbackExecutor.execute(block)

    private companion object {
        const val SLOT_CURRENT = 0
        const val SLOT_NEXT = 1
        const val WAKE_KEY = "wake"
        const val RELEASE_KEY = "release"
        const val IDLE_RELEASE_MS = 15_000L
        const val END_RELEASE_MS = 2_000L
        const val ERR_DEVICE_LOST = -3
        const val RECOVERY_KEY = "recovery"
        const val RECOVERY_RETRY_MS = 500L

        /** `MIRELIA_ERR_PLUGIN`: the resampler plugin failed and the engine switched converter. */
        const val ERR_PLUGIN = -11

        /** The rates `EngineApi.setOutputRate` accepts. */
        val OUTPUT_RATE_RANGE = 8_000..768_000

        /** Mirrors `EngineConfig.decode_ahead_ms` of the native crate. */
        const val DECODE_AHEAD_MS = 2_000L

        /** Slack for a position that is up to one poll old. */
        const val SKIP_MARGIN_MS = 500L
    }
}

/**
 * Upstream publishes no event when a seek's rebase tag or a track-start tag lands. Both apply
 * in the first render callback after `play()`, and `pub_frame` is not written while paused, so
 * until then `position()` still carries the frame from before the seek, load or advance.
 *
 * After such a change the wrapper therefore believes an engine frame only when it lies in the
 * range the position can have reached: from the target up to the target plus the time spent
 * playing since, each side widened by [TOLERANCE_MS]. After [MAX_RUN_MS] of playing the frame
 * is believed whatever it says, so a seek that landed far from its target cannot freeze the
 * position for good.
 */
private class FrameAnchor {
    private var active = false
    private var targetMs = 0L
    private var playedMs = 0L

    /** Clock reading when playing resumed, or -1 while not playing. */
    private var runningSince = -1L

    fun set(targetMs: Long, playing: Boolean, now: Long, playedMs: Long = 0) {
        active = true
        this.targetMs = targetMs
        this.playedMs = playedMs
        runningSince = if (playing) now else -1
    }

    fun onPlayingChanged(playing: Boolean, now: Long) {
        if (!active) return
        if (playing && runningSince < 0) {
            runningSince = now
        } else if (!playing && runningSince >= 0) {
            playedMs += now - runningSince
            runningSince = -1
        }
    }

    /** True when [frameMs] can be believed. Clears the anchor on acceptance. */
    fun accepts(frameMs: Long, now: Long): Boolean {
        if (!active) return true
        val played = playedMs + if (runningSince >= 0) now - runningSince else 0
        if (played >= MAX_RUN_MS || frameMs in (targetMs - TOLERANCE_MS)..(targetMs + played + TOLERANCE_MS)) {
            active = false
            return true
        }
        return false
    }

    private companion object {
        const val TOLERANCE_MS = 1_000L
        const val MAX_RUN_MS = 10_000L
    }
}
