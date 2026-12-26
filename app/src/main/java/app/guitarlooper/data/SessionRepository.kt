package app.guitarlooper.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

data class StoredSession(
    val session: SessionEntity,
    val takes: List<TakeEntity>,
    val assets: Map<String, AudioAssetEntity>,
)

data class SessionSummary(
    val id: String,
    val title: String,
    val practiceDate: Long,
    val notes: String,
    val backingDurationMs: Long?,
    val takeCount: Int,
    val searchText: String,
)

class SessionRepository(private val db: AppDatabase, val files: AudioFileStore) {
    private val dao = db.dao()

    fun observeSummaries(): Flow<List<SessionSummary>> = dao.observeSummaries().map { rows ->
        rows.map { r ->
            SessionSummary(
                id = r.session.id,
                title = r.session.title,
                practiceDate = r.session.practiceDate,
                notes = r.session.notes,
                backingDurationMs = if (r.backingFrames != null && (r.backingSampleRate ?: 0) > 0) {
                    r.backingFrames * 1000 / r.backingSampleRate!!
                } else {
                    null
                },
                takeCount = r.takeCount,
                searchText = listOf(r.session.title, r.session.notes, r.takeText.orEmpty()).joinToString("\n"),
            )
        }
    }

    suspend fun load(id: String): StoredSession? {
        val s = dao.session(id) ?: return null
        val takes = dao.takes(id)
        val assetIds = takes.map { it.assetId } + listOfNotNull(s.backingAssetId)
        val assets = assetIds.mapNotNull { dao.asset(it) }.associateBy { it.id }
        return StoredSession(s, takes, assets)
    }

    suspend fun saveSession(s: SessionEntity) = dao.upsertSession(s)
    suspend fun setBacking(asset: AudioAssetEntity, s: SessionEntity) = dao.setBacking(asset, s)
    suspend fun addTake(asset: AudioAssetEntity, take: TakeEntity, s: SessionEntity) = dao.insertTakeWithAsset(asset, take, s)
    suspend fun updateTakeMix(id: String, enabled: Boolean, gain: Float) = dao.updateTakeMix(id, enabled, gain)
    suspend fun updateTakeText(id: String, name: String, notes: String) = dao.updateTakeText(id, name, notes)
    suspend fun rename(id: String, title: String, now: Long) = dao.rename(id, title, now)

    suspend fun deleteTake(id: String) {
        dao.deleteTake(id).forEach(files::delete)
    }

    suspend fun deleteSession(id: String) {
        dao.deleteSession(id).forEach(files::delete)
    }

    /**
     * Practice Again: a new dated entry that shares the backing file and loop
     * bounds, with fresh notes and no takes. The original stays untouched.
     */
    suspend fun practiceAgain(id: String, now: Long, title: String): String? {
        val s = dao.session(id) ?: return null
        val backing = s.backingAssetId ?: return null
        val copy = s.copy(
            id = UUID.randomUUID().toString(),
            practiceDate = now,
            title = title,
            notes = "",
            backingAssetId = backing,
            nextTakeNumber = 1,
            updatedAt = now,
        )
        dao.upsertSession(copy)
        return copy.id
    }

    /** Called on launch: drops orphaned rows and files left by interrupted writes. */
    suspend fun reconcile(): Int {
        val assets = dao.allAssets()
        var removed = 0
        for (a in assets) {
            if (dao.sessionsUsingBacking(a.id) == 0 && dao.takesUsingAsset(a.id) == 0) {
                dao.deleteAssetRow(a.id)
                removed++
            }
        }
        val known = dao.allAssets().map { it.fileName }.toSet()
        return removed + files.reconcile(known)
    }

    fun close() = db.close()
}
