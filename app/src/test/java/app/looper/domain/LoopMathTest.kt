package app.looper.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class LoopMathTest {
    private val sr = 48000

    @Test
    fun overlapFollowsTheExampleInTheBrief() {
        // 30 s backing, take over 8-12 s.
        val start = 8L * sr
        val frames = 4L * sr
        assertEquals(start until 12L * sr, LoopMath.overlap(start, frames, 0, 30L * sr))
        // Selection 10-14 s: only the take's last two seconds are audible.
        assertEquals(10L * sr until 12L * sr, LoopMath.overlap(start, frames, 10L * sr, 14L * sr))
        assertNull(LoopMath.overlap(start, frames, 12L * sr, 20L * sr)) // half-open: 12 s is outside
        assertTrue(LoopMath.isOutsideSelection(start, frames, 0, 8L * sr))
    }

    @Test
    fun rangesAreClampedAndAtLeast500ms() {
        val t = 10L * sr
        assertEquals(0L to t, LoopMath.validRange(-5, t + 100, t, sr))
        assertNull(LoopMath.validRange(0, sr / 2L - 1, t, sr))
        assertEquals(0L to sr / 2L, LoopMath.validRange(0, sr / 2L, t, sr))
        assertNull(LoopMath.validRange(0, t, sr / 2L - 1, sr)) // backing itself too short
    }

    @Test
    fun formatsMinutesSecondsMilliseconds() {
        assertEquals("0:00.000", LoopMath.formatTime(0, sr))
        assertEquals("0:08.000", LoopMath.formatTime(8L * sr, sr))
        assertEquals("1:05.010", LoopMath.formatTime(65L * sr + 480, sr))
        assertEquals("-0:00.010", LoopMath.formatMs(-10))
        assertEquals("1:05.0", LoopMath.formatClock(65L * sr + 480, sr))
        assertEquals("0:32", LoopMath.formatDuration(32_999))
        assertEquals(480L, LoopMath.msToFrames(10.0, sr))
    }

    @Test
    fun defaultTitleIsDateBasedAndEnglish() {
        val t = 1_798_225_680_000L // 2026-12-25 19:08 UTC
        assertEquals("Fri Dec 25, 19:08", LoopMath.defaultTitle(t, ZoneOffset.UTC))
    }

    @Test
    fun passesPhaseAndSongLength() {
        assertEquals(1, LoopMath.passes(500, 0))
        assertEquals(1, LoopMath.passes(80, 100))
        assertEquals(3, LoopMath.passes(250, 100))
        assertEquals(1, LoopMath.songPasses(listOf(1, 1)))
        assertEquals(12, LoopMath.songPasses(listOf(1, 4, 6)))
        assertEquals(8, LoopMath.songPasses(listOf(7, 8), max = 20))
    }
}
