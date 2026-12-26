package app.looper.session

import android.content.Context
import app.looper.audio.AudioEngine
import app.looper.audio.HostAudio
import app.looper.data.AppDatabase
import app.looper.data.AudioFileStore
import app.looper.data.SessionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import org.junit.Assert.fail
import java.io.File
import kotlin.math.abs

/**
 * One "app process": database, file store, engine and controller. Creating a
 * second Harness on the same context simulates a cold restart. Audio time is
 * advanced by rendering the host engine offline.
 */
class Harness(
    val context: Context,
    val sessionId: String,
    val scope: CoroutineScope,
    val prefs: FakePrefs = FakePrefs(),
    dbName: String = "looper-test.db",
) {
    val files = AudioFileStore(File(context.filesDir, "audio"))
    val repo = SessionRepository(AppDatabase.open(context, dbName), files)
    val engine = AudioEngine()
    val focus = FakeFocus()
    val controller = SessionController(
        sessionId = sessionId, engine = engine, repo = repo, prefs = prefs, routes = FakeRoutes(),
        echo = FakeEcho(), focus = focus, scope = scope, io = Dispatchers.IO, autoTick = false,
    )
    val sr get() = controller.state.value.sampleRate
    val state get() = controller.state.value

    suspend fun start() {
        controller.start()
        HostAudio.setReportedLatency(engine, 5.0, 5.0)
        HostAudio.setRecordingBoost(engine, false)
    }

    /** Renders audio in 20 ms steps, polling the controller in between. */
    suspend fun pump(ms: Int): FloatArray {
        val total = sr.toLong() * ms / 1000
        val out = FloatArray(total.toInt())
        var done = 0L
        while (done < total) {
            val n = minOf(960L, total - done)
            HostAudio.render(engine, n).copyInto(out, done.toInt())
            done += n
            controller.tick()
            yield()
        }
        return out
    }

    suspend fun until(what: String, timeoutMs: Long = 15_000, cond: (SessionUiState) -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            controller.tick()
            if (cond(state)) return
            pump(20)
            delay(2)
        }
        fail("Timed out waiting for: $what (status=${state.status}, takes=${state.takes.size}, saves=${state.pendingSaves})")
    }

    /** Mean output level over the last [ms] of a freshly rendered [renderMs] window. */
    suspend fun level(renderMs: Int = 200, lastMs: Int = 100): Double {
        val out = pump(renderMs)
        val n = sr * lastMs / 1000
        return out.takeLast(n).sumOf { abs(it.toDouble()) } / n
    }

    fun close() = repo.close()

    companion object {
        fun newScope(dispatcher: kotlinx.coroutines.CoroutineDispatcher) = CoroutineScope(SupervisorJob() + dispatcher)
    }
}
