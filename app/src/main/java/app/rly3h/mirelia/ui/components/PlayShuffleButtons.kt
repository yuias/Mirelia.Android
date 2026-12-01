package app.rly3h.mirelia.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.rly3h.mirelia.R
import kotlin.random.Random

/** Starts playback: replace the queue with `paths`, start at `index`, and turn shuffle `shuffle` on or off. */
typealias PlayPaths = (paths: List<String>, index: Int, shuffle: Boolean) -> Unit

/** Plays [paths] from the top, or shuffled from a random entry, because the shuffled order always begins with the entry it was started from. */
fun PlayPaths.playAll(paths: List<String>, shuffle: Boolean) {
    if (paths.isEmpty()) return
    this(paths, if (shuffle) Random.nextInt(paths.size) else 0, shuffle)
}

/** The Play and Shuffle pair above a list of [paths]. */
@Composable
fun PlayShuffleButtons(paths: List<String>, onPlay: PlayPaths, modifier: Modifier = Modifier) {
    PlayShuffleButtons(paths.isNotEmpty(), { shuffle -> onPlay.playAll(paths, shuffle) }, modifier)
}

/** The Play and Shuffle pair, for a list whose tracks are only collected when one is pressed. */
@Composable
fun PlayShuffleButtons(
    enabled: Boolean,
    onPlay: (shuffle: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
) {
    Row(modifier.padding(contentPadding), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onPlay(false) }, Modifier.weight(1f), enabled = enabled) {
            Icon(painterResource(R.drawable.ic_play), null, Modifier.size(ButtonDefaults.IconSize))
            Text(stringResource(R.string.play), Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
        FilledTonalButton(onClick = { onPlay(true) }, Modifier.weight(1f), enabled = enabled) {
            Icon(painterResource(R.drawable.ic_shuffle), null, Modifier.size(ButtonDefaults.IconSize))
            Text(stringResource(R.string.shuffle), Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
    }
}
