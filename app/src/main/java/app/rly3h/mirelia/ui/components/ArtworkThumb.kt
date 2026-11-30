package app.rly3h.mirelia.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.MireliaArt
import coil3.compose.AsyncImage

/**
 * Rounded artwork of the file at [artworkPath]. The placeholder icon is drawn first, so it shows
 * while the artwork loads and when there is none. The size comes from [modifier].
 */
@Composable
fun ArtworkThumb(
    artworkPath: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 8.dp,
    @DrawableRes placeholder: Int = R.drawable.ic_music_note,
) {
    Box(
        modifier.clip(RoundedCornerShape(cornerRadius)).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(placeholder), null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        if (artworkPath != null) {
            AsyncImage(MireliaArt(artworkPath), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}
