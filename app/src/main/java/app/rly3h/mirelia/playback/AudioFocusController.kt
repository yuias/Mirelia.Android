package app.rly3h.mirelia.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/** The audio focus calls [EnginePlayer] uses, so its tests can run with a fake. */
interface AudioFocus {
    /** Requests `AUDIOFOCUS_GAIN`; true when granted. */
    fun request(): Boolean

    fun abandon()

    /** [onChange] gets `onAudioFocusChange` on the player's application looper. Null removes it. */
    fun setListener(onChange: ((change: Int) -> Unit)?)
}

/**
 * [AudioFocus] over [AudioManager.requestAudioFocus] with one [AudioFocusRequest], used for both
 * the request and the abandon. Focus changes are delivered on [looper], the player's application
 * looper.
 *
 * The request sets `willPauseWhenDucked`, so the system does not duck for us and we get
 * `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK` instead; [AudioFocusPolicy] decides between duck and pause.
 * Delayed focus gain is off, so a delayed result counts as not granted.
 */
class AudioFocusController(context: Context, looper: Looper) : AudioFocus {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var onChange: ((Int) -> Unit)? = null
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        .setWillPauseWhenDucked(true)
        // The listener is required with willPauseWhenDucked; it forwards to whatever is set later.
        .setOnAudioFocusChangeListener({ change -> onChange?.invoke(change) }, Handler(looper))
        .build()

    override fun request(): Boolean =
        audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    override fun abandon() {
        audioManager.abandonAudioFocusRequest(request)
    }

    override fun setListener(onChange: ((change: Int) -> Unit)?) {
        this.onChange = onChange
    }
}
