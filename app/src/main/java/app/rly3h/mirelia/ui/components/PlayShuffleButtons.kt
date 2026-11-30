package app.rly3h.mirelia.ui.components

import androidx.compose.foundation.layout.Arrangement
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

/**
 * The Play and Shuffle pair above a list. Play starts [paths] from the top; Shuffle starts at a
 * random entry, because the shuffled order always begins with the entry it was started from.
 */
@Composable
fun PlayShuffleButtons(paths: List<String>, onPlay: PlayPaths, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(onClick = { onPlay(paths, 0, false) }, Modifier.weight(1f), enabled = paths.isNotEmpty()) {
            Icon(painterResource(R.drawable.ic_play), null, Modifier.size(ButtonDefaults.IconSize))
            Text(stringResource(R.string.play), Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
        FilledTonalButton(
            onClick = { onPlay(paths, Random.nextInt(paths.size), true) },
            Modifier.weight(1f),
            enabled = paths.isNotEmpty(),
        ) {
            Icon(painterResource(R.drawable.ic_shuffle), null, Modifier.size(ButtonDefaults.IconSize))
            Text(stringResource(R.string.shuffle), Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
    }
}
