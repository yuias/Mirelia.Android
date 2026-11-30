package app.rly3h.mirelia.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.SongItem

/** A song row: artwork, the title, and an artist · album line, then [trailing] (such as a menu). */
@Composable
fun SongListItem(
    song: SongItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val artist = song.artist ?: stringResource(R.string.unknown_artist)
    ListItem(
        headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(listOfNotNull(artist, song.album).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = { ArtworkThumb(song.artworkPath, Modifier.size(48.dp)) },
        trailingContent = trailing,
        modifier = modifier.clickable(onClick = onClick),
    )
}
