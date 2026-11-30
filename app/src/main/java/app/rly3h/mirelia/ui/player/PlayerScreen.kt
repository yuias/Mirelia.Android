package app.rly3h.mirelia.ui.player

import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import app.rly3h.mirelia.R
import app.rly3h.mirelia.engine.OutputStatus
import app.rly3h.mirelia.library.MireliaArt
import app.rly3h.mirelia.playback.PlayerUiState
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

internal const val POSITION_LABEL_TAG = "playerPosition"
internal const val SEEK_SLIDER_TAG = "playerSeek"

/** What the full player can ask of the player. */
class PlayerActions(
    val onTogglePlay: () -> Unit = {},
    val onPrevious: () -> Unit = {},
    val onNext: () -> Unit = {},
    val onSeekTo: (positionMs: Long) -> Unit = {},
    val onSetShuffle: (enabled: Boolean) -> Unit = {},
    val onCycleRepeat: () -> Unit = {},
    val onJumpTo: (index: Int) -> Unit = {},
    val onMoveQueueItem: (from: Int, to: Int) -> Unit = { _, _ -> },
    val onRemoveQueueItem: (index: Int) -> Unit = {},
)

/**
 * The full-screen player: artwork, title and artist, a scrubber, the transport row, and the
 * shuffle and repeat toggles, and the output indicator. The Up Next toggle swaps the artwork for the [QueueView]. [nowElapsedMs] is the clock the position is extrapolated on; it
 * is `SystemClock.elapsedRealtime` unless a test supplies its own.
 */
@Composable
fun PlayerScreen(
    state: PlayerUiState,
    actions: PlayerActions,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
    outputStatus: OutputStatus = OutputStatus.NONE,
    nowElapsedMs: () -> Long = SystemClock::elapsedRealtime,
) {
    var showQueue by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onCollapse, modifier = Modifier.align(Alignment.Start)) {
            Icon(painterResource(R.drawable.ic_keyboard_arrow_down), stringResource(R.string.collapse_player))
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            if (showQueue) {
                QueueView(
                    state.queue,
                    state.currentIndex,
                    state.shuffle,
                    actions.onJumpTo,
                    actions.onMoveQueueItem,
                    actions.onRemoveQueueItem,
                    Modifier.fillMaxSize(),
                )
            } else {
                Artwork(state)
            }
        }
        Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
            Text(state.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (state.artist.isNotEmpty()) {
                Text(
                    state.artist,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Scrubber(state, actions.onSeekTo, nowElapsedMs)
        OutputIndicator(outputStatus, Modifier.padding(top = 4.dp))
        Row(
            Modifier.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            IconButton(onClick = actions.onPrevious, enabled = state.hasMedia, modifier = Modifier.size(56.dp)) {
                Icon(painterResource(R.drawable.ic_skip_previous), stringResource(R.string.previous), Modifier.size(32.dp))
            }
            FilledIconButton(onClick = actions.onTogglePlay, modifier = Modifier.size(72.dp)) {
                Icon(
                    painterResource(if (state.showPause) R.drawable.ic_pause else R.drawable.ic_play),
                    stringResource(if (state.showPause) R.string.pause else R.string.play),
                    Modifier.size(40.dp),
                )
            }
            IconButton(onClick = actions.onNext, enabled = state.canNext, modifier = Modifier.size(56.dp)) {
                Icon(painterResource(R.drawable.ic_skip_next), stringResource(R.string.next), Modifier.size(32.dp))
            }
        }
        Row(Modifier.padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            ToggleIcon(R.drawable.ic_shuffle, R.string.shuffle, state.shuffle) { actions.onSetShuffle(it) }
            ToggleIcon(
                if (state.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat,
                when (state.repeatMode) {
                    Player.REPEAT_MODE_ALL -> R.string.repeat_all
                    Player.REPEAT_MODE_ONE -> R.string.repeat_one
                    else -> R.string.repeat_off
                },
                state.repeatMode != Player.REPEAT_MODE_OFF,
            ) { actions.onCycleRepeat() }
            ToggleIcon(R.drawable.ic_queue_music, R.string.up_next, showQueue) { showQueue = it }
        }
    }
}

@Composable
private fun Artwork(state: PlayerUiState) {
    // Animates only when the playing state changes, not while it holds.
    val scale by animateFloatAsState(if (state.showPause) 1f else 0.88f, label = "artworkScale")
    Box(
        Modifier
            .aspectRatio(1f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(8.dp, MaterialTheme.shapes.extraLarge),
        contentAlignment = Alignment.Center,
    ) {
        // Drawn first so it shows through while the artwork loads and when there is none.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_music_note),
                null,
                Modifier.fillMaxSize(0.4f),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        state.mediaId?.let {
            AsyncImage(MireliaArt(it), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** The seek slider with the elapsed and remaining labels, ticking once a second while playing. */
@Composable
private fun Scrubber(state: PlayerUiState, onSeekTo: (Long) -> Unit, nowElapsedMs: () -> Long) {
    val extrapolator = PositionExtrapolator(state.positionMs, state.positionAtElapsedMs, state.durationMs, state.isPlaying)
    // Created with the new state, so a seek shows its result in the same frame.
    val position = remember(extrapolator) { mutableLongStateOf(extrapolator.at(nowElapsedMs())) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(extrapolator, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = nowElapsedMs()
                position.longValue = extrapolator.at(now)
                delay(extrapolator.delayToNextSecondMs(now) ?: break)
            }
        }
    }

    val duration = state.durationMs.takeIf { it > 0 }
    val slider = rememberSliderState()
    // Set from the first touch to the release; the thumb then follows the finger, not the playback.
    var held by remember { mutableStateOf<Float?>(null) }
    // At 0 when the duration is unknown.
    val fraction = duration?.let { (position.longValue.toFloat() / it).coerceIn(0f, 1f) } ?: 0f
    SideEffect { if (held == null) slider.value = fraction }
    val shown = held?.let { (it * (duration ?: 0)).toLong() } ?: position.longValue

    Column(Modifier.fillMaxWidth()) {
        Slider(
            state = slider,
            onValueChange = {
                slider.value = it
                held = it
            },
            enabled = state.canSeek && duration != null,
            onValueChangeFinished = {
                val target = held
                held = null
                if (target != null && duration != null) onSeekTo((target * duration).toLong())
            },
            modifier = Modifier.testTag(SEEK_SLIDER_TAG),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(
                formatClock(shown),
                Modifier.weight(1f).testTag(POSITION_LABEL_TAG),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (duration != null) {
                Text(
                    "-" + formatClock(duration - shown),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

@Composable
private fun ToggleIcon(
    @DrawableRes icon: Int,
    @StringRes description: Int,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    IconToggleButton(checked = checked, onCheckedChange = onCheckedChange) {
        Icon(
            painterResource(icon),
            stringResource(description),
            tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** `m:ss`, or `h:mm:ss` from an hour on; the milliseconds are dropped. */
internal fun formatClock(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    val seconds = total % 60
    val minutes = total / 60 % 60
    val hours = total / 3600
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}
