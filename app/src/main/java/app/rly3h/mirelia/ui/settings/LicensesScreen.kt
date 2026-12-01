package app.rly3h.mirelia.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.rly3h.mirelia.R
import app.rly3h.mirelia.ui.components.DetailScaffold
import app.rly3h.mirelia.ui.nav.Licenses

/**
 * The third-party code compiled into the app and the asset holding its license text. The build
 * copies each `native/third_party/<name>/LICENSE` to `licenses/<name>.txt`.
 */
internal val NOTICES = listOf(
    "r8brain-free-src" to "licenses/r8brain-free-src.txt",
    "Ooura FFT" to "licenses/ooura-fft.txt",
)

@Composable
fun LicensesRoute(onBack: () -> Unit) {
    val assets = LocalContext.current.assets
    // A few kilobytes in all, so they are read on the main thread.
    val notices = remember { NOTICES.map { (name, path) -> name to assets.open(path).bufferedReader().use { it.readText() } } }
    LicensesScreen(notices, onBack)
}

/** Each of [notices] as its name over its license text. */
@Composable
fun LicensesScreen(notices: List<Pair<String, String>>, onBack: () -> Unit) {
    DetailScaffold(Licenses, onBack) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            item { PageTitle(R.string.licenses) }
            items(notices) { (name, text) ->
                Text(
                    name,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                )
                Text(
                    remember(text) { reflow(text) },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
        }
    }
}

/**
 * Joins the lines of each paragraph of [text]. License files are wrapped at about 80 columns, and
 * those breaks, wrapped again at the screen width, would leave every other line short.
 */
internal fun reflow(text: String): String =
    text.trim().split(Regex("""\n\s*\n""")).joinToString("\n\n") { paragraph ->
        paragraph.lines().joinToString(" ") { it.trim() }
    }
