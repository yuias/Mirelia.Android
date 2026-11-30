package app.rly3h.mirelia.playback

import android.media.AudioManager
import app.rly3h.mirelia.engine.OutputPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFocusPolicyTest {
    private val policy = AudioFocusPolicy()
    private val mixed = OutputPath.NATIVE_RATE
    private val bitPerfect = OutputPath.BIT_PERFECT

    private fun playing() = policy.requestPlay(true)

    @Test
    fun transientLossPausesAndGainResumes() {
        playing()
        val loss = policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, mixed)
        assertFalse(loss.allowPlay)
        assertFalse(loss.abandon)
        val gain = policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, mixed)
        assertTrue(gain.allowPlay)
        assertTrue(gain.shouldResume)
        assertEquals(1f, gain.volume)
    }

    @Test
    fun userPauseDuringTransientLossDoesNotResume() {
        playing()
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, mixed)
        assertFalse(policy.pause().shouldResume)
        assertFalse(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, mixed).shouldResume)
    }

    @Test
    fun duckLowersVolumeAndRestoresOnMixedPath() {
        for (path in listOf(OutputPath.NATIVE_RATE, OutputPath.RESAMPLED, OutputPath.NONE)) {
            val policy = AudioFocusPolicy()
            policy.requestPlay(true)
            val duck = policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, path)
            assertTrue(duck.allowPlay)
            assertEquals(0.2f, duck.volume)
            assertFalse(duck.shouldResume)
            val gain = policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, path)
            assertTrue(gain.allowPlay)
            assertEquals(1f, gain.volume)
            assertFalse(gain.shouldResume)
        }
    }

    @Test
    fun duckPausesOnBitPerfectPath() {
        playing()
        val duck = policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, bitPerfect)
        assertFalse(duck.allowPlay)
        assertEquals(1f, duck.volume)
        assertFalse(duck.abandon)
    }

    @Test
    fun duckPauseResumesOnGain() {
        playing()
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, bitPerfect)
        val gain = policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, bitPerfect)
        assertTrue(gain.allowPlay)
        assertTrue(gain.shouldResume)
        assertEquals(1f, gain.volume)
    }

    @Test
    fun userPauseDuringDuckPauseDoesNotResume() {
        playing()
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, bitPerfect)
        policy.pause()
        assertFalse(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, bitPerfect).shouldResume)
    }

    @Test
    fun permanentLossPausesWithoutResume() {
        playing()
        val loss = policy.focusChange(AudioManager.AUDIOFOCUS_LOSS, mixed)
        assertFalse(loss.allowPlay)
        assertTrue(loss.abandon)
        assertFalse(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, mixed).shouldResume)
    }

    @Test
    fun deniedRequestBlocksPlay() {
        val denied = policy.requestPlay(false)
        assertFalse(denied.allowPlay)
        assertFalse(denied.shouldResume)
        assertFalse(denied.abandon)
        assertFalse(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, mixed).shouldResume)
    }

    @Test
    fun grantedRequestAllowsPlayAtUnityVolume() {
        val granted = policy.requestPlay(true)
        assertTrue(granted.allowPlay)
        assertEquals(1f, granted.volume)
        assertFalse(granted.shouldResume)
        assertFalse(granted.abandon)
    }

    @Test
    fun lossWhilePausedByUserDoesNotArmResume() {
        playing()
        policy.pause()
        assertFalse(policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, mixed).allowPlay)
        assertFalse(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, mixed).shouldResume)
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, bitPerfect)
        assertFalse(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, bitPerfect).shouldResume)
    }

    @Test
    fun transientLossAfterDuckPauseStillResumes() {
        playing()
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, bitPerfect)
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, bitPerfect)
        assertTrue(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, bitPerfect).shouldResume)
    }

    @Test
    fun permanentLossClearsPendingResume() {
        playing()
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, mixed)
        assertTrue(policy.focusChange(AudioManager.AUDIOFOCUS_LOSS, mixed).abandon)
        assertFalse(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, mixed).shouldResume)
    }

    @Test
    fun userPauseDuringMixedDuckKeepsDuckUntilGain() {
        playing()
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, mixed)
        val pause = policy.pause()
        assertFalse(pause.allowPlay)
        assertEquals(0.2f, pause.volume)
        val gain = policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, mixed)
        assertEquals(1f, gain.volume)
        assertFalse(gain.shouldResume)
    }

    @Test
    fun grantedPlayEndsEarlierDuck() {
        playing()
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, mixed)
        policy.pause()
        assertEquals(1f, policy.requestPlay(true).volume)
    }

    @Test
    fun duckOnBitPerfectAfterMixedDuckReturnsToUnity() {
        playing()
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, mixed)
        val duck = policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, bitPerfect)
        assertFalse(duck.allowPlay)
        assertEquals(1f, duck.volume)
        assertTrue(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, bitPerfect).shouldResume)
    }

    @Test
    fun repeatedFocusLossKeepsOneResume() {
        playing()
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, mixed)
        policy.focusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, mixed)
        assertTrue(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, mixed).shouldResume)
        assertFalse(policy.focusChange(AudioManager.AUDIOFOCUS_GAIN, mixed).shouldResume)
    }
}
