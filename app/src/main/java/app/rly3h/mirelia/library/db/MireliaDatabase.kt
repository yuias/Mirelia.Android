package app.rly3h.mirelia.library.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        TrackEntity::class,
        PlaylistEntity::class,
        PlaylistEntryEntity::class,
        M3uSourceEntity::class,
        SavedQueueEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class MireliaDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao

    abstract fun playlistDao(): PlaylistDao

    abstract fun m3uSourceDao(): M3uSourceDao

    abstract fun savedQueueDao(): SavedQueueDao
}
