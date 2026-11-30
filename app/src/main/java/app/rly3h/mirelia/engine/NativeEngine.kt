package app.rly3h.mirelia.engine

/** JNI entry points of `libmirelia_android.so`. */
internal object NativeEngine {
    init {
        System.loadLibrary("mirelia_android")
    }
}
