package app.guitarlooper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.guitarlooper.audio.HostAudio
import app.guitarlooper.session.Harness
import app.guitarlooper.session.TransportStatus
import app.guitarlooper.ui.log.PracticeLogViewModel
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
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RepositoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private suspend fun sessionWithBackingAndTake(id: String): Harness {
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
        h.controller.recordTake()
        h.until("take saved") { it.takes.size == 1 && it.takes[0].saved }
        h.controller.setNotes("original notes")
        h.controller.close()
        return h
    }

    @Test
    fun practiceAgain_thenDeleteOriginal_keepsSharedBackingPlayable() = runBlocking(main) {
        val original = UUID.randomUUID().toString()
        val h = sessionWithBackingAndTake(original)
        val repo = h.repo
        val stored = repo.load(original)!!
        val backingFile = h.files.fileFor(stored.assets.getValue(stored.session.backingAssetId!!).fileName)
        val takeFile = h.files.fileFor(stored.assets.getValue(stored.takes[0].assetId).fileName)

        val copyId = repo.practiceAgain(original, System.currentTimeMillis() + 86_400_000, "Practice again")!!
        val copy = repo.load(copyId)!!
        assertEquals(stored.session.backingAssetId, copy.session.backingAssetId)
        assertEquals(4800L, copy.session.loopStartFrame)
        assertEquals(52800L, copy.session.loopEndFrame)
        assertEquals("", copy.session.notes)
        assertTrue(copy.takes.isEmpty())
        // The original entry is untouched.
        assertEquals("original notes", repo.load(original)!!.session.notes)
        assertEquals(1, repo.load(original)!!.takes.size)
        // Newest practice date first.
        val summaries = repo.observeSummaries().first()
        assertEquals(copyId, summaries.first().id)

        repo.deleteSession(original)
        assertNull(repo.load(original))
        assertFalse("original's take file removed", takeFile.exists())
        assertTrue("shared backing survives", backingFile.exists())
        h.close()

        // The new entry still plays its backing after a restart.
        val h2 = Harness(context, copyId, Harness.newScope(main))
        h2.start()
        assertTrue(h2.state.hasBacking)
        assertNull(h2.state.banner)
        h2.controller.play()
        val level = h2.level()
        assertTrue("backing audible, level $level", abs(level - 0.1) < 0.02)
        h2.controller.close()
        h2.repo.deleteSession(copyId)
        assertFalse("last reference removed → backing deleted", backingFile.exists())
        h2.close()
    }

    @Test
    fun reconcileRemovesInterruptedWritesAndOrphans() = runBlocking(main) {
        val id = UUID.randomUUID().toString()
        val h = sessionWithBackingAndTake(id)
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
    fun searchMatchesTitlesSessionNotesAndTakeNotes() = runBlocking(main) {
        val id = UUID.randomUUID().toString()
        val h = Harness(context, id, Harness.newScope(main))
        h.start()
        h.controller.setTitle("Blues in A — 練習")
        h.controller.setNotes("I rush the turnaround")
        h.controller.close()
        val list = h.repo.observeSummaries().first()
        assertEquals(1, PracticeLogViewModel.filter(list, "turnaround").size)
        assertEquals(1, PracticeLogViewModel.filter(list, "練習").size)
        assertEquals(1, PracticeLogViewModel.filter(list, "BLUES rush").size)
        assertEquals(0, PracticeLogViewModel.filter(list, "jazz").size)
        assertNotEquals(0, list.size)
        h.close()
    }
}
