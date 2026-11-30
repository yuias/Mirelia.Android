package app.rly3h.mirelia.playback

import android.media.AudioManager
import app.rly3h.mirelia.engine.OutputPath

/**
 * What the player does after a focus event.
 *
 * [allowPlay] false: pause, or stay paused. [shouldResume]: play now (focus or a bit-perfect duck
 * caused the pause and the focus came back). [volume]: the engine gain to set, 1f or
 * [AudioFocusPolicy.DUCK_VOLUME] while ducked on a mixed path. [abandon]: call
 * [AudioFocus.abandon].
 */
data class FocusDecision(
    val allowPlay: Boolean,
    val volume: Float,
    val shouldResume: Boolean,
    val abandon: Boolean,
)

/**
 * Audio focus rules as a state machine with no platform dependency; the main thread calls it.
 *
 * A pause that focus caused (transient loss, or a duck on a bit-perfect path) is resumed when
 * the focus comes back. Every other pause goes through [pause], which clears the pending resume:
 * the user's, the becoming-noisy pause and the device-loss pause. A permanent loss pauses
 * without resuming and abandons the focus.
 */
class AudioFocusPolicy {
    private var playing = false
    private var resumeOnGain = false
    private var allowPlay = false
    private var volume = 1f

    /** A focus gain would resume playback: focus or a bit-perfect duck caused the pause. */
    val resumePending: Boolean get() = resumeOnGain

    /** The player is about to play; [granted] is [AudioFocus.request]'s result. */
    fun requestPlay(granted: Boolean): FocusDecision {
        resumeOnGain = false
        playing = granted
        allowPlay = granted
        // A granted request makes us the focus owner again, so any earlier duck is over.
        if (granted) volume = 1f
        return decision()
    }

    /** A pause that focus did not cause. Clears any pending resume. */
    fun pause(): FocusDecision {
        playing = false
        resumeOnGain = false
        allowPlay = false
        return decision()
    }

    /** An `AudioManager.AUDIOFOCUS_*` change; [path] is from the last output status. */
    fun focusChange(change: Int, path: OutputPath): FocusDecision {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                val resume = resumeOnGain
                resumeOnGain = false
                playing = playing || resume
                allowPlay = true
                volume = 1f
                return decision(shouldResume = resume)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeOnGain = resumeOnGain || playing
                playing = false
                allowPlay = false
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (path == OutputPath.BIT_PERFECT) {
                    // A track volume on this path would go to the HAL, so pause instead of ducking.
                    resumeOnGain = resumeOnGain || playing
                    playing = false
                    allowPlay = false
                    volume = 1f
                } else {
                    volume = DUCK_VOLUME
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnGain = false
                playing = false
                allowPlay = false
                return decision(abandon = true)
            }
        }
        return decision()
    }

    private fun decision(shouldResume: Boolean = false, abandon: Boolean = false) =
        FocusDecision(allowPlay, volume, shouldResume, abandon)

    companion object {
        const val DUCK_VOLUME = 0.2f
    }
}
