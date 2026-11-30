package app.rly3h.mirelia

import android.app.Application

class MireliaApplication : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }
}
