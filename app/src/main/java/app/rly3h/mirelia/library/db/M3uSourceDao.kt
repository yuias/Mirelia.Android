package app.rly3h.mirelia.library.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** The linked m3u files and folders. A URI is linked at most once. */
@Dao
abstract class M3uSourceDao {
    @Query("SELECT * FROM m3u_sources ORDER BY displayName COLLATE NOCASE, id")
    abstract fun sources(): Flow<List<M3uSourceEntity>>

    @Query("SELECT * FROM m3u_sources WHERE id = :id")
    abstract suspend fun byId(id: Long): M3uSourceEntity?

    @Query("SELECT * FROM m3u_sources WHERE uri = :uri")
    abstract suspend fun byUri(uri: String): M3uSourceEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertIgnoring(source: M3uSourceEntity): Long

    /** Links [uri] and returns the id of its row; a URI that is already linked keeps its row. */
    @Transaction
    open suspend fun add(uri: String, isTree: Boolean, displayName: String): Long {
        val id = insertIgnoring(M3uSourceEntity(uri = uri, isTree = isTree, displayName = displayName))
        return if (id != -1L) id else byUri(uri)!!.id
    }

    @Query("DELETE FROM m3u_sources WHERE id = :id")
    abstract suspend fun delete(id: Long)
}
