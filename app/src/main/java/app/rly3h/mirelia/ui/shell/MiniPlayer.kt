package app.rly3h.mirelia.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.MireliaArt
import app.rly3h.mirelia.playback.PlayerUiState
import coil3.compose.AsyncImage

internal const val MINI_PLAYER_TAG = "miniPlayer"

/** The rounded card above the tab bar. Tapping it, or swiping it up, calls [onExpand]. */
@Composable
fun MiniPlayer(
    state: PlayerUiState,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val swipeThreshold = with(LocalDensity.current) { 48.dp.toPx() }
    var dragged by remember { mutableFloatStateOf(0f) }
    Surface(
        modifier = modifier
            .testTag(MINI_PLAYER_TAG)
            .draggable(
                state = rememberDraggableState { dragged += it },
                orientation = Orientation.Vertical,
                onDragStopped = {
                    if (dragged < -swipeThreshold) onExpand()
                    dragged = 0f
                },
            )
            .clickable(onClick = onExpand),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                // Drawn first so it shows through while the artwork loads and when there is none.
                Icon(painterResource(R.drawable.ic_music_note), null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                state.mediaId?.let {
                    AsyncImage(MireliaArt(it), null, Modifier.size(40.dp), contentScale = ContentScale.Crop)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(state.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.artist.isNotEmpty()) {
                    Text(
                        state.artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onTogglePlay) {
                Icon(
                    painterResource(if (state.showPause) R.drawable.ic_pause else R.drawable.ic_play),
                    stringResource(if (state.showPause) R.string.pause else R.string.play),
                )
            }
            IconButton(onClick = onNext, enabled = state.canNext) {
                Icon(painterResource(R.drawable.ic_skip_next), stringResource(R.string.next))
            }
        }
    }
}
