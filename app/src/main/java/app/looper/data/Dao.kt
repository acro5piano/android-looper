package app.looper.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface LooperDao {
    @Query(
        """
        SELECT s.*, a.frameCount AS backingFrames, a.sampleRate AS backingSampleRate,
          (SELECT COUNT(*) FROM takes t WHERE t.sessionId = s.id) AS takeCount,
          (SELECT group_concat(t.name || ' ' || t.notes, ' ') FROM takes t WHERE t.sessionId = s.id) AS takeText
        FROM sessions s LEFT JOIN audio_assets a ON a.id = s.backingAssetId
        ORDER BY s.practiceDate DESC
        """,
    )
    fun observeSummaries(): Flow<List<SessionSummaryRow>>

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun session(id: String): SessionEntity?

    @Query("SELECT * FROM takes WHERE sessionId = :sessionId ORDER BY number")
    suspend fun takes(sessionId: String): List<TakeEntity>

    @Query("SELECT * FROM audio_assets WHERE id = :id")
    suspend fun asset(id: String): AudioAssetEntity?

    @Query("SELECT * FROM audio_assets")
    suspend fun allAssets(): List<AudioAssetEntity>

    @Upsert
    suspend fun upsertSession(session: SessionEntity)

    @Upsert
    suspend fun upsertTake(take: TakeEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAsset(asset: AudioAssetEntity)

    @Query("UPDATE takes SET enabled = :enabled, gain = :gain WHERE id = :id")
    suspend fun updateTakeMix(id: String, enabled: Boolean, gain: Float)

    @Query("UPDATE takes SET name = :name, notes = :notes WHERE id = :id")
    suspend fun updateTakeText(id: String, name: String, notes: String)

    @Query("SELECT * FROM takes WHERE id = :id")
    suspend fun take(id: String): TakeEntity?

    @Query("DELETE FROM takes WHERE id = :id")
    suspend fun deleteTakeRow(id: String)

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun deleteSessionRow(id: String)

    @Query("DELETE FROM audio_assets WHERE id = :id")
    suspend fun deleteAssetRow(id: String)

    @Query("SELECT COUNT(*) FROM sessions WHERE backingAssetId = :assetId")
    suspend fun sessionsUsingBacking(assetId: String): Int

    @Query("SELECT COUNT(*) FROM takes WHERE assetId = :assetId")
    suspend fun takesUsingAsset(assetId: String): Int

    @Query("UPDATE sessions SET title = :title, updatedAt = :now WHERE id = :id")
    suspend fun rename(id: String, title: String, now: Long)

    @Transaction
    suspend fun insertTakeWithAsset(asset: AudioAssetEntity, take: TakeEntity, session: SessionEntity) {
        upsertSession(session)
        insertAsset(asset)
        upsertTake(take)
    }

    @Transaction
    suspend fun setBacking(asset: AudioAssetEntity, session: SessionEntity) {
        insertAsset(asset)
        upsertSession(session)
    }

    /** Stores [session] (without a backing) and releases its previous backing asset. Returns file names to delete. */
    @Transaction
    suspend fun clearBacking(session: SessionEntity): List<String> {
        val old = session(session.id)?.backingAssetId
        upsertSession(session)
        return old?.let { releaseAsset(it) } ?: emptyList()
    }

    /** Deletes a take and, if nothing else references it, its asset row. Returns file names to delete. */
    @Transaction
    suspend fun deleteTake(id: String): List<String> {
        val take = take(id) ?: return emptyList()
        deleteTakeRow(id)
        return releaseAsset(take.assetId)
    }

    @Transaction
    suspend fun deleteSession(id: String): List<String> {
        val s = session(id) ?: return emptyList()
        val takeAssets = takes(id).map { it.assetId }
        deleteSessionRow(id) // cascades to takes
        val files = mutableListOf<String>()
        takeAssets.forEach { files += releaseAsset(it) }
        s.backingAssetId?.let { files += releaseAsset(it) }
        return files
    }

    private suspend fun releaseAsset(assetId: String): List<String> {
        if (sessionsUsingBacking(assetId) > 0 || takesUsingAsset(assetId) > 0) return emptyList()
        val asset = asset(assetId) ?: return emptyList()
        deleteAssetRow(assetId)
        return listOf(asset.fileName)
    }
}
