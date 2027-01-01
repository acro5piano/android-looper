package app.looper.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class MixdownTest {
    @Test
    fun mixesLayersAtTheirPositionAndGainInsideTheLoop() {
        val loop = Mixdown.Layer(FloatArray(1000) { 0.1f }, 0, 1f)
        val partial = Mixdown.Layer(FloatArray(400) { 0.2f }, 300, 0.5f)
        val out = Mixdown.mix(listOf(loop, partial), 200, 800)
        assertEquals(600, out.size)
        assertEquals(0.1f, out[50], 1e-6f) // frame 250: loop only
        assertEquals(0.2f, out[300], 1e-6f) // frame 500: loop + partial at half gain
        assertEquals(0.1f, out[550], 1e-6f) // frame 750: partial has ended
        assertTrue("partial layer fades in", out[100] < 0.11f) // frame 300: its first sample
    }

    @Test
    fun songRepeatsShortLayersUnderALongOne() {
        val chords = Mixdown.Layer(FloatArray(1000) { 0.1f }, 0, 1f)
        // Two passes of 1000 frames, first heard at song cycle 1.
        val solo = Mixdown.Layer(FloatArray(2000) { if (it < 1000) 0.2f else 0.4f }, 0, 1f, passFrames = 1000, passes = 2, phase = 1)
        val out = Mixdown.mix(listOf(chords, solo), 0, 1000, cycles = 4)
        assertEquals(4000, out.size)
        assertEquals(0.5f, out[500], 1e-6f) // cycle 0: solo's second pass
        assertEquals(0.3f, out[1500], 1e-6f) // cycle 1: its first pass
        assertEquals(0.5f, out[2500], 1e-6f)
        assertEquals(0.3f, out[3500], 1e-6f)
    }

    @Test
    fun loudMixIsScaledBelowFullScale() {
        val out = Mixdown.mix(listOf(Mixdown.Layer(FloatArray(500) { 0.8f }, 0, 1f), Mixdown.Layer(FloatArray(500) { 0.8f }, 0, 1f)), 0, 500)
        assertEquals(0.99f, out.maxOf { abs(it) }, 1e-4f)
    }

    @Test
    fun writesPlayable16BitWav() {
        val f = File.createTempFile("mix", ".wav")
        Mixdown.writePcm16(f, floatArrayOf(0f, 0.5f, -1f), 48000)
        val bb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44 + 6, bb.limit())
        assertEquals(1.toShort(), bb.getShort(20)) // PCM
        assertEquals(16.toShort(), bb.getShort(34))
        assertEquals(48000, bb.getInt(24))
        assertEquals(16384.toShort(), bb.getShort(46))
        assertEquals((-32767).toShort(), bb.getShort(48))
        f.delete()
    }
}
