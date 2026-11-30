package app.rly3h.mirelia.engine

import android.os.Handler
import android.os.HandlerThread

/** The single thread every [EngineApi] call runs on. */
interface EngineScheduler {
    fun post(r: Runnable)

    /** Replaces a pending task with the same [key]. */
    fun postDelayed(key: String, delayMs: Long, r: Runnable)
    fun cancel(key: String)
}

/** [EngineScheduler] on a `HandlerThread("mirelia-engine")`. */
class HandlerThreadScheduler : EngineScheduler {
    private val thread = HandlerThread("mirelia-engine").apply { start() }
    private val handler = Handler(thread.looper)

    // Only the engine thread posts keyed tasks, but any thread may call `post`, so the map
    // is guarded. `Handler` matches by Runnable identity, hence the stored Runnable.
    private val keyed = HashMap<String, Runnable>()

    override fun post(r: Runnable) {
        handler.post(r)
    }

    override fun postDelayed(key: String, delayMs: Long, r: Runnable) {
        val task = object : Runnable {
            override fun run() {
                synchronized(keyed) { keyed.remove(key, this) }
                r.run()
            }
        }
        synchronized(keyed) {
            keyed.put(key, task)?.let(handler::removeCallbacks)
        }
        handler.postDelayed(task, delayMs)
    }

    override fun cancel(key: String) {
        synchronized(keyed) { keyed.remove(key) }?.let(handler::removeCallbacks)
    }

    /** Ends the thread once the tasks already due have run. */
    fun quit() {
        thread.quitSafely()
    }
}
