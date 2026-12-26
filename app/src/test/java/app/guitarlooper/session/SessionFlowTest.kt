package app.guitarlooper.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.guitarlooper.audio.HostAudio
import app.guitarlooper.data.TakeKind
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * End-to-end session workflow against the real native looper core (host
 * build) and a real Room database. The microphone is simulated by scripted
 * constant levels, so each layer has a distinct, measurable level:
 * backing 0.1, take 1 0.2, take 2 0.3, overdub 0.05.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionFlowTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private fun assertLevel(expected: Double, actual: Double, what: String) =
        assertTrue("$what: expected ≈$expected, got $actual", abs(expected - actual) < 0.02)

    @Test
    fun firstFiveMinutes_compareTakes_overdub_undo_and_coldRestart() = runBlocking(main) {
        val id = UUID.randomUUID().toString()
        val scope = Harness.newScope(main)
        val h = Harness(context, id, scope)
        h.start()
        assertEquals(TransportStatus.Ready, h.state.status)
        assertNull("untouched draft is not stored", h.repo.load(id))

        // 1-2. Record Backing, play, Finish Backing: the loop closes and repeats immediately.
        HostAudio.setConstantInput(h.engine, 0.1f)
        h.controller.recordBacking()
        h.until("recording backing") { it.status == TransportStatus.RecordingBacking && !it.preparingMic }
        h.pump(2000)
        h.controller.finishBacking()
        h.until("backing loops") { it.hasBacking && it.status == TransportStatus.Playing }
        val loopLen = h.state.loopEnd - h.state.loopStart
        assertTrue("backing ≈ 2 s + input latency, was $loopLen", abs(loopLen - (2 * 48000 + 240)) <= 960)
        assertEquals(0L, h.state.loopStart)
        h.until("backing saved") { it.pendingSaves == 0 }
        assertNotNull(h.repo.load(id)!!.session.backingAssetId)
        assertLevel(0.1, h.level(), "backing alone")

        // 3. Record Take while playing: armed with a countdown, then one pass, then auditioned.
        HostAudio.setConstantInput(h.engine, 0.2f)
        h.controller.recordTake()
        h.until("armed with countdown") { it.status == TransportStatus.Armed && it.countdownMs != null }
        assertTrue(h.state.markersLocked)
        h.until("recording take 1") { it.status == TransportStatus.RecordingTake }
        h.until("take 1 saved") { it.takes.size == 1 && it.takes[0].saved && it.status == TransportStatus.Playing }
        val take1 = h.state.takes[0]
        assertEquals("Take 1", take1.name)
        assertEquals(0L, take1.startFrame)
        assertEquals(loopLen, take1.frameCount)
        assertTrue(take1.enabled)
        assertLevel(0.3, h.level(), "backing + take 1")

        // 4. Record Take again: the backing is heard alone during the attempt.
        HostAudio.setConstantInput(h.engine, 0.3f)
        h.controller.recordTake()
        h.until("recording take 2") { it.status == TransportStatus.RecordingTake }
        assertFalse("take 1 muted during capture", h.state.takes[0].enabled)
        assertLevel(0.1, h.level(300, 100), "backing alone while recording take 2")
        h.until("take 2 saved") { it.takes.size == 2 && it.takes.all { t -> t.saved } && it.status == TransportStatus.Playing }
        val take2 = h.state.takes[1]
        assertFalse(h.state.takes[0].enabled)
        assertTrue(take2.enabled)
        assertLevel(0.4, h.level(), "backing + only the new take")

        // 5. Switch between takes without restarting playback.
        val before = h.engine.snapshot().playhead
        h.controller.only(take1.id)
        val switched = h.pump(100)
        val after = h.engine.snapshot().playhead
        val expected = (before + 4800) % loopLen
        assertEquals("comparing takes keeps the playhead", expected, after)
        assertLevel(0.3, switched.takeLast(2400).sumOf { abs(it.toDouble()) } / 2400, "only take 1")
        h.controller.only(take2.id)
        assertLevel(0.4, h.level(), "only take 2")
        h.controller.setTakeEnabled(take1.id, true)
        assertLevel(0.6, h.level(), "both takes together")

        // Cancel while armed leaves everything as it was.
        HostAudio.setConstantInput(h.engine, 0.9f)
        h.controller.recordTake()
        h.until("armed") { it.status == TransportStatus.Armed && it.countdownMs != null }
        h.controller.cancel()
        h.until("disarmed") { it.status == TransportStatus.Playing }
        assertEquals(2, h.state.takes.size)
        assertLevel(0.6, h.level(), "mix after cancel while armed")

        // Cancel during capture restores the previous mix.
        h.controller.recordTake()
        h.until("capturing to cancel") { it.status == TransportStatus.RecordingTake }
        assertLevel(0.1, h.level(300, 100), "takes muted during capture")
        h.controller.cancel()
        h.until("cancelled") { it.status == TransportStatus.Playing }
        assertEquals(2, h.state.takes.size)
        assertTrue(h.state.takes.all { it.enabled })
        assertLevel(0.6, h.level(), "mix restored after cancel")

        // Overdub hears everything, then Stop saves the partial layer and stops playback.
        HostAudio.setConstantInput(h.engine, 0.05f)
        h.controller.overdub()
        h.until("overdubbing") { it.status == TransportStatus.RecordingTake }
        assertLevel(0.6, h.level(300, 100), "overdub hears all enabled layers")
        h.pump(400)
        h.controller.stop()
        h.until("partial overdub saved") { it.takes.size == 3 && it.takes.all { t -> t.saved } && it.pendingSaves == 0 }
        val overdub = h.state.takes[2]
        assertEquals(TakeKind.Overdub, overdub.kind)
        assertTrue("partial length, was ${overdub.frameCount}", overdub.frameCount in 24000 until loopLen)
        assertFalse(h.state.playing)
        assertEquals(TransportStatus.Stopped, h.state.status)

        // Undo disables the newest layer; Redo restores it. No files are deleted.
        h.controller.undo()
        assertFalse(h.state.takes[2].enabled)
        assertTrue(h.state.takes[0].enabled && h.state.takes[1].enabled)
        h.controller.redo()
        assertTrue(h.state.takes[2].enabled)
        h.controller.undo()
        h.controller.redo()

        // Notes, Unicode names, range edits.
        h.controller.setTitle("練習 — Übung 🎸")
        h.controller.setNotes("I rush the turnaround")
        h.controller.setTakeNotes(take1.id, "Better space after the first phrase")
        h.controller.setTakeName(take2.id, "Take 2 ✓ smoother")
        h.controller.setTakeGain(take2.id, 0.5f)
        assertTrue(h.controller.setRange(24000, 72000))
        h.controller.nudgeLoopStart(10)
        assertFalse("loop shorter than 500 ms is rejected", h.controller.setRange(24000, 40000))
        h.pump(20)
        assertEquals(24480L, h.state.loopStart)
        assertEquals(72000L, h.state.loopEnd)

        // Reference render of the saved mix from A.
        h.controller.play()
        h.pump(20)
        h.controller.seek(24480)
        h.pump(20)
        val reference = h.pump(500)
        h.controller.stop()
        h.pump(20)

        delay(800) // let debounced autosaves run
        h.controller.close()
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        h.close()

        // Next day: cold restart with a fresh database connection, engine and controller.
        val scope2 = Harness.newScope(main)
        val h2 = Harness(context, id, scope2)
        h2.start()
        val s = h2.state
        assertEquals("練習 — Übung 🎸", s.title)
        assertEquals("I rush the turnaround", s.notes)
        assertEquals(24480L, s.loopStart)
        assertEquals(72000L, s.loopEnd)
        assertEquals(listOf("Take 1", "Take 2 ✓ smoother", "Overdub 3"), s.takes.map { it.name })
        assertEquals("Better space after the first phrase", s.takes[0].notes)
        assertEquals(listOf(true, true, true), s.takes.map { it.enabled })
        assertEquals(0.5f, s.takes[1].gain)
        assertEquals(overdub.frameCount, s.takes[2].frameCount)
        assertEquals(TransportStatus.Stopped, s.status)

        h2.controller.play()
        h2.pump(20)
        h2.controller.seek(24480)
        h2.pump(20)
        val replay = h2.pump(500)
        val diff = reference.indices.maxOf { abs(reference[it] - replay[it]) }
        assertTrue("same audio after restart, max diff $diff", diff < 1e-5f)

        h2.controller.close()
        h2.close()
    }

    @Test
    fun notesOnlySessionIsSaved_untouchedDraftIsNot() = runBlocking(main) {
        val untouched = UUID.randomUUID().toString()
        Harness(context, untouched, Harness.newScope(main)).let { h ->
            h.start()
            h.controller.close()
            assertNull(h.repo.load(untouched))
            h.close()
        }
        val notesOnly = UUID.randomUUID().toString()
        Harness(context, notesOnly, Harness.newScope(main)).let { h ->
            h.start()
            h.controller.setNotes("Work on alternate picking ✍️")
            h.controller.close()
            val stored = h.repo.load(notesOnly)
            assertNotNull(stored)
            assertEquals("Work on alternate picking ✍️", stored!!.session.notes)
            assertNull(stored.session.backingAssetId)
            h.close()
        }
    }

    @Test
    fun shortBackingIsRejectedWithRetryPrompt() = runBlocking(main) {
        val h = Harness(context, UUID.randomUUID().toString(), Harness.newScope(main))
        h.start()
        HostAudio.setConstantInput(h.engine, 0.1f)
        h.controller.recordBacking()
        h.until("recording") { it.status == TransportStatus.RecordingBacking && !it.preparingMic }
        h.pump(200)
        h.controller.finishBacking()
        h.until("rejected") { it.status == TransportStatus.Ready && it.messages.isNotEmpty() }
        assertEquals(MessageAction.RecordBackingAgain, h.state.messages.first().action)
        assertFalse(h.state.hasBacking)
        h.controller.close()
        h.close()
    }

    @Test
    fun backgroundingAndDisconnectKeepPartialRecordings() = runBlocking(main) {
        val id = UUID.randomUUID().toString()
        val h = Harness(context, id, Harness.newScope(main))
        h.start()
        HostAudio.setConstantInput(h.engine, 0.1f)
        h.controller.recordBacking()
        h.until("recording") { it.status == TransportStatus.RecordingBacking && !it.preparingMic }
        h.pump(1500)
        h.controller.finishBacking()
        h.until("looping") { it.hasBacking && it.status == TransportStatus.Playing && it.pendingSaves == 0 }

        // Route change / device disconnect in the middle of a take.
        h.controller.recordTake()
        h.until("recording") { it.status == TransportStatus.RecordingTake }
        h.pump(600)
        HostAudio.simulateDisconnect(h.engine)
        h.until("partial take saved after disconnect") { it.takes.size == 1 && it.takes[0].saved && it.outputOpen }
        assertTrue(h.state.takes[0].frameCount in 20000 until 34000)
        assertTrue(h.state.messages.any { it.text.startsWith("Audio device changed") })
        assertFalse(h.state.inputOpen)

        // Backgrounding mid-overdub stops capture, releases the mic and keeps the audio.
        h.controller.overdub()
        h.until("overdubbing") { it.status == TransportStatus.RecordingTake }
        h.pump(500)
        h.controller.onBackground()
        h.until("saved in background") { it.takes.size == 2 && it.takes.all { t -> t.saved } && it.pendingSaves == 0 }
        assertFalse(h.state.inputOpen)
        assertFalse(h.state.outputOpen)
        h.controller.onForeground()
        h.until("output reopened") { it.outputOpen }
        assertFalse(h.state.playing)

        h.controller.close()
        assertEquals(2, h.repo.load(id)!!.takes.size)
        h.close()
    }

    @Test
    fun recordingFromStoppedStartsAtA_andDeleteTakeRemovesFile() = runBlocking(main) {
        val id = UUID.randomUUID().toString()
        val h = Harness(context, id, Harness.newScope(main))
        h.start()
        HostAudio.setConstantInput(h.engine, 0.1f)
        h.controller.recordBacking()
        h.until("recording") { it.status == TransportStatus.RecordingBacking && !it.preparingMic }
        h.pump(3000)
        h.controller.finishBacking()
        h.until("looping") { it.hasBacking && it.pendingSaves == 0 }
        h.controller.stop()
        h.pump(50)
        assertTrue(h.controller.setRange(48000, 96000))
        h.pump(20)

        // From Stopped, capture starts at A together with playback (no countdown).
        HostAudio.setConstantInput(h.engine, 0.2f)
        h.controller.recordTake()
        h.until("recording immediately") { it.status == TransportStatus.RecordingTake }
        h.until("saved") { it.takes.size == 1 && it.takes[0].saved }
        val t = h.state.takes[0]
        assertEquals(48000L, t.startFrame)
        assertEquals(48000L, t.frameCount)

        // Full Loop: the take only plays inside its own span (1-2 s); A/B edits never change it.
        h.controller.fullLoop()
        h.pump(20)
        assertEquals(t.startFrame, h.state.takes[0].startFrame)
        assertEquals(t.frameCount, h.state.takes[0].frameCount)
        assertTrue(h.controller.setRange(100_000, 140_000))
        h.pump(20)
        assertTrue("take is outside the selection", h.state.takes[0].outsideSelection)

        val stored = h.repo.load(id)!!
        val file = h.files.fileFor(stored.assets.getValue(stored.takes[0].assetId).fileName)
        assertTrue(file.exists())
        h.controller.deleteTake(t.id)
        h.until("deleted") { it.takes.isEmpty() }
        delay(300)
        assertFalse("take file deleted", file.exists())
        assertTrue(h.repo.load(id)!!.takes.isEmpty())
        h.controller.close()
        h.close()
    }
}
