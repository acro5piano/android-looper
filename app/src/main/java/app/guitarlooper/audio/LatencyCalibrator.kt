package app.guitarlooper.audio

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

data class CalibrationResult(
    val ok: Boolean,
    /** Measured acoustic round trip (output → speaker → mic → input), ms. */
    val measuredMs: Double,
    /** What the device reported (output + input latency), ms; the app already applies this automatically. */
    val reportedMs: Double,
    val spreadMs: Double,
    val peakDbfs: Double,
    val reason: String? = null,
) {
    /** Offset that makes reported + offset equal the measurement. */
    val suggestedOffsetMs: Int get() = Math.round(measuredMs - reportedMs).toInt()
}

/** Finds each click of [clickTimes] in a recording by short-window correlation. */
object ClickAnalysis {
    val CLICK_TIMES = listOf(0.25, 0.75, 1.25, 1.75, 2.25, 2.75)
    const val LENGTH_SECONDS = 3

    fun clickTrack(sampleRate: Int): FloatArray {
        val out = FloatArray(LENGTH_SECONDS * sampleRate)
        for (t in CLICK_TIMES) {
            val s = (t * sampleRate).toInt()
            for (i in 0 until (0.004 * sampleRate).toInt()) {
                out[s + i] = (0.7 * sin(2 * PI * 2000 * i / sampleRate)).toFloat()
            }
        }
        return out
    }

    /** Returns (median lag ms, spread ms) of the recording relative to the click track. */
    fun lags(reference: FloatArray, recording: FloatArray, sampleRate: Int): Pair<Double, Double> {
        val win = (0.004 * sampleRate).toInt()
        val minLag = -(0.1 * sampleRate).toInt()
        val maxLag = (0.45 * sampleRate).toInt()
        val lags = CLICK_TIMES.map { t ->
            val s = (t * sampleRate).toInt()
            var best = -1.0
            var bestLag = 0
            for (lag in minLag..maxLag) {
                var acc = 0.0
                for (i in 0 until win) {
                    val j = s + lag + i
                    if (j >= 0 && j < recording.size) acc += reference[s + i] * recording[j]
                }
                if (abs(acc) > best) {
                    best = abs(acc)
                    bestLag = lag
                }
            }
            bestLag * 1000.0 / sampleRate
        }.sorted()
        val n = lags.size
        val median = (lags[(n - 1) / 2] + lags[n / 2]) / 2
        // Ignore the single worst click on each side when judging consistency.
        val spread = lags[n - 2] - lags[1]
        return median to spread
    }
}

/**
 * Measures the real speaker-to-microphone round trip by playing a click track
 * on a temporary engine and recording it. Only meaningful when the mic can
 * hear the output (built-in speaker); with headphones it reports failure.
 */
class LatencyCalibrator(
    private val createEngine: () -> AudioEngine,
    private val advance: suspend (AudioEngine, Long) -> Unit,
    private val workDir: File,
    private val streams: CoroutineDispatcher,
) {
    suspend fun measure(sampleRate: Int, inputDeviceId: Int): CalibrationResult {
        val e = createEngine()
        val clicks = File(workDir, "calibration_clicks.wav")
        val rec = File(workDir, "calibration_take.wav")
        try {
            val sr = withContext(streams) { e.openOutput(sampleRate) }
            if (sr <= 0) return fail("Couldn't open audio output.")
            val track = ClickAnalysis.clickTrack(sr)
            withContext(streams) { WavFiles.writeFloat(clicks, track, sr) }
            val b = withContext(streams) { e.loadWav(clicks.path) } ?: return fail("Couldn't prepare the test clicks.")
            e.addLayer(b.handle, 0, b.frames, 1f, true, true)
            e.setTimeline(b.frames)
            if (withContext(streams) { e.openInput(inputDeviceId, false) } != 0) return fail("Couldn't open the microphone.")
            // Warm up so the device can report timestamps.
            e.play()
            advance(e, 500)
            val (o, i) = e.latencyMs()
            val reported = if (o >= 0 && i >= 0) o + i else 0.0
            e.stop()
            advance(e, 60)
            val len = b.frames
            val h = e.allocateBuffer(len)
            if (h <= 0) return fail("Not enough memory.")
            e.addLayer(h, 0, 0, 1f, false, false)
            e.armCapture(h, CaptureMode.Overdub, 0, true)
            var frames = -1L
            var waited = 0L
            while (frames < 0 && waited < 8000) {
                advance(e, 50)
                waited += 50
                e.pollEvents().filterIsInstance<EngineEvent.CaptureCompleted>().firstOrNull { it.handle == h }
                    ?.let { frames = it.frames }
            }
            e.stop()
            if (frames != len) return fail("The measurement was interrupted.")
            val recording = withContext(streams) {
                if (!e.writeWav(h, frames, rec.path)) null else WavFiles.readFloat(rec)
            } ?: return fail("Couldn't read the measurement.")
            val (lag, spread) = ClickAnalysis.lags(track, recording, sr)
            val peak = recording.maxOf { abs(it) }.toDouble()
            val peakDb = 20 * log10(peak.coerceAtLeast(1e-9))
            val ok = spread <= 3.0 && lag > 0 && peakDb > -70
            return CalibrationResult(
                ok = ok, measuredMs = lag, reportedMs = reported, spreadMs = spread, peakDbfs = peakDb,
                reason = if (ok) null else "Couldn't hear the clicks clearly. Use the speaker, raise the volume, keep the room quiet and try again. With headphones, set the offset by ear.",
            )
        } finally {
            withContext(streams) {
                e.closeInput()
                e.closeOutput()
                e.release()
                clicks.delete()
                rec.delete()
            }
        }
    }

    private fun fail(reason: String) = CalibrationResult(false, 0.0, 0.0, 0.0, -120.0, reason)
}
