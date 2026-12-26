package app.guitarlooper.audio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Simulated speaker→mic loopback on the host engine; not a microphone measurement. */
class LatencyCalibratorTest {
    private fun calibrator(loopbackFrames: Long, gain: Float, reportedMs: Double) = LatencyCalibrator(
        createEngine = {
            AudioEngine().also {
                it.openOutput(48000)
                HostAudio.setLoopback(it, loopbackFrames, gain)
                HostAudio.setReportedLatency(it, reportedMs / 2, reportedMs / 2)
            }
        },
        advance = { e, ms -> HostAudio.render(e, ms * 48) },
        workDir = Files.createTempDirectory("cal").toFile(),
        streams = Dispatchers.IO,
    )

    @Test
    fun measuresSimulatedRoundTripAndSuggestsOffset() = runBlocking {
        val r = calibrator(loopbackFrames = 2000, gain = 0.05f, reportedMs = 8.0).measure(48000, 0)
        assertTrue(r.reason ?: "", r.ok)
        assertEquals(2000 / 48.0, r.measuredMs, 0.03)
        assertEquals(8.0, r.reportedMs, 1e-6)
        assertEquals(34, r.suggestedOffsetMs) // 41.7 - 8.0 → late recordings move ~34 ms earlier
        assertTrue(r.spreadMs < 0.1)
    }

    @Test
    fun reportsFailureWhenTheMicCannotHearTheOutput() = runBlocking {
        val r = calibrator(loopbackFrames = 2000, gain = 0f, reportedMs = 8.0).measure(48000, 0)
        assertFalse(r.ok)
        assertTrue(r.reason!!.contains("Couldn't hear the clicks"))
    }

    @Test
    fun clickAnalysisFindsKnownLag() {
        val sr = 48000
        val track = ClickAnalysis.clickTrack(sr)
        val delayed = FloatArray(track.size) { i -> if (i >= 1234) 0.1f * track[i - 1234] else 0f }
        val (lag, spread) = ClickAnalysis.lags(track, delayed, sr)
        assertEquals(1234 * 1000.0 / sr, lag, 1e-9)
        assertEquals(0.0, spread, 1e-9)
    }
}
