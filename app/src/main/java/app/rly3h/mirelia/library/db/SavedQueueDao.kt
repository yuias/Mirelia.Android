package app.rly3h.mirelia.library.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction

/** The paths of the play queue as it was last saved, in queue order. */
@Dao
abstract class SavedQueueDao {
    @Query("SELECT path FROM saved_queue ORDER BY position")
    abstract suspend fun paths(): List<String>

    @Query("DELETE FROM saved_queue")
    protected abstract suspend fun clear()

    @Insert
    protected abstract suspend fun insertAll(rows: List<SavedQueueEntity>)

    /** Replaces the saved paths with [paths] (none clears them) in one transaction. */
    @Transaction
    open suspend fun replace(paths: List<String>) {
        clear()
        insertAll(paths.mapIndexed { position, path -> SavedQueueEntity(position, path) })
    }
}
