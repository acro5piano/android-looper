package app.looper.audio

/**
 * Hooks into the host (desktop) build of the native engine. Audio is rendered
 * offline and the "microphone" is a scripted signal; nothing here touches a
 * real device.
 */
object HostAudio {
    init {
        NativeEngine.ensureLoaded()
    }

    private external fun render(ptr: Long, frames: Long, block: Int): FloatArray
    private external fun setInputSignal(ptr: Long, signal: FloatArray, start: Long)
    private external fun setLoopback(ptr: Long, delay: Long, gain: Float)
    private external fun setReportedLatency(ptr: Long, out: Double, inp: Double)
    private external fun simulateDisconnect(ptr: Long)
    private external fun setRecordingBoost(ptr: Long, on: Boolean)

    fun render(e: AudioEngine, frames: Long, block: Int = 192): FloatArray = render(e.nativeHandle, frames, block)

    /** Constant "microphone" level from the engine's current clock onwards. */
    fun setConstantInput(e: AudioEngine, level: Float, seconds: Int = 30) {
        val sr = e.sampleRate.takeIf { it > 0 } ?: 48000
        setInputSignal(e.nativeHandle, FloatArray(sr * seconds) { level }, e.snapshot().clock)
    }

    fun setLoopback(e: AudioEngine, delayFrames: Long, gain: Float) = setLoopback(e.nativeHandle, delayFrames, gain)
    fun setReportedLatency(e: AudioEngine, outMs: Double, inMs: Double) = setReportedLatency(e.nativeHandle, outMs, inMs)
    fun simulateDisconnect(e: AudioEngine) = simulateDisconnect(e.nativeHandle)

    /** Off keeps scripted levels as recorded, so tests can tell layers apart by level. */
    fun setRecordingBoost(e: AudioEngine, on: Boolean) = setRecordingBoost(e.nativeHandle, on)
}
