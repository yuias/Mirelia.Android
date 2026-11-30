package app.rly3h.mirelia

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.ui.nav.Tab
import app.rly3h.mirelia.ui.nav.tabTag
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

    // Robolectric denies READ_MEDIA_AUDIO by default, so the Songs tab shows the access prompt.
    @Test
    fun launchShowsTabBarWithSongsTab() {
        compose.onNodeWithTag(tabTag(Tab.SONGS)).assertIsSelected()
        compose.onNodeWithText(compose.activity.getString(R.string.allow_music_access)).assertExists()
    }
}
