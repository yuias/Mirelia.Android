package app.rly3h.mirelia

import android.content.Context
import app.rly3h.mirelia.engine.OutputStatus
import kotlinx.coroutines.flow.MutableStateFlow

/** Manual dependency graph; each dependency is a lazy singleton created on first use. */
class AppGraph(@Suppress("unused") private val context: Context) {
    /** The output the playback service last published; the service and the UI share one process. */
    val outputStatus = MutableStateFlow(OutputStatus.NONE)
}
