package app.looper.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/** Offline mix of the audible layers, for sharing the song as a file. */
object Mixdown {
    /** A layer spanning several passes holds them back to back, [passFrames] apart, starting at song cycle [phase]. */
    class Layer(
        val samples: FloatArray,
        val startFrame: Long,
        val gain: Float,
        val passFrames: Long = 0,
        val passes: Int = 1,
        val phase: Int = 0,
    )

    /** Short fade at each layer's own edges so a partial layer doesn't click. */
    private const val EDGE_FADE_FRAMES = 96

    /**
     * [cycles] passes of [a, b) from the top of the song: every layer at its timeline position
     * and gain. Peaks above 0.99 are scaled down.
     */
    fun mix(layers: List<Layer>, a: Long, b: Long, cycles: Int = 1): FloatArray {
        val len = (b - a).coerceAtLeast(0)
        val out = FloatArray((len * cycles).toInt())
        for (cycle in 0 until cycles) {
            for (l in layers) {
                val n = l.samples.size
                // Span of the layer's samples that plays in this pass, and where it sits on the timeline.
                val multi = l.passes > 1
                val offset = if (multi) Math.floorMod(cycle - l.phase, l.passes) * l.passFrames else 0L
                val spanEnd = if (multi) minOf(n.toLong(), offset + l.passFrames) else n.toLong()
                val from = maxOf(offset, a - l.startFrame + offset)
                val to = minOf(spanEnd, b - l.startFrame + offset)
                for (i in from until to) {
                    val s = i.toInt()
                    val edge = minOf(s, n - 1 - s)
                    val fade = if (edge < EDGE_FADE_FRAMES) (edge + 1f) / (EDGE_FADE_FRAMES + 1) else 1f
                    out[(cycle * len + l.startFrame + i - offset - a).toInt()] += l.samples[s] * l.gain * fade
                }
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
