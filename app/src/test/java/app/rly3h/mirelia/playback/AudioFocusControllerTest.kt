package app.rly3h.mirelia.playback

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AudioFocusControllerTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private val controller = AudioFocusController(app, Looper.getMainLooper())

    @Test
    fun requestsMusicGainAndPausesWhenDucked() {
        assertTrue(controller.request())
        val request = shadowOf(audioManager).lastAudioFocusRequest?.audioFocusRequest
        assertNotNull(request!!)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, request.focusGain)
        assertTrue(request.willPauseWhenDucked())
        assertEquals(AudioAttributes.USAGE_MEDIA, request.audioAttributes.usage)
        assertEquals(AudioAttributes.CONTENT_TYPE_MUSIC, request.audioAttributes.contentType)
    }

    @Test
    fun failedAndDelayedResultsAreNotGranted() {
        for (result in listOf(AudioManager.AUDIOFOCUS_REQUEST_FAILED, AudioManager.AUDIOFOCUS_REQUEST_DELAYED)) {
            shadowOf(audioManager).setNextFocusRequestResponse(result)
            assertFalse(controller.request())
        }
    }

    @Test
    fun abandonReleasesTheSameRequest() {
        controller.request()
        val request = shadowOf(audioManager).lastAudioFocusRequest!!.audioFocusRequest
        controller.abandon()
        assertEquals(request, shadowOf(audioManager).lastAbandonedAudioFocusRequest)
    }

    @Test
    fun forwardsFocusChangesUntilTheListenerIsRemoved() {
        val changes = mutableListOf<Int>()
        controller.setListener { changes += it }
        controller.request()
        val listener = shadowOf(audioManager).lastAudioFocusRequest!!.listener
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT), changes)
        controller.setListener(null)
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1, changes.size)
    }
}
