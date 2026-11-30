package app.rly3h.mirelia

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.rly3h.mirelia.playback.PlayerConnection
import app.rly3h.mirelia.ui.shell.AppShellRoute
import app.rly3h.mirelia.ui.theme.MireliaTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var connection: PlayerConnection

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        connection = PlayerConnection(applicationContext)
        enableEdgeToEdge()
        val graph = (application as MireliaApplication).graph
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { graph.libraryScanner.scanIfChanged() }
                // The first value is the current hint; only later ones are changes.
                launch {
                    graph.settingsStore.charsetHint.distinctUntilChanged().drop(1)
                        .collect { graph.libraryScanner.rereadLegacyRows() }
                }
            }
        }
        setContent {
            MireliaTheme { AppShellRoute(connection) }
        }
    }

    override fun onStart() {
        super.onStart()
        connection.connect()
    }

    override fun onStop() {
        connection.release()
        super.onStop()
    }
}
