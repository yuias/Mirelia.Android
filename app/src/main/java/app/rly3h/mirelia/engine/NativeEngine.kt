package app.rly3h.mirelia.engine

/** JNI entry points of `libmirelia_android.so`. */
internal object NativeEngine {
    init {
        System.loadLibrary("mirelia_android")
    }

    /**
     * Does nothing itself: calling it initializes this object, which loads the library. Other
     * native objects in the same library call it first, because the library's `JNI_OnLoad`
     * initializes `NativeEngine` and a load started from elsewhere would nest.
     */
    @JvmStatic
    fun ensureLoaded() {}

    @Volatile
    @JvmStatic
    var wakeListener: (() -> Unit)? = null

    /** Called by native code from an AAudio error thread. Must only post work. */
    @JvmStatic
    fun onNativeWake() {
        wakeListener?.invoke()
    }

    @JvmStatic external fun create(): Long
    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic external fun openDevice(handle: Long): Int

    /** playOutTail: true plays the dropped stream's buffered tail out; false cuts it.
     *  Applies to this call only. */
    @JvmStatic external fun closeDevice(handle: Long, playOutTail: Boolean)

    /** slot: 0 = Current, 1 = Next. startFrame: source-rate frame to start at (0 = start).
     *  token must be non-zero: upstream publishes 0 when nothing has been published since
     *  open/stop/clear/close. 0 does not mean Idle; a drained engine is Idle with its last token.
     *  playOutTail: as for closeDevice, for a stream this load drops on a format change.
     *  Ignored for Next, which never drops a stream. */
    @JvmStatic external fun load(
        handle: Long, slot: Int, path: String, startFrame: Long, token: Long,
        playOutTail: Boolean,
    ): Int

    @JvmStatic external fun clear(handle: Long, slot: Int): Int
    @JvmStatic external fun play(handle: Long): Int
    @JvmStatic external fun pause(handle: Long): Int
    @JvmStatic external fun stop(handle: Long): Int
    @JvmStatic external fun seek(handle: Long, frame: Long): Int
    @JvmStatic external fun skipToNext(handle: Long): Int
    @JvmStatic external fun setVolume(handle: Long, gain: Float): Int

    /** out[0..5] = state (upstream as_u8), token, frame, totalFrames, sampleRate. */
    @JvmStatic external fun position(handle: Long, out: LongArray)

    /** Writes quadruples [kind, token, code, timeNs]; returns the event count (<= out.size / 4). */
    @JvmStatic external fun pollEvents(handle: Long, out: LongArray): Int

    /** Output request for the next stream open. format: AAUDIO_FORMAT_PCM_* (1 I16, 2 FLOAT,
     *  3 I24_PACKED, 4 I32); deviceId: AAudio device id, 0 = OS routing. Returns -1 for any
     *  other format code or a negative deviceId. Only call with the device closed; it takes
     *  effect at the stream open inside the next load(Current). */
    @JvmStatic external fun setOutput(handle: Long, format: Int, deviceId: Int): Int

    /** out[0..8] = rate, channels, format, hwRate, hwChannels, hwFormat, deviceId, open (0/1)
     *  of the open stream; all 0 when none is open. */
    @JvmStatic external fun outputInfo(handle: Long, out: IntArray)

    /** Fixed output rate for the next openDevice; the engine resamples every track at another
     *  rate to it. 0 follows each source's rate (no engine resampling; the value after create).
     *  Returns -1 for a negative rate or one above 768000. Only call with the device closed. */
    @JvmStatic external fun setOutputRate(handle: Long, rate: Int): Int

    /** Opens and closes an unstarted shared, power-saving media stream on [deviceId] (0 = OS
     *  routing) with no rate set. out[0..2] = the stream rate AAudio picked and its hardware
     *  rate. Returns 0, -1 for a negative deviceId, or a negative engine code. */
    @JvmStatic external fun probeOutput(deviceId: Int, out: IntArray): Int
}
