package app.looper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.looper.audio.HostAudio
import app.looper.session.Harness
import app.looper.session.TransportStatus
import app.looper.ui.list.SessionListViewModel
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RepositoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private suspend fun sessionWithBackingAndOverdub(id: String): Harness {
        val h = Harness(context, id, Harness.newScope(main))
        h.start()
        HostAudio.setConstantInput(h.engine, 0.1f)
        h.controller.recordBacking()
        h.until("recording") { it.status == TransportStatus.RecordingBacking && !it.preparingMic }
        h.pump(1200)
        h.controller.finishBacking()
        h.until("looping") { it.hasBacking && it.pendingSaves == 0 }
        assertTrue(h.controller.setRange(4800, 52800))
        HostAudio.setConstantInput(h.engine, 0.2f)
        h.controller.overdub()
        h.until("second pass") { it.overdubPass == 2 }
        h.controller.finishEarly()
        h.until("overdub saved") { it.takes.size == 1 && it.takes[0].saved }
        h.controller.setNotes("original notes")
        h.controller.close()
        return h
    }

    @Test
    fun deleteSession_removesRowsAndFiles() = runBlocking(main) {
        val id = UUID.randomUUID().toString()
        val h = sessionWithBackingAndOverdub(id)
        val repo = h.repo
        val stored = repo.load(id)!!
        val backingFile = h.files.fileFor(stored.assets.getValue(stored.session.backingAssetId!!).fileName)
        val takeFile = h.files.fileFor(stored.assets.getValue(stored.takes[0].assetId).fileName)
        assertTrue(backingFile.exists() && takeFile.exists())
        assertEquals(id, repo.observeSummaries().first().first().id)

        repo.deleteSession(id)
        assertNull(repo.load(id))
        assertFalse("overdub file removed", takeFile.exists())
        assertFalse("backing file removed", backingFile.exists())
        h.close()
    }

    @Test
    fun reconcileRemovesInterruptedWritesAndOrphans() = runBlocking(main) {
        val id = UUID.randomUUID().toString()
        val h = sessionWithBackingAndOverdub(id)
        val dir = h.files.dir
        val tmp = File(dir, "${UUID.randomUUID()}.wav.tmp").apply { writeText("partial") }
        val orphan = File(dir, "${UUID.randomUUID()}.wav").apply { writeText("orphan") }
        val orphanAssetId = UUID.randomUUID().toString()
        File(dir, "$orphanAssetId.wav").writeText("row without owner")
        AppDatabase.open(context, "looper-test.db").let { db ->
            db.dao().insertAsset(AudioAssetEntity(orphanAssetId, "$orphanAssetId.wav", 48000, 10, 1, 0))
            db.close()
        }
        val kept = dir.listFiles()!!.filter { it.name.endsWith(".wav") && it != orphan && !it.name.startsWith(orphanAssetId) }
        assertEquals(2, kept.size)

        val removed = h.repo.reconcile()
        assertEquals(4, removed) // orphan row + its file, stray file, tmp
        assertFalse(tmp.exists())
        assertFalse(orphan.exists())
        assertFalse(File(dir, "$orphanAssetId.wav").exists())
        kept.forEach { assertTrue("${it.name} kept", it.exists()) }
        assertNotNull(h.repo.load(id))
        h.close()
    }

    @Test
    fun searchMatchesTitlesAndNotes() = runBlocking(main) {
        val id = UUID.randomUUID().toString()
        val h = Harness(context, id, Harness.newScope(main))
        h.start()
        h.controller.setTitle("Blues in A — 練習")
        h.controller.setNotes("I rush the turnaround")
        h.controller.close()
        val list = h.repo.observeSummaries().first()
        assertEquals(1, SessionListViewModel.filter(list, "turnaround").size)
        assertEquals(1, SessionListViewModel.filter(list, "練習").size)
        assertEquals(1, SessionListViewModel.filter(list, "BLUES rush").size)
        assertEquals(0, SessionListViewModel.filter(list, "jazz").size)
        assertNotEquals(0, list.size)
        h.close()
    }
}
