package app.guitarlooper

import android.Manifest
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.guitarlooper.audio.AudioEngine
import app.guitarlooper.audio.CaptureMode
import app.guitarlooper.audio.EngineEvent
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Physical-device check: plays a click track through the phone's own output
 * and records it with the real microphone (acoustic speaker→mic loopback),
 * once without and once with the automatic latency correction. This measures
 * the phone's round trip; it is not a guitar recording.
 */
@RunWith(AndroidJUnit4::class)
class DeviceLoopbackTest {
    @get:Rule val mic: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private val tag = "LooperLoopback"
    private val clickTimes = listOf(0.25, 0.75, 1.25, 1.75)

    @Test
    fun speakerToMicLoopbackAlignment() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val am = ctx.getSystemService(AudioManager::class.java)
        val e = AudioEngine()
        val sr = e.openOutput(48000)
        assertTrue("output opened ($sr)", sr > 0)
        val len = 2L * sr
        val backing = FloatArray(len.toInt())
        for (t in clickTimes) {
            val s = (t * sr).toInt()
            for (i in 0 until (0.004 * sr).toInt()) backing[s + i] = (0.7 * sin(2 * PI * 2000 * i / sr)).toFloat()
        }
        val wav = File(ctx.cacheDir, "clicks.wav")
        writeWav(wav, backing, sr)
        val b = e.loadWav(wav.path)!!
        e.addLayer(b.handle, 0, b.frames, 1f, true, true)
        e.setTimeline(b.frames)

        val mic = am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }?.id ?: 0
        assertTrue("input opened", e.openInput(mic, false) == 0)
        e.play()
        Thread.sleep(600)
        val (outMs, inMs) = e.latencyMs()
        val reported = if (outMs >= 0 && inMs >= 0) outMs + inMs else -1.0
        e.stop()
        Thread.sleep(100)

        val results = Bundle()
        val info = e.streamInfo()
        results.putString("route", "outDevice=${info.outputDeviceId} inDevice=${info.inputDeviceId} " +
            "outExclusive=${info.outputExclusive} inExclusive=${info.inputExclusive} burst=${info.outputBurst}")
        results.putDouble("reportedRoundTripMs", reported)
        val lags = mutableMapOf<String, Double>()
        for ((label, compMs) in listOf("uncorrected" to 0.0, "auto" to reported.coerceAtLeast(0.0))) {
            val comp = (compMs * sr / 1000).roundToLong()
            val h = e.allocateBuffer(len)
            e.addLayer(h, 0, 0, 1f, false, false)
            e.armCapture(h, CaptureMode.Overdub, comp, true)
            var frames = -1L
            val deadline = System.currentTimeMillis() + 6000
            while (frames < 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
                e.pollEvents().filterIsInstance<EngineEvent.CaptureCompleted>().firstOrNull { it.handle == h }?.let { frames = it.frames }
            }
            e.stop()
            assertTrue("$label capture completed", frames == len)
            val out = File(ctx.cacheDir, "take_$label.wav")
            assertTrue(e.writeWav(h, frames, out.path))
            val take = readWav(out)
            val lag = medianLagMs(backing, take, sr)
            lags[label] = lag
            results.putDouble("${label}LagMs", lag)
            results.putDouble("${label}PeakDbfs", 20 * kotlin.math.log10(take.maxOf { abs(it) }.toDouble().coerceAtLeast(1e-9)))
            e.removeLayer(h)
            Thread.sleep(300)
        }
        e.closeInput()
        e.closeOutput()
        e.release()

        // The app's calibration on the same route, then a take recorded with its correction applied.
        val cal = app.guitarlooper.audio.LatencyCalibrator(
            createEngine = { AudioEngine() },
            advance = { _, ms -> kotlinx.coroutines.delay(ms) },
            workDir = ctx.cacheDir,
            streams = kotlinx.coroutines.Dispatchers.IO,
        )
        val r = kotlinx.coroutines.runBlocking { cal.measure(48000, mic) }
        results.putBoolean("calibrationOk", r.ok)
        results.putDouble("calibrationMeasuredMs", r.measuredMs)
        results.putDouble("calibrationSpreadMs", r.spreadMs)
        results.putInt("calibrationOffsetMs", r.suggestedOffsetMs)
        if (r.ok) {
            val e2 = AudioEngine()
            e2.openOutput(48000)
            val b2 = e2.loadWav(wav.path)!!
            e2.addLayer(b2.handle, 0, b2.frames, 1f, true, true)
            e2.setTimeline(b2.frames)
            e2.openInput(mic, false)
            e2.play()
            Thread.sleep(600)
            val (o2, i2) = e2.latencyMs()
            val auto2 = if (o2 >= 0 && i2 >= 0) o2 + i2 else 0.0
            e2.stop()
            Thread.sleep(100)
            val comp = ((auto2 + r.suggestedOffsetMs) * sr / 1000).roundToLong()
            val h = e2.allocateBuffer(len)
            e2.addLayer(h, 0, 0, 1f, false, false)
            e2.armCapture(h, CaptureMode.Overdub, comp, true)
            var frames = -1L
            val deadline = System.currentTimeMillis() + 6000
            while (frames < 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
                e2.pollEvents().filterIsInstance<EngineEvent.CaptureCompleted>().firstOrNull { it.handle == h }?.let { frames = it.frames }
            }
            e2.stop()
            val out = File(ctx.cacheDir, "take_calibrated.wav")
            e2.writeWav(h, frames, out.path)
            val residual = medianLagMs(backing, readWav(out), sr)
            results.putDouble("calibratedResidualMs", residual)
            e2.closeInput()
            e2.closeOutput()
            e2.release()
        }
        Log.i(tag, results.toString())
        InstrumentationRegistry.getInstrumentation().sendStatus(0, results)
        assertTrue("click detected without correction (lag ${lags["uncorrected"]})", lags.getValue("uncorrected") > 0)
    }

    /** Median offset (ms) between each backing click and its strongest echo in the recording. */
    private fun medianLagMs(backing: FloatArray, take: FloatArray, sr: Int): Double {
        val win = (0.004 * sr).toInt()
        val maxLag = (0.45 * sr).toInt()
        val minLag = -(0.1 * sr).toInt()
        val lags = clickTimes.map { t ->
            val s = (t * sr).toInt()
            var best = 0.0
            var bestLag = 0
            for (lag in minLag..maxLag) {
                var acc = 0.0
                for (i in 0 until win) {
                    val j = s + lag + i
                    if (j in take.indices) acc += backing[s + i] * take[j]
                }
                if (abs(acc) > best) {
                    best = abs(acc)
                    bestLag = lag
                }
            }
            bestLag * 1000.0 / sr
        }.sorted()
        return (lags[1] + lags[2]) / 2
    }

    private fun writeWav(f: File, s: FloatArray, sr: Int) {
        val bb = ByteBuffer.allocate(44 + s.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + s.size * 4).put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()).putInt(16).putShort(3).putShort(1).putInt(sr).putInt(sr * 4).putShort(4).putShort(32)
        bb.put("data".toByteArray()).putInt(s.size * 4)
        s.forEach { bb.putFloat(it) }
        f.writeBytes(bb.array())
    }

    private fun readWav(f: File): FloatArray {
        val bb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= bb.limit()) {
            val id = String(ByteArray(4) { bb.get(pos + it) })
            val size = bb.getInt(pos + 4)
            if (id == "data") return FloatArray(size / 4) { bb.getFloat(pos + 8 + it * 4) }
            pos += 8 + size + (size and 1)
        }
        error("no data chunk")
    }
}
