package org.imdtv.iptvtv.data.db

import androidx.room.*

/** A null provider is a tombstone: deleting a playlist does not re-import the same revision. */
@Entity(
    tableName = "remote_playlist_binding",
    foreignKeys = [ForeignKey(entity = ProviderEntity::class, parentColumns = ["id"], childColumns = ["providerId"], onDelete = ForeignKey.SET_NULL)],
    indices = [Index(value = ["providerId"], unique = true)],
)
data class RemotePlaylistBinding(
    @PrimaryKey val remotePlaylistId: String,
    val providerId: Long?,
    val appliedRevision: Long,
    val appliedUpdatedAt: String,
)

@Dao
interface RemotePlaylistBindingDao {
    @Query("SELECT * FROM remote_playlist_binding WHERE remotePlaylistId = :id")
    suspend fun get(id: String): RemotePlaylistBinding?
    @Upsert suspend fun put(binding: RemotePlaylistBinding)
}
