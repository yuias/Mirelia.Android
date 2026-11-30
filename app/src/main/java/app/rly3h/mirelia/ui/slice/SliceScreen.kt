package app.rly3h.mirelia.ui.slice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.rly3h.mirelia.R
import app.rly3h.mirelia.library.MediaStoreSource
import app.rly3h.mirelia.playback.PlayerConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class SliceRow(val path: String, val title: String)

/**
 * Temporary vertical-slice screen: the MediaStore audio files in a plain list, and a bar for
 * the current track. It is replaced by the app shell.
 */
@Composable
fun SliceScreen(connection: PlayerConnection) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val playerState by connection.state.collectAsStateWithLifecycle()

    var audioGranted by remember { mutableStateOf(isGranted(context, Manifest.permission.READ_MEDIA_AUDIO)) }
    // Survives rotation, so the system dialog is not shown again on every recreation.
    var requested by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        audioGranted = isGranted(context, Manifest.permission.READ_MEDIA_AUDIO)
    }
    val permissions = arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)

    // The grant can change in system settings while the app is in the background.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        audioGranted = isGranted(context, Manifest.permission.READ_MEDIA_AUDIO)
    }
    LaunchedEffect(Unit) {
        if (!requested) {
            requested = true
            val missing = permissions.filterNot { isGranted(context, it) }
            if (missing.isNotEmpty()) launcher.launch(missing.toTypedArray())
        }
    }

    var rows by remember { mutableStateOf<List<SliceRow>?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(audioGranted) {
        if (!audioGranted) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            rows = withContext(Dispatchers.IO) {
                MediaStoreSource(context.contentResolver).queryAll()
                    .map { SliceRow(it.path, it.title?.takeIf(String::isNotBlank) ?: fileTitle(it.path)) }
                    .sortedBy { it.title.lowercase() }
            }
        }
    }

    Scaffold(
        bottomBar = {
            if (playerState.hasMedia) {
                Surface(tonalElevation = 3.dp) {
                    NowPlayingBar(connection, Modifier.navigationBarsPadding())
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            val loaded = rows
            when {
                !audioGranted -> Button(onClick = {
                    // After a denial the system no longer shows its dialog; only settings can grant.
                    val blocked = activity != null &&
                        !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_MEDIA_AUDIO)
                    if (requested && blocked) {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                        )
                    } else {
                        launcher.launch(permissions)
                    }
                }) { Text(stringResource(R.string.allow_music_access)) }

                loaded == null -> Unit
                loaded.isEmpty() -> Text(stringResource(R.string.no_music))
                else -> {
                    val paths = remember(loaded) { loaded.map { it.path } }
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
                        itemsIndexed(loaded, key = { _, row -> row.path }) { index, row ->
                            ListItem(Modifier.clickable { connection.playPaths(paths, index) }) {
                                Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NowPlayingBar(connection: PlayerConnection, modifier: Modifier = Modifier) {
    val state by connection.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    // Position is extrapolated from the last player callback and refreshed on whole seconds
    // of playback, only while playing and visible.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.isPlaying, state.positionMs, state.positionAtElapsedMs) {
        now = SystemClock.elapsedRealtime()
        if (!state.isPlaying) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = SystemClock.elapsedRealtime()
                val position = state.positionAt(now)
                // positionAt clamps at the duration, so past it the delay would stop
                // shrinking toward the next second and spin; the next callback restarts us.
                if (state.durationMs > 0 && position >= state.durationMs) break
                delay(1000 - position % 1000)
            }
        }
    }

    var dragValue by remember { mutableStateOf<Float?>(null) }
    val duration = state.durationMs
    val hasDuration = duration > 0
    Column(modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                state.title,
                Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = connection::togglePlay) {
                Icon(
                    painterResource(if (state.showPause) R.drawable.ic_pause else R.drawable.ic_play),
                    stringResource(if (state.showPause) R.string.pause else R.string.play),
                )
            }
            IconButton(onClick = connection::next, enabled = state.canNext) {
                Icon(painterResource(R.drawable.ic_skip_next), stringResource(R.string.next))
            }
        }
        Slider(
            value = dragValue ?: if (hasDuration) state.positionAt(now).toFloat().coerceIn(0f, duration.toFloat()) else 0f,
            onValueChange = { dragValue = it },
            onValueChangeFinished = {
                dragValue?.let { connection.seekTo(it.toLong()) }
                dragValue = null
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = hasDuration && state.canSeek,
            valueRange = 0f..(if (hasDuration) duration.toFloat() else 1f),
        )
    }
}

private fun isGranted(context: android.content.Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun fileTitle(path: String) = path.substringAfterLast('/').substringBeforeLast('.')
