package app.rly3h.mirelia

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class SmokeTest {
    // Robolectric cannot host the real service, and its default bind hands the session
    // controller a null component name. Refusing the bind exercises the connection-failure path.
    @get:Rule(order = 0)
    val refuseServiceBind = object : ExternalResource() {
        override fun before() {
            shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
                .declareActionUnbindable(MediaSessionService.SERVICE_INTERFACE)
        }
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    // Robolectric denies READ_MEDIA_AUDIO by default.
    @Test
    fun launchWithoutPermissionShowsPermissionPrompt() {
        compose.onNodeWithText(compose.activity.getString(R.string.allow_music_access)).assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.app_name)).assertDoesNotExist()
    }
}
