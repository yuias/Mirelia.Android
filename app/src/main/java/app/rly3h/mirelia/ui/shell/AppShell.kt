package app.rly3h.mirelia.ui.shell

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings as SystemSettings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.rly3h.mirelia.MireliaApplication
import app.rly3h.mirelia.engine.OutputStatus
import app.rly3h.mirelia.playback.PlayerConnection
import app.rly3h.mirelia.playback.PlayerUiState
import app.rly3h.mirelia.ui.components.PlayPaths
import app.rly3h.mirelia.ui.components.appGraph
import app.rly3h.mirelia.ui.nav.Settings
import app.rly3h.mirelia.ui.nav.Songs
import app.rly3h.mirelia.ui.nav.Tab
import app.rly3h.mirelia.ui.nav.mireliaEntries
import app.rly3h.mirelia.ui.nav.tabTag
import app.rly3h.mirelia.ui.player.PlayerActions
import app.rly3h.mirelia.ui.player.PlayerScreen

internal const val FULL_PLAYER_TAG = "fullPlayer"

/** Binds [AppShell] to the player connection and to the music-access permission. */
@Composable
fun AppShellRoute(connection: PlayerConnection) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val player by connection.state.collectAsStateWithLifecycle()
    val outputStatus by appGraph().outputStatus.collectAsStateWithLifecycle()

    var audioGranted by remember { mutableStateOf(isGranted(context, Manifest.permission.READ_MEDIA_AUDIO)) }
    val grantedAtStart = remember { audioGranted }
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
    // The scan on start-up covers a grant that was already there; a later grant needs its own.
    LaunchedEffect(audioGranted) {
        if (audioGranted && !grantedAtStart) {
            (context.applicationContext as MireliaApplication).graph.libraryScanner.scanIfChanged()
        }
    }

    AppShell(
        player = player,
        audioGranted = audioGranted,
        onRequestAudio = {
            // After a denial the system no longer shows its dialog; only settings can grant.
            val blocked = activity != null &&
                !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_MEDIA_AUDIO)
            if (requested && blocked) {
                context.startActivity(
                    Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                )
            } else {
                launcher.launch(permissions)
            }
        },
        onTogglePlay = connection::togglePlay,
        onNext = connection::next,
        onPlay = connection::playPaths,
        outputStatus = outputStatus,
        playerActions = remember(connection) {
            PlayerActions(
                onTogglePlay = connection::togglePlay,
                onPrevious = connection::previous,
                onNext = connection::next,
                onSeekTo = connection::seekTo,
                onSetShuffle = connection::setShuffle,
                onCycleRepeat = connection::cycleRepeat,
                onJumpTo = connection::jumpTo,
                onMoveQueueItem = connection::moveQueueItem,
                onRemoveQueueItem = connection::removeQueueItem,
            )
        },
    )
}

/**
 * The app's chrome: the destinations, the tab bar, the mini player above it, and the full
 * player over everything. The selected tab is the first entry of [backStack].
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppShell(
    player: PlayerUiState,
    audioGranted: Boolean,
    onRequestAudio: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    onPlay: PlayPaths = { _, _, _ -> },
    backStack: NavBackStack<NavKey> = rememberNavBackStack(Songs),
    playerActions: PlayerActions = PlayerActions(onTogglePlay = onTogglePlay, onNext = onNext),
    outputStatus: OutputStatus = OutputStatus.NONE,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    // Not reset when the player state does: it is empty while the app is stopped.
    val playerVisible = expanded && player.hasMedia

    // NavDisplay keeps the entry content from its first composition, so it reads these lazily.
    val audioGrantedNow by rememberUpdatedState(audioGranted)
    val onRequestAudioNow by rememberUpdatedState(onRequestAudio)
    val onPlayNow by rememberUpdatedState(onPlay)
    val backState = rememberNavigationEventState(NavigationEventInfo.None)
    Box(modifier.fillMaxSize()) {
        Scaffold(
            bottomBar = {
                Column {
                    AnimatedVisibility(
                        visible = player.hasMedia,
                        enter = slideInVertically { it },
                        exit = slideOutVertically { it },
                    ) {
                        MiniPlayer(
                            player,
                            onTogglePlay,
                            onNext,
                            onExpand = { expanded = true },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                    ShortNavigationBar {
                        Tab.entries.forEach { tab ->
                            ShortNavigationBarItem(
                                selected = backStack.firstOrNull() == tab.key,
                                onClick = {
                                    // A tab replaces the whole stack; its own tab again goes back to its root.
                                    backStack[0] = tab.key
                                    while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
                                },
                                icon = { Icon(painterResource(tab.icon), null) },
                                label = { Text(stringResource(tab.label)) },
                                modifier = Modifier.testTag(tabTag(tab)),
                            )
                        }
                    }
                }
            },
            // Each destination and the bars handle their own insets.
            contentWindowInsets = WindowInsets(0),
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                NavDisplay(
                    backStack = backStack,
                    onBack = { backStack.removeLastOrNull() },
                    entryDecorators = listOf(
                        rememberSaveableStateHolderNavEntryDecorator(),
                        rememberViewModelStoreNavEntryDecorator(),
                    ),
                    entryProvider = mireliaEntries(
                        audioGranted = { audioGrantedNow },
                        onRequestAudio = { onRequestAudioNow() },
                        onOpenSettings = { if (backStack.lastOrNull() != Settings) backStack.add(Settings) },
                        onPlay = { paths, index, shuffle -> onPlayNow(paths, index, shuffle) },
                        onOpen = { key -> if (backStack.lastOrNull() != key) backStack.add(key) },
                        onBack = { backStack.removeLastOrNull() },
                    ),
                )
            }
        }

        // Composed only while the player is open: the latest registered handler is called first, so
        // registering on expansion puts it ahead of NavDisplay's, whatever the stack did before.
        // The progress it reports drives the scale of the player below.
        if (playerVisible) {
            NavigationBackHandler(state = backState, onBackCompleted = { expanded = false })
        }
        val backProgress = (backState.transitionState as? NavigationEventTransitionState.InProgress)
            ?.latestEvent?.progress ?: 0f
        AnimatedVisibility(
            visible = playerVisible,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            FullPlayerHost(
                player = player,
                actions = playerActions,
                outputStatus = outputStatus,
                onCollapse = { expanded = false },
                modifier = Modifier.graphicsLayer {
                    val scale = 1f - 0.1f * backProgress
                    scaleX = scale
                    scaleY = scale
                },
            )
        }
    }
}

/** The full player over the whole window. */
@Composable
private fun FullPlayerHost(
    player: PlayerUiState,
    actions: PlayerActions,
    outputStatus: OutputStatus,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier.fillMaxSize().testTag(FULL_PLAYER_TAG)) {
        PlayerScreen(player, actions, onCollapse, Modifier.safeDrawingPadding(), outputStatus)
    }
}

private fun isGranted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
