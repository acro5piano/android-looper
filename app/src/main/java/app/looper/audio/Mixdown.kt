package app.looper.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/** Offline mix of the audible layers, for sharing one pass of the loop as a file. */
object Mixdown {
    class Layer(val samples: FloatArray, val startFrame: Long, val gain: Float)

    /** Short fade at each layer's own edges so a partial layer doesn't click. */
    private const val EDGE_FADE_FRAMES = 96

    /** One pass of [a, b): every layer at its timeline position and gain. Peaks above 0.99 are scaled down. */
    fun mix(layers: List<Layer>, a: Long, b: Long): FloatArray {
        val out = FloatArray((b - a).coerceAtLeast(0).toInt())
        for (l in layers) {
            val n = l.samples.size
            val from = maxOf(0L, a - l.startFrame).toInt()
            val to = minOf(n.toLong(), b - l.startFrame).toInt()
            for (i in from until to) {
                val edge = minOf(i, n - 1 - i)
                val fade = if (edge < EDGE_FADE_FRAMES) (edge + 1f) / (EDGE_FADE_FRAMES + 1) else 1f
                out[(l.startFrame + i - a).toInt()] += l.samples[i] * l.gain * fade
            }
        }
        val peak = out.maxOfOrNull { abs(it) } ?: 0f
        if (peak > 0.99f) {
            val k = 0.99f / peak
            for (i in out.indices) out[i] *= k
        }
        return out
    }

    /** 16-bit PCM mono WAV, which every app and service can open. */
    fun writePcm16(f: File, samples: FloatArray, sampleRate: Int) {
        val bb = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
            .putShort(2).putShort(16)
        bb.put("data".toByteArray()).putInt(samples.size * 2)
        samples.forEach { bb.putShort((it.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()) }
        f.writeBytes(bb.array())
    }
}
