package app.guitarlooper.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Minimal mono float WAV helpers for calibration signals (recordings themselves are written natively). */
object WavFiles {
    fun writeFloat(f: File, samples: FloatArray, sampleRate: Int) {
        val bb = ByteBuffer.allocate(44 + samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + samples.size * 4).put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()).putInt(16).putShort(3).putShort(1).putInt(sampleRate).putInt(sampleRate * 4)
            .putShort(4).putShort(32)
        bb.put("data".toByteArray()).putInt(samples.size * 4)
        samples.forEach { bb.putFloat(it) }
        f.writeBytes(bb.array())
    }

    fun readFloat(f: File): FloatArray {
        val bb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= bb.limit()) {
            val id = String(ByteArray(4) { bb.get(pos + it) }, Charsets.US_ASCII)
            val size = bb.getInt(pos + 4)
            if (id == "data") {
                val n = minOf(size, bb.limit() - pos - 8) / 4
                return FloatArray(n) { bb.getFloat(pos + 8 + it * 4) }
            }
            pos += 8 + size + (size and 1)
        }
        error("no data chunk")
    }
}
