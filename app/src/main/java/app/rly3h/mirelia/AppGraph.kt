package app.rly3h.mirelia

import android.content.Context
import android.media.AudioManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import app.rly3h.mirelia.engine.AndroidAudioRouteSource
import app.rly3h.mirelia.engine.OutputStatus
import app.rly3h.mirelia.engine.UsbDacOptions
import app.rly3h.mirelia.engine.NativeEngine
import app.rly3h.mirelia.engine.ProbedOutput
import app.rly3h.mirelia.engine.otherAutoRateFlow
import app.rly3h.mirelia.engine.usbDacOptionsFlow
import app.rly3h.mirelia.library.ArtworkSource
import app.rly3h.mirelia.library.LibraryRepository
import app.rly3h.mirelia.library.LibraryScanner
import app.rly3h.mirelia.library.MediaStoreDiscovery
import app.rly3h.mirelia.library.NativeTags
import app.rly3h.mirelia.library.TagReader
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.playback.QueuePersistence
import app.rly3h.mirelia.playlist.LegacyDecoder
import app.rly3h.mirelia.playlist.M3uSources
import app.rly3h.mirelia.playlist.PlaylistRepository
import app.rly3h.mirelia.playlist.SafDocumentAccess
import app.rly3h.mirelia.settings.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Manual dependency graph; each dependency is a lazy singleton created on first use. */
class AppGraph(private val context: Context) {
    /** The output the playback service last published; the service and the UI share one process. */
    val outputStatus = MutableStateFlow(OutputStatus.NONE)

    /**
     * The connected USB DAC's options for the Settings pickers. Each call builds its own route
     * source, because a source holds one listener and the playback service's instance owns its own.
     */
    fun usbDacOptions(): Flow<UsbDacOptions?> =
        usbDacOptionsFlow(AndroidAudioRouteSource(context.getSystemService(AudioManager::class.java)), Dispatchers.IO)

    /** The rate Auto resolves to for the other outputs; its own route source, like [usbDacOptions]. */
    fun otherAutoRate(): Flow<Int> = otherAutoRateFlow(
        AndroidAudioRouteSource(context.getSystemService(AudioManager::class.java)),
        { deviceId ->
            // Its own array: the engine thread may probe at the same time.
            val out = IntArray(2)
            if (NativeEngine.probeOutput(deviceId, out) == 0) ProbedOutput(out[0], out[1]) else null
        },
        Dispatchers.IO,
    )

    val settingsStore: SettingsStore by lazy {
        SettingsStore(
            PreferenceDataStoreFactory.create(produceFile = { context.preferencesDataStoreFile("settings") }),
        )
    }

    val database: MireliaDatabase by lazy {
        Room.databaseBuilder(context, MireliaDatabase::class.java, "mirelia.db").build()
    }

    val trackDao by lazy { database.trackDao() }

    val libraryRepository by lazy { LibraryRepository(trackDao) }

    val queuePersistence by lazy { QueuePersistence(database.savedQueueDao(), settingsStore) }

    val playlistRepository by lazy { PlaylistRepository(database.playlistDao()) }

    val m3uSources by lazy {
        M3uSources(
            SafDocumentAccess(context),
            LegacyDecoder { bytes, hintTld -> NativeTags.decodeLegacy(bytes, hintTld) },
            database.m3uSourceDao(),
            trackDao,
            playlistRepository,
            remaps = { settingsStore.remaps.first() },
            hintTld = { settingsStore.charsetHint.first().resolveTld() },
        )
    }

    /** Reads embedded artwork through the native library, which loads on the first read. */
    val artworkSource = ArtworkSource { path -> NativeTags.readArtwork(path) }

    internal val libraryScanner by lazy {
        LibraryScanner(
            MediaStoreDiscovery(context),
            TagReader { path, hintTld -> NativeTags.read(path, hintTld) },
            trackDao,
            settingsStore,
        )
    }
}
