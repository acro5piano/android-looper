package app.looper.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.looper.audio.HostAudio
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
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * End-to-end session workflow against the real native looper core (host
 * build) and a real Room database. The microphone is simulated by scripted
 * constant levels, so each layer has a distinct, measurable level:
 * backing 0.1, overdub 1 0.2, overdub 2 0.3, overdub 3 0.05.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionFlowTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private fun assertLevel(expected: Double, actual: Double, what: String) =
        assertTrue("$what: expected ≈$expected, got $actual", abs(expected - actual) < 0.02)

    /** Taps Done just after the loop comes round, which keeps exactly one pass. */
    private suspend fun finishAfterOnePass(h: Harness) {
        h.until("second pass") { it.overdubPass == 2 }
        h.controller.finishEarly()
    }

    @Test
    fun backing_overdubs_mute_cancel_and_coldRestart() = runBlocking(main) {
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

        // 3. Overdub while playing: armed with a countdown, then one pass, then auditioned.
        HostAudio.setConstantInput(h.engine, 0.2f)
        h.controller.overdub()
        h.until("armed with countdown") { it.status == TransportStatus.Armed && it.countdownMs != null }
        assertTrue(h.state.markersLocked)
        h.until("overdubbing 1") { it.status == TransportStatus.Overdubbing }
        finishAfterOnePass(h)
        h.until("overdub 1 saved") { it.takes.size == 1 && it.takes[0].saved && it.status == TransportStatus.Playing }
        val take1 = h.state.takes[0]
        assertEquals("Layer 2", take1.name)
        assertEquals(0L, take1.startFrame)
        assertEquals(loopLen, take1.frameCount)
        assertTrue(take1.enabled)
        assertLevel(0.3, h.level(), "backing + overdub 1")

        // 4. A second overdub hears every enabled layer, then adds itself to the mix.
        HostAudio.setConstantInput(h.engine, 0.3f)
        h.controller.overdub()
        h.until("overdubbing 2") { it.status == TransportStatus.Overdubbing }
        assertTrue("overdub 1 stays on during capture", h.state.takes[0].enabled)
        assertLevel(0.3, h.level(300, 100), "backing + overdub 1 while recording overdub 2")
        finishAfterOnePass(h)
        h.until("overdub 2 saved") { it.takes.size == 2 && it.takes.all { t -> t.saved } && it.status == TransportStatus.Playing }
        val take2 = h.state.takes[1]
        assertTrue(h.state.takes.all { it.enabled })
        assertLevel(0.6, h.level(), "backing + both overdubs")

        // 5. Muting a layer doesn't restart playback.
        val before = h.engine.snapshot().playhead
        h.controller.setTakeEnabled(take1.id, false)
        val switched = h.pump(100)
        val after = h.engine.snapshot().playhead
        val expected = (before + 4800) % loopLen
        assertEquals("muting keeps the playhead", expected, after)
        assertLevel(0.4, switched.takeLast(2400).sumOf { abs(it.toDouble()) } / 2400, "overdub 1 muted")
        h.controller.setTakeEnabled(take1.id, true)
        assertLevel(0.6, h.level(), "both overdubs again")

        // Cancel while armed leaves everything as it was.
        HostAudio.setConstantInput(h.engine, 0.9f)
        h.controller.overdub()
        h.until("armed") { it.status == TransportStatus.Armed && it.countdownMs != null }
        h.controller.cancel()
        h.until("disarmed") { it.status == TransportStatus.Playing }
        assertEquals(2, h.state.takes.size)
        assertLevel(0.6, h.level(), "mix after cancel while armed")

        // Cancel during capture discards it and restores the mix from before it started.
        h.controller.overdub()
        h.until("capturing to cancel") { it.status == TransportStatus.Overdubbing }
        assertLevel(0.6, h.level(300, 100), "overdub hears all enabled layers")
        h.controller.setTakeEnabled(take2.id, false)
        h.controller.cancel()
        h.until("cancelled") { it.status == TransportStatus.Playing }
        assertEquals(2, h.state.takes.size)
        assertTrue(h.state.takes.all { it.enabled })
        assertLevel(0.6, h.level(), "mix restored after cancel")

        // Stop during an overdub saves the partial layer and stops playback.
        HostAudio.setConstantInput(h.engine, 0.05f)
        h.controller.overdub()
        h.until("overdubbing 3") { it.status == TransportStatus.Overdubbing }
        h.pump(700)
        h.controller.stop()
        h.until("partial overdub saved") { it.takes.size == 3 && it.takes.all { t -> t.saved } && it.pendingSaves == 0 }
        val overdub = h.state.takes[2]
        assertTrue("partial length, was ${overdub.frameCount}", overdub.frameCount in 24000 until loopLen)
        assertFalse(h.state.playing)
        assertEquals(TransportStatus.Stopped, h.state.status)

        // Notes, Unicode names, range edits.
        h.controller.setTitle("練習 — Übung 🎸")
        assertEquals("Layer 1", h.state.backingName)
        h.controller.setBackingName("Chords")
        h.controller.setNotes("I rush the turnaround")
        h.controller.setTakeName(take2.id, "Layer 3 ✓ smoother")
        h.controller.setTakeGain(take2.id, 0.5f)
        assertTrue(h.controller.setRange(24000, 72000))
        assertTrue(h.controller.setRange(24480, 72000))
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

        // Sharing exports one pass of A–B as a 16-bit WAV named after the session.
        val exported = h.controller.exportMix(File(context.cacheDir, "export-test"))!!
        assertEquals("練習 — Übung 🎸.wav", exported.name)
        assertEquals(44L + 2 * (72000 - 24480), exported.length())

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
        assertEquals("Chords", s.backingName)
        assertEquals(24480L, s.loopStart)
        assertEquals(72000L, s.loopEnd)
        assertEquals(listOf("Layer 2", "Layer 3 ✓ smoother", "Layer 4"), s.takes.map { it.name })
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
    fun overdubSpansSeveralPassesOfAShortLoop() = runBlocking(main) {
        val id = UUID.randomUUID().toString()
        val h = Harness(context, id, Harness.newScope(main))
        h.start()
        HostAudio.setConstantInput(h.engine, 0.1f)
        h.controller.recordBacking()
        h.until("recording") { it.status == TransportStatus.RecordingBacking && !it.preparingMic }
        h.pump(1000)
        h.controller.finishBacking()
        h.until("looping") { it.hasBacking && it.pendingSaves == 0 }
        val loopLen = h.state.loopEnd - h.state.loopStart
        h.controller.stop()
        h.pump(50)

        // A solo over three passes of the chords: keep playing, then Done in the fourth pass.
        HostAudio.setConstantInput(h.engine, 0.2f)
        h.controller.overdub()
        h.until("third pass") { it.overdubPass == 3 }
        assertEquals("Overdubbing", h.state.status.label)
        h.until("fourth pass") { it.overdubPass == 4 }
        h.controller.finishEarly()
        h.until("saved") { it.takes.size == 1 && it.takes[0].saved && it.pendingSaves == 0 }
        assertEquals(3 * loopLen, h.state.takes[0].frameCount)
        assertEquals(3, h.state.songPasses)
        val stored = h.repo.load(id)!!.takes.single()
        assertEquals(loopLen, stored.passFrames)
        assertEquals(0, stored.phase)

        // Sharing exports the whole song: three passes of the loop.
        h.controller.stop()
        h.pump(50)
        val exported = h.controller.exportMix(File(context.cacheDir, "export-song"))!!
        assertEquals(44L + 2 * 3 * loopLen, exported.length())

        // Stop returns to the top of the song.
        assertEquals(1, h.state.songPass)
        h.controller.play()
        h.until("second pass of the song") { it.songPass == 2 }
        h.controller.close()
        h.close()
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

        // Route change / device disconnect in the middle of an overdub.
        h.controller.overdub()
        h.until("recording") { it.status == TransportStatus.Overdubbing }
        h.pump(600)
        HostAudio.simulateDisconnect(h.engine)
        h.until("partial overdub saved after disconnect") { it.takes.size == 1 && it.takes[0].saved && it.outputOpen }
        assertTrue(h.state.takes[0].frameCount in 20000 until 34000)
        assertTrue(h.state.messages.any { it.text.startsWith("Audio device changed") })
        assertFalse(h.state.inputOpen)

        // Backgrounding mid-overdub stops capture, releases the mic and keeps the audio.
        h.controller.overdub()
        h.until("overdubbing") { it.status == TransportStatus.Overdubbing }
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
    fun overdubFromStoppedStartsAtA_andDeleteRemovesFile() = runBlocking(main) {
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
        h.controller.overdub()
        h.until("recording immediately") { it.status == TransportStatus.Overdubbing }
        finishAfterOnePass(h)
        h.until("saved") { it.takes.size == 1 && it.takes[0].saved }
        val t = h.state.takes[0]
        assertEquals(48000L, t.startFrame)
        assertEquals(48000L, t.frameCount)

        // Full loop: the overdub only plays inside its own span (1-2 s); A/B edits never change it.
        h.controller.fullLoop()
        h.pump(20)
        assertEquals(t.startFrame, h.state.takes[0].startFrame)
        assertEquals(t.frameCount, h.state.takes[0].frameCount)
        assertTrue(h.controller.setRange(100_000, 140_000))
        h.pump(20)
        assertTrue("overdub is outside the selection", h.state.takes[0].outsideSelection)

        val stored = h.repo.load(id)!!
        val file = h.files.fileFor(stored.assets.getValue(stored.takes[0].assetId).fileName)
        assertTrue(file.exists())
        h.controller.deleteTake(t.id)
        h.until("deleted") { it.takes.isEmpty() }
        delay(300)
        assertFalse("overdub file deleted", file.exists())
        assertTrue(h.repo.load(id)!!.takes.isEmpty())

        // The first layer can be deleted once it is the only one; the session is empty again.
        val loopFile = h.files.fileFor(stored.assets.getValue(stored.session.backingAssetId!!).fileName)
        h.controller.deleteBacking()
        h.until("empty again") { !it.hasBacking && it.status == TransportStatus.Ready }
        delay(300)
        assertFalse("loop file deleted", loopFile.exists())
        assertNull(h.repo.load(id)!!.session.backingAssetId)
        h.controller.close()
        h.close()
    }
}
