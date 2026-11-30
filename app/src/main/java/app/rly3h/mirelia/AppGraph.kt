package app.rly3h.mirelia

import android.content.Context

/** Manual dependency graph; each dependency is a lazy singleton created on first use. */
class AppGraph(@Suppress("unused") private val context: Context)
