package app.rly3h.mirelia.ui.settings

import android.content.res.AssetManager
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A license text and the third-party components it covers. The build generates the list (LicenseAssetsTask). */
@Serializable
data class LicenseNotice(val names: List<String>, val text: String)

internal fun readNotices(assets: AssetManager): List<LicenseNotice> =
    Json.decodeFromString(assets.open("licenses.json").bufferedReader().use { it.readText() })

@Composable
fun LicensesRoute(onBack: () -> Unit) {
    val assets = LocalContext.current.assets
    // Some tens of kilobytes in all, so they are read on the main thread.
    val notices = remember { readNotices(assets) }
    LicensesScreen(notices, onBack)
}

/** Each of [notices] as its component names over its license text. */
@Composable
fun LicensesScreen(notices: List<LicenseNotice>, onBack: () -> Unit) {
    val paragraphs = remember(notices) { notices.map { it.names.joinToString() to reflow(it.text) } }
    DetailScaffold(Licenses, onBack) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            item { PageTitle(R.string.licenses) }
            paragraphs.forEach { (names, text) ->
                item {
                    Text(
                        names,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp),
                    )
                }
                // One item per paragraph: the long licenses take several screens, and laying one
                // out as a single text would stall the scroll.
                items(text) { paragraph ->
                    Text(
                        paragraph,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    )
                }
            }
        }
    }
}

private val RULE = Regex("""[-=*\s]+""")

/**
 * The paragraphs of [text], each with its lines joined. License files are wrapped at about 80
 * columns, and those breaks, wrapped again at the screen width, would leave every other line short.
 * Underlines and the asterisk boxes of MPL-2.0 only work in a fixed-width font, so they are dropped.
 */
internal fun reflow(text: String): List<String> =
    text.lines()
        .map { line -> line.trim().let { if (it.length > 1 && it.startsWith('*') && it.endsWith('*')) it.trim('*', ' ') else it } }
        .joinToString("\n") { if (RULE.matches(it)) "" else it }
        .split(Regex("""\n\s*\n"""))
        .map { paragraph -> paragraph.trim().replace(Regex("""\n(?!\* )"""), " ") }
        .filter { it.isNotEmpty() }
