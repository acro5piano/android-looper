package app.looper.audio

/** Raw JNI surface of the native looper engine. Use [AudioEngine] instead. */
internal object NativeEngine {
    @Volatile private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            // Unit tests run on the build machine against a host build of the same C++ core.
            val hostLib = System.getProperty("looper.hostLib")
            if (hostLib != null) System.load(hostLib) else System.loadLibrary("looper")
            loaded = true
        }
    }

    external fun create(): Long
    external fun destroy(ptr: Long)
    external fun openOutput(ptr: Long, sampleRate: Int, deviceId: Int): Int
    external fun closeOutput(ptr: Long)
    external fun openInput(ptr: Long, deviceId: Int, allocateSession: Boolean): Int
    external fun closeInput(ptr: Long)
    external fun isDisconnected(ptr: Long): Boolean
    external fun streamInfo(ptr: Long): IntArray
    external fun latencyMs(ptr: Long): DoubleArray
    external fun sampleRate(ptr: Long): Int
    external fun allocateBuffer(ptr: Long, frames: Long): Int
    external fun loadWav(ptr: Long, path: String): LongArray
    external fun lastError(ptr: Long): String
    external fun addLayer(
        ptr: Long, handle: Int, start: Long, frames: Long, gain: Float, enabled: Boolean, backing: Boolean,
        stride: Long, phase: Long,
    ): Boolean
    external fun removeLayer(ptr: Long, handle: Int)
    external fun finishRecording(ptr: Long, handle: Int, frames: Long): Boolean
    external fun writeWav(ptr: Long, handle: Int, frames: Long, path: String): Boolean
    external fun waveform(ptr: Long, handle: Int, frames: Long, buckets: Int): FloatArray
    external fun setEnabled(ptr: Long, handle: Int, enabled: Boolean)
    external fun setGain(ptr: Long, handle: Int, gain: Float)
    external fun setTimeline(ptr: Long, frames: Long)
    external fun setRange(ptr: Long, a: Long, b: Long)
    external fun play(ptr: Long)
    external fun stop(ptr: Long)
    external fun seek(ptr: Long, frame: Long)
    external fun startBacking(ptr: Long, handle: Int): Boolean
    external fun finishBacking(ptr: Long, extraFrames: Long)
    external fun cancelBacking(ptr: Long)
    external fun armCapture(ptr: Long, handle: Int, mode: Int, compensationFrames: Long, startNow: Boolean): Boolean
    external fun cancelCapture(ptr: Long)
    external fun finishCaptureEarly(ptr: Long)
    external fun forceCompleteCapture(ptr: Long)
    external fun snapshot(ptr: Long): LongArray
    external fun pollEvents(ptr: Long): LongArray
}
