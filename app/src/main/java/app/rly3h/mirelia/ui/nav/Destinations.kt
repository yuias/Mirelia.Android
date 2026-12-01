package app.rly3h.mirelia.ui.nav

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import app.rly3h.mirelia.R
import app.rly3h.mirelia.ui.albums.AlbumDetailRoute
import app.rly3h.mirelia.ui.albums.AlbumsRoute
import app.rly3h.mirelia.ui.artists.ArtistDetailRoute
import app.rly3h.mirelia.ui.artists.ArtistsRoute
import app.rly3h.mirelia.ui.components.PlayPaths
import app.rly3h.mirelia.ui.playlists.LinkedPlaylistRoute
import app.rly3h.mirelia.ui.playlists.PlaylistDetailRoute
import app.rly3h.mirelia.ui.playlists.PlaylistsRoute
import app.rly3h.mirelia.ui.settings.LicensesRoute
import app.rly3h.mirelia.ui.settings.OtherOutputSettingsRoute
import app.rly3h.mirelia.ui.settings.SettingsRoute
import app.rly3h.mirelia.ui.settings.UsbDacSettingsRoute
import app.rly3h.mirelia.ui.songs.SongsRoute
import kotlinx.serialization.Serializable

@Serializable data object Songs : NavKey

@Serializable data object Albums : NavKey

@Serializable data object Artists : NavKey

@Serializable data object Playlists : NavKey

@Serializable data object Settings : NavKey

@Serializable data object UsbDacSettings : NavKey

@Serializable data object OtherOutputSettings : NavKey

@Serializable data object Licenses : NavKey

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
 * The content of every destination. The three tabs that list MediaStore audio show the access prompt instead of
 * their content while [audioGranted] is false. [onPlay] starts playback, [onOpen] pushes a
 * destination and [onBack] pops one. The entry content outlives a single call of this function,
 * so changing inputs are read through lambdas.
 */
fun mireliaEntries(
    audioGranted: () -> Boolean,
    onRequestAudio: () -> Unit,
    onOpenSettings: () -> Unit,
    onPlay: PlayPaths,
    onOpen: (NavKey) -> Unit,
    onBack: () -> Unit,
) = entryProvider<NavKey> {
    entry<Songs> {
        LibraryGate(audioGranted, onRequestAudio) { SongsRoute(onPlay, onOpenSettings) }
    }
    entry<Albums> {
        LibraryGate(audioGranted, onRequestAudio) {
            AlbumsRoute(onOpenAlbum = { onOpen(AlbumDetail(it)) }, onPlay = onPlay, onOpenSettings = onOpenSettings)
        }
    }
    entry<Artists> {
        LibraryGate(audioGranted, onRequestAudio) {
            ArtistsRoute(onOpenArtist = { onOpen(ArtistDetail(it)) }, onPlay = onPlay, onOpenSettings = onOpenSettings)
        }
    }
    entry<Playlists> {
        PlaylistsRoute(
            onOpenPlaylist = { onOpen(PlaylistDetail(it)) },
            onOpenLinked = { onOpen(LinkedPlaylist(it)) },
            onOpenSettings = onOpenSettings,
        )
    }
    entry<Settings> { SettingsRoute(onOpen, onBack) }
    entry<UsbDacSettings> { UsbDacSettingsRoute(onBack) }
    entry<OtherOutputSettings> { OtherOutputSettingsRoute(onBack) }
    entry<Licenses> { LicensesRoute(onBack) }
    entry<AlbumDetail> { key -> AlbumDetailRoute(key, onPlay, onBack) }
    entry<ArtistDetail> { key ->
        ArtistDetailRoute(key, onPlay, onOpenAlbum = { onOpen(AlbumDetail(it)) }, onBack = onBack)
    }
    entry<PlaylistDetail> { key -> PlaylistDetailRoute(key, onPlay, onBack) }
    entry<LinkedPlaylist> { key -> LinkedPlaylistRoute(key, onPlay, onOpen, onBack) }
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
