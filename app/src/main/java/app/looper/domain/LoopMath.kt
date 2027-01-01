package app.looper.domain

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** Pure timeline helpers. All positions are integer frames on the backing timeline; ranges are [a, b). */
object LoopMath {
    const val MIN_LOOP_MS = 500L

    fun minLoopFrames(sampleRate: Int): Long = sampleRate / 2L

    fun msToFrames(ms: Double, sampleRate: Int): Long = (ms * sampleRate / 1000.0).roundToLong()
    fun framesToMs(frames: Long, sampleRate: Int): Long = if (sampleRate <= 0) 0 else frames * 1000 / sampleRate

    /** Part of a take [start, start+frames) audible inside the selection [a, b), or null if none. */
    fun overlap(start: Long, frames: Long, a: Long, b: Long): LongRange? {
        val s = maxOf(start, a)
        val e = minOf(start + frames, b)
        return if (e > s) s until e else null
    }

    fun isOutsideSelection(start: Long, frames: Long, a: Long, b: Long): Boolean = overlap(start, frames, a, b) == null

    /**
     * Passes of the loop a layer spans. A layer recorded over several passes holds them
     * back to back, [passFrames] apart; 0 means it was recorded as a single pass.
     */
    fun passes(frames: Long, passFrames: Long): Int =
        if (passFrames <= 0) 1 else maxOf(1L, (frames + passFrames - 1) / passFrames).toInt()

    /** Passes after which every layer lines up again; capped so odd combinations stay listenable. */
    fun songPasses(layerPasses: List<Int>, max: Int = 64): Int {
        var song = 1L
        for (p in layerPasses) {
            song = song / gcd(song, p.toLong()) * p
            if (song > max) return layerPasses.max()
        }
        return song.toInt()
    }

    private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

    /**
     * Clamps a requested selection into the backing. Returns null when the
     * result would be shorter than the 500 ms minimum.
     */
    fun validRange(a: Long, b: Long, timeline: Long, sampleRate: Int): Pair<Long, Long>? {
        val min = minLoopFrames(sampleRate)
        if (timeline < min) return null
        val ca = a.coerceIn(0, timeline)
        val cb = b.coerceIn(0, timeline)
        if (cb - ca < min) return null
        return ca to cb
    }

    /** "m:ss.mmm" (negative values get a leading minus). */
    fun formatTime(frames: Long, sampleRate: Int): String = formatMs(framesToMs(frames, sampleRate))

    fun formatMs(ms: Long): String {
        val sign = if (ms < 0) "-" else ""
        val v = abs(ms)
        return String.format(Locale.US, "%s%d:%02d.%03d", sign, v / 60000, (v / 1000) % 60, v % 1000)
    }

    /** "m:ss.d", for the transport display. */
    fun formatClock(frames: Long, sampleRate: Int): String {
        val ms = framesToMs(frames, sampleRate).coerceAtLeast(0)
        return String.format(Locale.US, "%d:%02d.%d", ms / 60000, (ms / 1000) % 60, (ms % 1000) / 100)
    }

    /** "m:ss", for list rows. */
    fun formatDuration(ms: Long): String = String.format(Locale.US, "%d:%02d", ms / 60000, (ms / 1000) % 60)

    private val titleFormat = DateTimeFormatter.ofPattern("EEE MMM d, HH:mm", Locale.ENGLISH)
    private val shortDateFormat = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)

    fun defaultTitle(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        titleFormat.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun formatShortDate(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        shortDateFormat.format(Instant.ofEpochMilli(epochMs).atZone(zone))
}
