package app.rly3h.mirelia.ui.nav

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import app.rly3h.mirelia.R
import kotlinx.serialization.Serializable

@Serializable data object Songs : NavKey

@Serializable data object Albums : NavKey

@Serializable data object Artists : NavKey

@Serializable data object Playlists : NavKey

@Serializable data object Settings : NavKey

@Serializable data class AlbumDetail(val albumKey: String) : NavKey

@Serializable data class ArtistDetail(val artistKey: String) : NavKey

@Serializable data class PlaylistDetail(val id: Long) : NavKey

/** [childUri] is null for the linked playlist's own list; otherwise the child list it opens. */
@Serializable data class LinkedPlaylist(val sourceId: Long, val childUri: String? = null) : NavKey

/** The root destinations the tab bar switches between. */
enum class Tab(val key: NavKey, @StringRes val label: Int, @DrawableRes val icon: Int) {
    SONGS(Songs, R.string.tab_songs, R.drawable.ic_music_note),
    ALBUMS(Albums, R.string.tab_albums, R.drawable.ic_album),
    ARTISTS(Artists, R.string.tab_artists, R.drawable.ic_person),
    PLAYLISTS(Playlists, R.string.tab_playlists, R.drawable.ic_queue_music),
}

/** Test tags of the shell's tab-bar items and of each destination's screen. */
fun tabTag(tab: Tab) = "tab:${tab.name}"

fun screenTag(key: NavKey): String = "screen:${key::class.simpleName}"

/**
 * The content of every destination. The tab and detail screens are empty placeholders until
 * their own screens replace them. The three tabs that list MediaStore audio show the access
 * prompt instead of their content while [audioGranted] is false. The entry content outlives
 * a single call of this function, so changing inputs are read through lambdas.
 */
fun mireliaEntries(
    audioGranted: () -> Boolean,
    onRequestAudio: () -> Unit,
    onOpenSettings: () -> Unit,
) = entryProvider<NavKey> {
    entry<Songs> {
        LibraryGate(audioGranted, onRequestAudio) { TabPlaceholder(R.string.tab_songs, it, onOpenSettings) }
    }
    entry<Albums> {
        LibraryGate(audioGranted, onRequestAudio) { TabPlaceholder(R.string.tab_albums, it, onOpenSettings) }
    }
    entry<Artists> {
        LibraryGate(audioGranted, onRequestAudio) { TabPlaceholder(R.string.tab_artists, it, onOpenSettings) }
    }
    entry<Playlists> { TabPlaceholder(R.string.tab_playlists, it, onOpenSettings) }
    entry<Settings> { Placeholder(it) }
    entry<AlbumDetail> { Placeholder(it) }
    entry<ArtistDetail> { Placeholder(it) }
    entry<PlaylistDetail> { Placeholder(it) }
    entry<LinkedPlaylist> { Placeholder(it) }
}

@Composable
private fun LibraryGate(audioGranted: () -> Boolean, onRequestAudio: () -> Unit, content: @Composable () -> Unit) {
    if (audioGranted()) {
        content()
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Button(onClick = onRequestAudio) { Text(stringResource(R.string.allow_music_access)) }
        }
    }
}

@Composable
private fun Placeholder(key: NavKey) {
    Box(Modifier.fillMaxSize().testTag(screenTag(key)))
}

/** A tab screen: a large title that collapses on scroll, and the Settings action. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TabPlaceholder(@StringRes title: Int, key: NavKey, onOpenSettings: () -> Unit) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection).testTag(screenTag(key)),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(title)) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        // The shell's bottom bar already consumes the navigation-bar inset.
        contentWindowInsets = WindowInsets(0),
    ) { padding -> Box(Modifier.padding(padding).fillMaxSize()) }
}
