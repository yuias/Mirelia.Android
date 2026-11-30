package app.rly3h.mirelia.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.rly3h.mirelia.AppGraph
import app.rly3h.mirelia.MireliaApplication

/** The app's dependency graph, for the routes that build their ViewModels from it. */
@Composable
fun appGraph(): AppGraph = (LocalContext.current.applicationContext as MireliaApplication).graph
