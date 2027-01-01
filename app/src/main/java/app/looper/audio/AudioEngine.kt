package app.looper.audio

enum class CaptureMode(val nativeValue: Int) { Take(0), Overdub(1) }

enum class CaptureState { Idle, Armed, Capturing, Tail }

data class EngineSnapshot(
    val playhead: Long,
    val clock: Long,
    val loopStart: Long,
    val loopEnd: Long,
    val timeline: Long,
    val backingFramesRecorded: Long,
    val captureFilled: Long,
    val loops: Long,
    /** Passes of the loop since playback started at the top of the song. */
    val cycle: Long,
    /** Song cycle at which the current overdub's first pass started. */
    val captureCycle: Long,
    val playing: Boolean,
    val captureState: CaptureState,
    val backingRecording: Boolean,
    val inputPeak: Float,
    val outputPeak: Float,
    val streamRunning: Boolean,
) {
    companion object {
        val EMPTY = EngineSnapshot(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, CaptureState.Idle, false, 0f, 0f, false)
    }
}

sealed interface EngineEvent {
    val handle: Int

    data class CaptureStarted(override val handle: Int, val startFrame: Long) : EngineEvent
    /** [phase]: song cycle (mod the take's passes) at which its first pass plays. */
    data class CapturePassEnded(override val handle: Int, val frames: Long, val phase: Int) : EngineEvent
    data class CaptureCompleted(override val handle: Int, val frames: Long, val phase: Int) : EngineEvent
    data class CaptureCancelled(override val handle: Int, val reason: CancelReason) : EngineEvent
    data class BackingCompleted(override val handle: Int, val frames: Long) : EngineEvent
    data class BackingTooShort(override val handle: Int, val frames: Long) : EngineEvent
    data class BackingCancelled(override val handle: Int) : EngineEvent
    data class BackingLimitReached(override val handle: Int, val frames: Long) : EngineEvent
}

enum class CancelReason { UserOrStop, TooShort, Rejected }

data class StreamInfo(
    val sampleRate: Int,
    val outputDeviceId: Int,
    val inputDeviceId: Int,
    val inputSessionId: Int,
    val outputBurst: Int,
    val outputBufferFrames: Int,
    val inputBurst: Int,
    val inputBufferFrames: Int,
    val outputOpen: Boolean,
    val inputOpen: Boolean,
    val outputExclusive: Boolean,
    val inputExclusive: Boolean,
)

data class LoadedAudio(val handle: Int, val sampleRate: Int, val frames: Long)

/**
 * Kotlin facade over the native engine. Calls are cheap and non-blocking
 * except [openOutput], [openInput], [loadWav] and [writeWav], which should
 * run off the main thread.
 */
class AudioEngine {
    private val ptr: Long

    init {
        NativeEngine.ensureLoaded()
        ptr = NativeEngine.create()
    }

    @Volatile private var released = false

    /** Exposed for test hooks that drive the host build of the engine. */
    internal val nativeHandle: Long get() = ptr

    fun openOutput(sampleRate: Int, deviceId: Int = 0): Int = NativeEngine.openOutput(ptr, sampleRate, deviceId)
    fun closeOutput() = NativeEngine.closeOutput(ptr)
    fun openInput(deviceId: Int, allocateSession: Boolean): Int = NativeEngine.openInput(ptr, deviceId, allocateSession)
    fun closeInput() = NativeEngine.closeInput(ptr)
    val isDisconnected: Boolean get() = NativeEngine.isDisconnected(ptr)

    fun streamInfo(): StreamInfo {
        val v = NativeEngine.streamInfo(ptr)
        return StreamInfo(
            sampleRate = v[0], outputDeviceId = v[1], inputDeviceId = v[2], inputSessionId = v[3],
            outputBurst = v[4], outputBufferFrames = v[5], inputBurst = v[6], inputBufferFrames = v[7],
            outputOpen = v[8] != 0, inputOpen = v[9] != 0, outputExclusive = v[10] != 0, inputExclusive = v[11] != 0,
        )
    }

    /** Reported (output, input) latency in ms; negative when the device cannot report it yet. */
    fun latencyMs(): Pair<Double, Double> {
        val v = NativeEngine.latencyMs(ptr)
        return v[0] to v[1]
    }

    val sampleRate: Int get() = NativeEngine.sampleRate(ptr)
    fun allocateBuffer(frames: Long): Int = NativeEngine.allocateBuffer(ptr, frames)

    fun loadWav(path: String): LoadedAudio? {
        val r = NativeEngine.loadWav(ptr, path)
        return if (r.size == 3 && r[0] > 0) LoadedAudio(r[0].toInt(), r[1].toInt(), r[2]) else null
    }

    fun lastError(): String = NativeEngine.lastError(ptr)
    /** [passFrames] and [phase] place a layer that spans several passes of the loop; see [app.looper.domain.LoopMath.passes]. */
    fun addLayer(
        handle: Int, start: Long, frames: Long, gain: Float, enabled: Boolean, backing: Boolean,
        passFrames: Long = 0, phase: Int = 0,
    ): Boolean = NativeEngine.addLayer(ptr, handle, start, frames, gain, enabled, backing, passFrames, phase.toLong())
    fun removeLayer(handle: Int) = NativeEngine.removeLayer(ptr, handle)
    fun finishRecording(handle: Int, frames: Long): Boolean = NativeEngine.finishRecording(ptr, handle, frames)
    fun writeWav(handle: Int, frames: Long, path: String): Boolean = NativeEngine.writeWav(ptr, handle, frames, path)
    fun waveform(handle: Int, frames: Long, buckets: Int): FloatArray = NativeEngine.waveform(ptr, handle, frames, buckets)
    fun setEnabled(handle: Int, enabled: Boolean) = NativeEngine.setEnabled(ptr, handle, enabled)
    fun setGain(handle: Int, gain: Float) = NativeEngine.setGain(ptr, handle, gain)
    fun setTimeline(frames: Long) = NativeEngine.setTimeline(ptr, frames)
    fun setRange(a: Long, b: Long) = NativeEngine.setRange(ptr, a, b)
    fun play() = NativeEngine.play(ptr)
    fun stop() = NativeEngine.stop(ptr)
    fun seek(frame: Long) = NativeEngine.seek(ptr, frame)
    fun startBacking(handle: Int): Boolean = NativeEngine.startBacking(ptr, handle)
    fun finishBacking(extraFrames: Long) = NativeEngine.finishBacking(ptr, extraFrames)
    fun cancelBacking() = NativeEngine.cancelBacking(ptr)
    fun armCapture(handle: Int, mode: CaptureMode, compensationFrames: Long, startNow: Boolean): Boolean =
        NativeEngine.armCapture(ptr, handle, mode.nativeValue, compensationFrames, startNow)
    fun cancelCapture() = NativeEngine.cancelCapture(ptr)
    fun finishCaptureEarly() = NativeEngine.finishCaptureEarly(ptr)
    fun forceCompleteCapture() = NativeEngine.forceCompleteCapture(ptr)

    fun snapshot(): EngineSnapshot {
        val v = NativeEngine.snapshot(ptr)
        if (v.size < 16) return EngineSnapshot.EMPTY
        return EngineSnapshot(
            playhead = v[0], clock = v[1], loopStart = v[2], loopEnd = v[3], timeline = v[4],
            backingFramesRecorded = v[5], captureFilled = v[6], loops = v[7], cycle = v[14], captureCycle = v[15],
            playing = v[8] != 0L,
            captureState = CaptureState.entries[v[9].toInt().coerceIn(0, 3)], backingRecording = v[10] != 0L,
            inputPeak = v[11] / 1000f, outputPeak = v[12] / 1000f, streamRunning = v[13] != 0L,
        )
    }

    fun pollEvents(): List<EngineEvent> {
        val v = NativeEngine.pollEvents(ptr)
        val out = ArrayList<EngineEvent>(v.size / 5)
        var i = 0
        while (i + 4 < v.size) {
            val h = v[i + 1].toInt()
            val f = v[i + 2]
            when (v[i].toInt()) {
                1 -> out += EngineEvent.CaptureStarted(h, f)
                2 -> out += EngineEvent.CapturePassEnded(h, f, v[i + 4].toInt())
                3 -> out += EngineEvent.CaptureCompleted(h, f, v[i + 4].toInt())
                4 -> out += EngineEvent.CaptureCancelled(
                    h,
                    when (f) {
                        1L -> CancelReason.TooShort
                        2L -> CancelReason.Rejected
                        else -> CancelReason.UserOrStop
                    },
                )
                5 -> out += EngineEvent.BackingCompleted(h, f)
                6 -> out += EngineEvent.BackingTooShort(h, f)
                7 -> out += EngineEvent.BackingCancelled(h)
                8 -> out += EngineEvent.BackingLimitReached(h, f)
            }
            i += 5
        }
        return out
    }

    fun release() {
        if (released) return
        released = true
        NativeEngine.destroy(ptr)
    }
}
