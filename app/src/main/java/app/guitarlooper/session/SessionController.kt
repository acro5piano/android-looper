package app.guitarlooper.session

import app.guitarlooper.audio.AudioEngine
import app.guitarlooper.audio.AudioFocus
import app.guitarlooper.audio.AudioPreferences
import app.guitarlooper.audio.CancelReason
import app.guitarlooper.audio.CaptureMode
import app.guitarlooper.audio.CaptureState
import app.guitarlooper.audio.DeviceKind
import app.guitarlooper.audio.EchoCanceller
import app.guitarlooper.audio.EchoStatus
import app.guitarlooper.audio.EngineEvent
import app.guitarlooper.audio.EngineSnapshot
import app.guitarlooper.audio.LatencyCalibrator
import app.guitarlooper.audio.RouteInfo
import app.guitarlooper.audio.RouteResolver
import app.guitarlooper.data.AudioAssetEntity
import app.guitarlooper.data.SessionEntity
import app.guitarlooper.data.SessionRepository
import app.guitarlooper.data.TakeEntity
import app.guitarlooper.data.TakeKind
import app.guitarlooper.domain.LoopMath
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/**
 * Coordinates one practice session: transport, recording, mix, markers and
 * persistence. Confined to the main thread; blocking work goes to [io] and
 * stream open/close to a serial dispatcher. Loop timing lives entirely in the
 * native engine; this class only polls it (UI timers never schedule audio).
 */
class SessionController(
    private val sessionId: String,
    private val engine: AudioEngine,
    private val repo: SessionRepository,
    private val prefs: AudioPreferences,
    private val routes: RouteResolver,
    private val echo: EchoCanceller,
    private val focus: AudioFocus,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val now: () -> Long = System::currentTimeMillis,
    private val autoTick: Boolean = true,
    private val calibrator: LatencyCalibrator? = null,
) {
    companion object {
        const val MAX_BACKING_SECONDS = 300
        const val MAX_TAKES = 60
        const val WAVEFORM_BUCKETS = 1200
        private const val STORAGE_MARGIN_BYTES = 8L * 1024 * 1024
    }

    private enum class Phase { Loading, Idle, PreparingMic, RecordingBacking, FinishingBacking, Armed, Capturing, CaptureTail }

    private class TakeModel(
        var entity: TakeEntity,
        var handle: Int?,
        var saved: Boolean,
        var saveError: String? = null,
        var missing: Boolean = false,
        var saving: Boolean = false,
        var deleted: Boolean = false,
    )

    private class PendingCapture(
        val handle: Int,
        val mode: CaptureMode,
        val id: String,
        val createdAt: Long,
        val compensationFrames: Long,
    ) {
        var startFrame: Long = 0
        var mixBefore: Map<String, Boolean>? = null
        var take: TakeModel? = null
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val streams = io.limitedParallelism(1)

    private val _state = MutableStateFlow(SessionUiState(sessionId = sessionId))
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    private var phase = Phase.Loading
    private var session = SessionEntity(
        id = sessionId, practiceDate = 0, title = "", notes = "", backingAssetId = null,
        loopStartFrame = 0, loopEndFrame = 0, backingEnabled = true, backingGain = 1f,
        nextTakeNumber = 1, updatedAt = 0,
    )
    private var defaultTitle = ""
    private var persisted = false
    private var sampleRate = 48000
    private var timeline = 0L
    private var backingHandle: Int? = null
    private var backingSaved = false
    private var backingSaveError: String? = null
    private var waveform: FloatArray? = null
    private val takes = mutableListOf<TakeModel>()
    private var pending: PendingCapture? = null
    private var pendingMode: CaptureMode? = null
    private var cancelRequested = false
    private val undo = ArrayDeque<String>()
    private val redo = ArrayDeque<String>()
    private var snap = EngineSnapshot.EMPTY
    private var outputOpen = false
    private var inputOpen = false
    private var backgrounded = false
    private var closed = false
    private var pendingSaves = 0
    private var saveFailed = false
    private var banner: String? = null
    private var route = RouteInfo.UNKNOWN
    private var inputOptions = emptyList<app.guitarlooper.audio.InputOption>()
    private var echoSupported = false
    private var released = false
    private var recovering = false
    private var calibrating = false
    private var calibrationText: String? = null
    private var echoStatus = EchoStatus.Off
    private var autoLatencyMs: Double? = null
    private var autoLatencyReported = false
    private val messages = mutableListOf<UiMessage>()
    private var nextMessageId = 1L
    private var sessionSaveJob: Job? = null
    private var mixSaveJob: Job? = null
    private val takeTextJobs = mutableMapOf<String, Job>()
    private var tickJob: Job? = null

    // ------------------------------------------------------------------ lifecycle

    suspend fun start() {
        val stored = withContext(io) { repo.load(sessionId) }
        val created = now()
        defaultTitle = LoopMath.defaultTitle(stored?.session?.practiceDate ?: created)
        if (stored != null) {
            session = stored.session
            persisted = true
        } else {
            session = session.copy(practiceDate = created, title = defaultTitle, updatedAt = created)
        }
        val backingAsset = stored?.session?.backingAssetId?.let { stored.assets[it] }
        val rate = withContext(streams) { engine.openOutput(backingAsset?.sampleRate ?: 0) }
        if (rate > 0) {
            sampleRate = rate
            outputOpen = true
        } else {
            sampleRate = backingAsset?.sampleRate ?: 48000
            banner = "Couldn't open audio output. Close other audio apps and reopen this session."
        }

        if (backingAsset != null) {
            val loaded = withContext(io) { engine.loadWav(repo.files.fileFor(backingAsset.fileName).path) }
            when {
                loaded == null -> banner = "The backing recording could not be read. Notes and settings are still available."
                loaded.sampleRate != sampleRate -> {
                    engine.removeLayer(loaded.handle)
                    banner = "The backing was recorded at ${loaded.sampleRate} Hz but the device is running at $sampleRate Hz."
                }
                else -> {
                    backingHandle = loaded.handle
                    backingSaved = true
                    timeline = loaded.frames
                    engine.addLayer(loaded.handle, 0, loaded.frames, session.backingGain, session.backingEnabled, true)
                    engine.setTimeline(loaded.frames)
                    val range = LoopMath.validRange(session.loopStartFrame, session.loopEndFrame, timeline, sampleRate)
                        ?: (0L to timeline)
                    session = session.copy(loopStartFrame = range.first, loopEndFrame = range.second)
                    engine.setRange(range.first, range.second)
                    waveform = withContext(io) { engine.waveform(loaded.handle, loaded.frames, WAVEFORM_BUCKETS) }
                }
            }
        }
        for (t in stored?.takes.orEmpty()) {
            val asset = stored!!.assets[t.assetId]
            val loaded = asset?.let { withContext(io) { engine.loadWav(repo.files.fileFor(it.fileName).path) } }
            val model = TakeModel(t, loaded?.handle, saved = true)
            if (loaded == null || loaded.sampleRate != sampleRate || backingHandle == null) {
                model.missing = true
                loaded?.let { engine.removeLayer(it.handle) }
                model.handle = null
            } else {
                engine.addLayer(loaded.handle, t.startFrame, minOf(t.frameCount, loaded.frames), t.gain, t.enabled, false)
            }
            takes += model
        }
        phase = Phase.Idle
        refreshRoute()
        publish()
        if (autoTick) {
            tickJob = scope.launch {
                while (isActive && !closed) {
                    tick()
                    delay(16)
                }
            }
        }
    }

    /** Polls the engine for events and position. Called ~60 times per second. */
    fun tick() {
        if (released) return
        if (outputOpen && !backgrounded && !recovering && engine.isDisconnected) handleDisconnect()
        for (ev in engine.pollEvents()) handle(ev)
        snap = engine.snapshot()
        publish()
    }

    fun onBackground() {
        if (backgrounded || closed) return
        backgrounded = true
        cancelRequested = true
        scope.launch { shutdownStreams() }
    }

    fun onForeground() {
        if (!backgrounded || closed) return
        backgrounded = false
        scope.launch { reopenOutput() }
    }

    /** Stops everything, saves what can be saved and releases the engine. */
    suspend fun close() {
        if (closed) return
        closed = true
        cancelRequested = true
        tickJob?.cancel()
        shutdownStreams()
        var waited = 0
        while (pendingSaves > 0 && waited < 30_000) {
            delay(50)
            waited += 50
        }
        sessionSaveJob?.cancel()
        mixSaveJob?.cancel()
        takeTextJobs.values.forEach { it.cancel() }
        saveSessionNow()
        saveMixNow()
        takes.filter { it.saved && !it.deleted }.forEach { t ->
            runCatching { withContext(io) { repo.updateTakeText(t.entity.id, t.entity.name, t.entity.notes) } }
        }
        echo.release()
        // Let queued stream work finish, then release on this (main) thread so no
        // engine call can race with it.
        withContext(streams) { }
        released = true
        engine.release()
    }

    private suspend fun shutdownStreams() {
        echo.release()
        focus.abandon()
        if (outputOpen) withContext(streams) { engine.closeOutput() }
        outputOpen = false
        inputOpen = false
        // No stream is running now, so these apply immediately: keep any partial recording.
        engine.stop()
        engine.forceCompleteCapture()
        engine.stop()
        if (phase == Phase.PreparingMic) phase = Phase.Idle
        tick()
    }

    private suspend fun reopenOutput() {
        val r = withContext(streams) { engine.openOutput(sampleRate) }
        outputOpen = r > 0
        if (!outputOpen) message("Couldn't reopen audio output. Leave and reopen the session to try again.")
        refreshRoute()
        publish()
    }

    private fun handleDisconnect() {
        recovering = true
        message("Audio device changed. Playback stopped; anything already recorded was kept.")
        scope.launch {
            shutdownStreams()
            if (!backgrounded && !closed) reopenOutput()
            recovering = false
        }
    }

    fun onRoutesChanged() {
        refreshRoute()
        publish()
    }

    fun onAudioFocusLost() {
        if (snap.playing || phase == Phase.Armed || phase == Phase.Capturing) {
            message("Playback stopped because another app started playing audio.")
        }
        when (phase) {
            Phase.RecordingBacking -> finishBacking()
            else -> stop()
        }
    }

    // ------------------------------------------------------------------ transport

    fun play() {
        if (backingHandle == null || !outputOpen || phase in setOf(Phase.Loading, Phase.PreparingMic,
                Phase.RecordingBacking, Phase.FinishingBacking)
        ) {
            return
        }
        focus.request(::onAudioFocusLost)
        engine.play()
        tickSoon()
    }

    fun stop() {
        when (phase) {
            Phase.PreparingMic -> cancelRequested = true
            Phase.RecordingBacking -> {
                finishBacking()
                return
            }
            else -> Unit
        }
        engine.stop()
        focus.abandon()
        tickSoon()
    }

    fun seek(frame: Long) {
        if (markersLocked() || backingHandle == null) return
        engine.seek(frame.coerceIn(session.loopStartFrame, session.loopEndFrame - 1))
        tickSoon()
    }

    // ------------------------------------------------------------------ backing

    fun recordBacking() {
        if (backingHandle != null || phase != Phase.Idle || !outputOpen || session.backingAssetId != null || calibrating) return
        val maxFrames = sampleRate.toLong() * MAX_BACKING_SECONDS
        if (!hasStorageFor(sampleRate.toLong() * 60)) return
        phase = Phase.PreparingMic
        pendingMode = null
        cancelRequested = false
        publish()
        scope.launch {
            if (!openMic()) {
                phase = Phase.Idle
                publish()
                return@launch
            }
            if (cancelRequested || closed || backgrounded) {
                closeMic()
                phase = Phase.Idle
                publish()
                return@launch
            }
            val handle = engine.allocateBuffer(maxFrames)
            if (handle <= 0) {
                message("Not enough memory to record. Close other apps and try again.")
                closeMic()
                phase = Phase.Idle
                publish()
                return@launch
            }
            backingHandle = handle
            engine.startBacking(handle)
            phase = Phase.RecordingBacking
            focus.request(::onAudioFocusLost)
            publish()
        }
    }

    fun finishBacking() {
        if (phase != Phase.RecordingBacking) return
        // Keep recording for the input latency so the last strum is not cut off.
        val inMs = engine.latencyMs().second
        val extra = if (inMs > 0) LoopMath.msToFrames(inMs, sampleRate) else 0L
        engine.finishBacking(extra)
        phase = Phase.FinishingBacking
        publish()
    }

    // ------------------------------------------------------------------ takes

    fun recordTake() = startCapture(CaptureMode.Take)
    fun overdub() = startCapture(CaptureMode.Overdub)

    private fun startCapture(mode: CaptureMode) {
        if (backingHandle == null || phase != Phase.Idle || !outputOpen || calibrating) return
        if (takes.count { !it.deleted } >= MAX_TAKES) {
            message("This session has the maximum of $MAX_TAKES takes. Delete a take to record another.")
            return
        }
        val a = session.loopStartFrame
        val b = session.loopEndFrame
        val len = b - a
        if (!hasStorageFor(len)) return
        phase = Phase.PreparingMic
        pendingMode = mode
        cancelRequested = false
        publish()
        scope.launch {
            if (!openMic()) {
                phase = Phase.Idle
                pendingMode = null
                publish()
                return@launch
            }
            val (autoMs, reported) = measureRoundTripMs()
            autoLatencyMs = autoMs
            autoLatencyReported = reported
            if (cancelRequested || closed || backgrounded) {
                closeMic()
                phase = Phase.Idle
                pendingMode = null
                publish()
                return@launch
            }
            val offset = prefs.offsetMs(recordingRouteKey())
            val comp = LoopMath.msToFrames(autoMs + offset, sampleRate)
                .coerceIn(-sampleRate.toLong(), 2L * sampleRate)
            val handle = engine.allocateBuffer(len)
            if (handle <= 0) {
                message("Not enough memory to record. Close other apps and try again.")
                closeMic()
                phase = Phase.Idle
                pendingMode = null
                publish()
                return@launch
            }
            engine.addLayer(handle, a, 0, 1f, false, false)
            val startNow = !engine.snapshot().playing
            pending = PendingCapture(handle, mode, UUID.randomUUID().toString(), now(), comp)
            phase = Phase.Armed
            focus.request(::onAudioFocusLost)
            engine.armCapture(handle, mode, comp, startNow)
            tickSoon()
        }
    }

    fun cancel() {
        when (phase) {
            Phase.PreparingMic -> {
                cancelRequested = true
            }
            Phase.RecordingBacking, Phase.FinishingBacking -> engine.cancelBacking()
            Phase.Armed, Phase.Capturing -> engine.cancelCapture()
            else -> Unit
        }
        tickSoon()
    }

    fun finishEarly() {
        if (phase == Phase.Capturing) engine.finishCaptureEarly()
        tickSoon()
    }

    // ------------------------------------------------------------------ mix

    fun setBackingEnabled(enabled: Boolean) {
        val h = backingHandle ?: return
        session = session.copy(backingEnabled = enabled)
        engine.setEnabled(h, enabled)
        scheduleMixSave()
        publish()
    }

    fun setBackingGain(gain: Float) {
        val h = backingHandle ?: return
        session = session.copy(backingGain = gain.coerceIn(0f, 2f))
        engine.setGain(h, session.backingGain)
        scheduleMixSave()
        publish()
    }

    fun setTakeEnabled(id: String, enabled: Boolean) {
        if (mixLocked()) return
        val t = takes.firstOrNull { it.entity.id == id && !it.deleted } ?: return
        applyEnabled(t, enabled)
        scheduleMixSave()
        publish()
    }

    fun setTakeGain(id: String, gain: Float) {
        val t = takes.firstOrNull { it.entity.id == id && !it.deleted } ?: return
        t.entity = t.entity.copy(gain = gain.coerceIn(0f, 2f))
        t.handle?.let { engine.setGain(it, t.entity.gain) }
        scheduleMixSave()
        publish()
    }

    /** Enables this take and disables every other take; the backing switch is preserved. */
    fun only(id: String) {
        if (mixLocked()) return
        if (takes.none { it.entity.id == id && !it.deleted }) return
        for (t in takes) if (!t.deleted) applyEnabled(t, t.entity.id == id)
        scheduleMixSave()
        publish()
    }

    fun undo() {
        if (mixLocked()) return
        while (undo.isNotEmpty()) {
            val id = undo.removeLast()
            val t = takes.firstOrNull { it.entity.id == id && !it.deleted } ?: continue
            applyEnabled(t, false)
            redo.addLast(id)
            break
        }
        scheduleMixSave()
        publish()
    }

    fun redo() {
        if (mixLocked()) return
        while (redo.isNotEmpty()) {
            val id = redo.removeLast()
            val t = takes.firstOrNull { it.entity.id == id && !it.deleted } ?: continue
            applyEnabled(t, true)
            undo.addLast(id)
            break
        }
        scheduleMixSave()
        publish()
    }

    private fun applyEnabled(t: TakeModel, enabled: Boolean) {
        t.entity = t.entity.copy(enabled = enabled)
        t.handle?.let { engine.setEnabled(it, enabled) }
    }

    fun deleteTake(id: String) {
        val t = takes.firstOrNull { it.entity.id == id && !it.deleted } ?: return
        if (pending?.take === t || t.saving) {
            message("This take is still being saved. Try again in a moment.")
            return
        }
        t.deleted = true
        t.handle?.let { engine.removeLayer(it) }
        t.handle = null
        takes.remove(t)
        undo.remove(id)
        redo.remove(id)
        if (t.saved) {
            scope.launch {
                runCatching { withContext(io) { repo.deleteTake(id) } }
                    .onFailure { message("Couldn't delete the take's file. It will be cleaned up on next launch.") }
            }
        }
        publish()
    }

    // ------------------------------------------------------------------ text

    fun setTitle(title: String) {
        session = session.copy(title = title)
        scheduleSessionSave()
        publish()
    }

    fun setNotes(notes: String) {
        session = session.copy(notes = notes)
        scheduleSessionSave()
        publish()
    }

    fun setTakeName(id: String, name: String) = editTake(id) { it.copy(name = name) }
    fun setTakeNotes(id: String, notes: String) = editTake(id) { it.copy(notes = notes) }

    private fun editTake(id: String, change: (TakeEntity) -> TakeEntity) {
        val t = takes.firstOrNull { it.entity.id == id && !it.deleted } ?: return
        t.entity = change(t.entity)
        if (t.saved) {
            takeTextJobs[id]?.cancel()
            takeTextJobs[id] = scope.launch {
                delay(400)
                val e = t.entity
                runCatching { withContext(io) { repo.updateTakeText(e.id, e.name.ifBlank { defaultTakeName(e) }, e.notes) } }
                    .onSuccess { saveFailed = false }
                    .onFailure { saveError() }
                publish()
            }
        }
        publish()
    }

    // ------------------------------------------------------------------ markers

    fun setLoopStartAtPlayhead() = setRange(snap.playhead, session.loopEndFrame)
    fun setLoopEndAtPlayhead() = setRange(session.loopStartFrame, snap.playhead)
    fun nudgeLoopStart(deltaMs: Long) = setRange(
        session.loopStartFrame + LoopMath.msToFrames(deltaMs.toDouble(), sampleRate), session.loopEndFrame,
    )
    fun nudgeLoopEnd(deltaMs: Long) = setRange(
        session.loopStartFrame, session.loopEndFrame + LoopMath.msToFrames(deltaMs.toDouble(), sampleRate),
    )
    fun fullLoop() = setRange(0, timeline)

    fun setRange(a: Long, b: Long): Boolean {
        if (markersLocked() || backingHandle == null) return false
        val r = LoopMath.validRange(a, b, timeline, sampleRate)
        if (r == null) {
            message("The loop must be at least 0.5 s long and inside the backing.")
            publish()
            return false
        }
        session = session.copy(loopStartFrame = r.first, loopEndFrame = r.second)
        engine.setRange(r.first, r.second)
        scheduleMixSave()
        tickSoon()
        return true
    }

    // ------------------------------------------------------------------ settings

    fun setOffsetMs(ms: Int) {
        prefs.setOffsetMs(recordingRouteKey(), ms.coerceIn(-1000, 1000))
        publish()
    }

    fun setEchoCancellation(enabled: Boolean) {
        prefs.echoCancellation = enabled
        publish()
    }

    fun selectInput(deviceId: Int) {
        prefs.inputDeviceId = deviceId
        refreshRoute()
        publish()
    }

    /**
     * Plays clicks through the current output and records them to measure the
     * real round trip, then stores the difference from the device-reported
     * latency as this route's offset. Needs the mic to hear the speaker.
     */
    fun measureLatency() {
        val cal = calibrator ?: return
        if (phase != Phase.Idle || calibrating || !outputOpen) return
        engine.stop()
        calibrating = true
        calibrationText = "Measuring… keep the phone still and the room quiet."
        publish()
        scope.launch {
            // Release the session's stream so the measurement uses the same (exclusive,
            // low-latency) stream configuration that recordings will use.
            withContext(streams) { engine.closeOutput() }
            outputOpen = false
            val mic = prefs.inputDeviceId.takeIf { it > 0 } ?: routes.builtInMicId()
            val r = runCatching { cal.measure(sampleRate, mic) }.getOrNull()
            if (!backgrounded && !closed) reopenOutput()
            calibrating = false
            if (r != null && r.ok) {
                prefs.setOffsetMs(recordingRouteKey(), r.suggestedOffsetMs.coerceIn(-1000, 1000))
                autoLatencyMs = r.reportedMs
                autoLatencyReported = r.reportedMs > 0
                val sign = if (r.suggestedOffsetMs > 0) "+" else ""
                calibrationText = "Measured ${Math.round(r.measuredMs)} ms round trip (device reported " +
                    "${Math.round(r.reportedMs)} ms). Offset set to $sign${r.suggestedOffsetMs} ms."
            } else {
                calibrationText = r?.reason ?: "The measurement failed. Try again."
            }
            message(calibrationText!!)
            publish()
        }
    }

    fun micPermissionDenied(permanently: Boolean) {
        message(
            "Microphone access is needed to record. Playback and notes still work without it.",
            if (permanently) MessageAction.OpenAppSettings else null,
        )
        publish()
    }

    fun consumeMessage(id: Long) {
        messages.removeAll { it.id == id }
        publish()
    }

    fun retrySaves() {
        if (backingSaveError != null) backingHandle?.let { saveBacking(it, timeline) }
        takes.filter { it.saveError != null && !it.deleted }.forEach { saveTake(it) }
        if (saveFailed) {
            scheduleSessionSave()
            scheduleMixSave()
        }
    }

    // ------------------------------------------------------------------ engine events

    private fun handle(ev: EngineEvent) {
        when (ev) {
            is EngineEvent.BackingCompleted -> onBackingCompleted(ev)
            is EngineEvent.BackingTooShort -> {
                engine.removeLayer(ev.handle)
                backingHandle = null
                closeMic()
                phase = Phase.Idle
                message("That backing was too short. Record at least 0.5 seconds.", MessageAction.RecordBackingAgain)
            }
            is EngineEvent.BackingCancelled -> {
                if (ev.handle == backingHandle) {
                    engine.removeLayer(ev.handle)
                    backingHandle = null
                }
                closeMic()
                phase = Phase.Idle
            }
            is EngineEvent.BackingLimitReached ->
                message("Reached the ${MAX_BACKING_SECONDS / 60}-minute backing limit, so the loop was closed.")
            is EngineEvent.CaptureStarted -> {
                val p = pending?.takeIf { it.handle == ev.handle } ?: return
                p.startFrame = ev.startFrame
                p.mixBefore = takes.associate { it.entity.id to it.entity.enabled }
                if (p.mode == CaptureMode.Take) {
                    // Mirrors the engine: previous takes are muted while recording a take.
                    takes.forEach { it.entity = it.entity.copy(enabled = false) }
                }
                phase = Phase.Capturing
            }
            is EngineEvent.CapturePassEnded -> onCapturePassEnded(ev)
            is EngineEvent.CaptureCompleted -> onCaptureCompleted(ev)
            is EngineEvent.CaptureCancelled -> onCaptureCancelled(ev)
        }
    }

    private fun onBackingCompleted(ev: EngineEvent.BackingCompleted) {
        closeMic()
        phase = Phase.Idle
        timeline = ev.frames
        session = session.copy(loopStartFrame = 0, loopEndFrame = ev.frames)
        if (backgrounded || closed) engine.stop()
        saveBacking(ev.handle, ev.frames)
    }

    private fun saveBacking(handle: Int, frames: Long) {
        pendingSaves++
        backingSaveError = null
        publish()
        scope.launch {
            val assetId = session.backingAssetId?.takeIf { !backingSaved } ?: UUID.randomUUID().toString()
            val fileName = "$assetId.wav"
            val written = runCatching {
                withContext(io) {
                    engine.compact(handle, frames)
                    waveform = engine.waveform(handle, frames, WAVEFORM_BUCKETS)
                    writeAudio(handle, frames, fileName)
                }
            }
            publish()
            val stored = written.mapCatching {
                val asset = AudioAssetEntity(assetId, fileName, sampleRate, frames, 1, now())
                session = session.copy(backingAssetId = assetId, updatedAt = now())
                withContext(io) { repo.setBacking(asset, sessionForStore()) }
                persisted = true
            }
            stored.onSuccess { backingSaved = true }
                .onFailure {
                    session = session.copy(backingAssetId = null)
                    withContext(io) { repo.files.delete(fileName) }
                    backingSaveError = "The backing is playable but not saved: ${it.message}. Free some storage, then tap Retry."
                    message(backingSaveError!!, MessageAction.RetrySave)
                }
            pendingSaves--
            publish()
        }
    }

    private fun onCapturePassEnded(ev: EngineEvent.CapturePassEnded) {
        val p = pending?.takeIf { it.handle == ev.handle } ?: return
        val number = session.nextTakeNumber
        session = session.copy(nextTakeNumber = number + 1)
        val kind = if (p.mode == CaptureMode.Overdub) TakeKind.Overdub else TakeKind.Take
        val entity = TakeEntity(
            id = p.id, sessionId = sessionId, number = number, name = "", createdAt = p.createdAt, notes = "",
            assetId = UUID.randomUUID().toString(), startFrame = p.startFrame, frameCount = ev.frames, gain = 1f,
            enabled = true, kind = kind, latencyCompensationFrames = p.compensationFrames, sampleRate = sampleRate,
        )
        val model = TakeModel(entity.copy(name = defaultTakeName(entity)), ev.handle, saved = false)
        p.take = model
        takes += model
        undo.addLast(p.id)
        redo.clear()
        phase = Phase.CaptureTail
    }

    private fun onCaptureCompleted(ev: EngineEvent.CaptureCompleted) {
        val p = pending?.takeIf { it.handle == ev.handle } ?: return
        val t = p.take ?: return
        t.entity = t.entity.copy(frameCount = ev.frames)
        pending = null
        pendingMode = null
        if (phase == Phase.CaptureTail || phase == Phase.Capturing) phase = Phase.Idle
        closeMic()
        saveTake(t)
    }

    private fun onCaptureCancelled(ev: EngineEvent.CaptureCancelled) {
        val p = pending?.takeIf { it.handle == ev.handle }
        if (p != null) {
            p.mixBefore?.let { before ->
                for (t in takes) before[t.entity.id]?.let { applyEnabled(t, it) }
            }
            p.take?.let { takes.remove(it) }
            engine.removeLayer(ev.handle)
            pending = null
        }
        pendingMode = null
        phase = Phase.Idle
        closeMic()
        when (ev.reason) {
            CancelReason.TooShort -> message("That take was shorter than 0.1 s, so it was discarded.")
            CancelReason.Rejected -> message("Recording could not start. Try again.")
            CancelReason.UserOrStop -> Unit
        }
    }

    private fun saveTake(t: TakeModel) {
        val handle = t.handle ?: return
        t.saving = true
        t.saveError = null
        pendingSaves++
        publish()
        scope.launch {
            val e0 = t.entity
            val fileName = "${e0.assetId}.wav"
            val result = runCatching {
                withContext(io) {
                    engine.compact(handle, e0.frameCount)
                    writeAudio(handle, e0.frameCount, fileName)
                }
                val asset = AudioAssetEntity(e0.assetId, fileName, sampleRate, e0.frameCount, 1, now())
                val e = t.entity.let { it.copy(name = it.name.ifBlank { defaultTakeName(it) }) }
                val s = sessionForStore()
                withContext(io) { repo.addTake(asset, e, s) }
                persisted = true
            }
            t.saving = false
            result.onSuccess {
                t.saved = true
                if (t.deleted) {
                    runCatching { withContext(io) { repo.deleteTake(t.entity.id) } }
                } else {
                    saveMixNow()
                }
            }.onFailure {
                runCatching { withContext(io) { repo.files.delete(fileName) } }
                t.saveError = "Not saved: ${it.message ?: "storage error"}. Free some storage, then tap Retry."
                message("Couldn't save ${t.entity.name}. It still plays until you leave.", MessageAction.RetrySave)
            }
            pendingSaves--
            publish()
        }
    }

    @Throws(IOException::class)
    private fun writeAudio(handle: Int, frames: Long, fileName: String): String {
        val tmp = repo.files.tempFor(fileName)
        if (!engine.writeWav(handle, frames, tmp.path)) {
            tmp.delete()
            throw IOException(engine.lastError().ifBlank { "could not write audio" })
        }
        repo.files.finalize(fileName)
        return fileName
    }

    // ------------------------------------------------------------------ persistence

    private fun sessionForStore(): SessionEntity =
        session.copy(title = session.title.ifBlank { defaultTitle }, updatedAt = now())

    private fun isUntouchedDraft(): Boolean =
        !persisted && session.notes.isBlank() && (session.title == defaultTitle || session.title.isBlank()) &&
            session.backingAssetId == null && takes.isEmpty()

    private fun scheduleSessionSave() {
        sessionSaveJob?.cancel()
        sessionSaveJob = scope.launch {
            delay(400)
            saveSessionNow()
            publish()
        }
    }

    private suspend fun saveSessionNow() {
        if (isUntouchedDraft()) return
        val s = sessionForStore()
        runCatching { withContext(io) { repo.saveSession(s) } }
            .onSuccess {
                persisted = true
                saveFailed = false
            }
            .onFailure { saveError() }
    }

    private fun scheduleMixSave() {
        mixSaveJob?.cancel()
        mixSaveJob = scope.launch {
            delay(300)
            saveMixNow()
            publish()
        }
    }

    private suspend fun saveMixNow() {
        // While a take is being captured the mutes are temporary; save after it ends.
        if (pending != null && pending?.take == null && phase != Phase.Idle) return
        if (!persisted) return
        val s = sessionForStore()
        val mix = takes.filter { it.saved && !it.deleted }.map { it.entity }
        runCatching {
            withContext(io) {
                repo.saveSession(s)
                mix.forEach { repo.updateTakeMix(it.id, it.enabled, it.gain) }
            }
        }.onSuccess { saveFailed = false }.onFailure { saveError() }
    }

    private fun saveError() {
        if (!saveFailed) message("Couldn't save your latest changes. Tap Retry or keep editing to try again.", MessageAction.RetrySave)
        saveFailed = true
    }

    // ------------------------------------------------------------------ mic & routes

    private suspend fun openMic(): Boolean {
        if (backgrounded || closed) return false
        val preferred = prefs.inputDeviceId.takeIf { it > 0 } ?: routes.builtInMicId()
        val wantEcho = prefs.echoCancellation
        var r = withContext(streams) { engine.openInput(preferred, wantEcho) }
        if (r != 0 && preferred != 0) r = withContext(streams) { engine.openInput(0, wantEcho) }
        if (r != 0) {
            if (backgrounded || closed) return false
            message("Couldn't open the microphone. Make sure no other app is recording, then try again.")
            return false
        }
        inputOpen = true
        echoStatus = echo.attach(engine.streamInfo().inputSessionId, wantEcho)
        refreshRoute()
        return true
    }

    private fun closeMic() {
        if (!inputOpen) return
        inputOpen = false
        echo.release()
        scope.launch {
            withContext(streams) { if (!released) engine.closeInput() }
            refreshRoute()
            publish()
        }
    }

    /** Round-trip (output + input) latency, as reported by the device when possible. */
    private suspend fun measureRoundTripMs(): Pair<Double, Boolean> {
        repeat(10) {
            val (o, i) = engine.latencyMs()
            if (o >= 0 && i >= 0) return (o + i) to true
            delay(15)
        }
        val info = engine.streamInfo()
        val est = (info.outputBufferFrames + 2 * info.inputBurst).toDouble() * 1000.0 / sampleRate
        return est to false
    }

    private fun refreshRoute() {
        if (released) return
        val info = engine.streamInfo()
        route = routes.resolve(if (info.outputOpen) info.outputDeviceId else 0, if (info.inputOpen) info.inputDeviceId else 0)
        inputOptions = routes.inputs()
        echoSupported = echo.isSupported()
    }

    private fun recordingRouteKey(): String {
        val inKind = if (inputOpen) {
            route.inputKind
        } else {
            val sel = prefs.inputDeviceId
            inputOptions.firstOrNull { it.deviceId == sel }?.kind ?: DeviceKind.BuiltInMic
        }
        return "${route.outputKind.name}|${inKind.name}"
    }

    private fun hasStorageFor(frames: Long): Boolean {
        val needed = frames * 4 + STORAGE_MARGIN_BYTES
        if (repo.files.freeBytes() < needed) {
            message("Not enough free storage to record (about ${needed / (1024 * 1024)} MB needed). Existing recordings are safe.")
            publish()
            return false
        }
        return true
    }

    // ------------------------------------------------------------------ helpers

    private fun markersLocked(): Boolean = phase in setOf(
        Phase.Loading, Phase.PreparingMic, Phase.RecordingBacking, Phase.FinishingBacking, Phase.Armed, Phase.Capturing,
    )

    private fun mixLocked(): Boolean = phase == Phase.Capturing && pending?.mode == CaptureMode.Take

    private fun defaultTakeName(e: TakeEntity): String =
        if (e.kind == TakeKind.Overdub) "Overdub ${e.number}" else "Take ${e.number}"

    private fun message(text: String, action: MessageAction? = null) {
        if (messages.any { it.text == text }) return
        messages += UiMessage(nextMessageId++, text, action)
    }

    private fun tickSoon() {
        if (!autoTick || released) return
        scope.launch {
            delay(5)
            tick()
        }
        publish()
    }

    private fun publish() {
        val playing = snap.playing && outputOpen
        val status = when {
            phase == Phase.Loading -> TransportStatus.Loading
            phase == Phase.RecordingBacking || phase == Phase.FinishingBacking -> TransportStatus.RecordingBacking
            phase == Phase.PreparingMic && pendingMode == null -> TransportStatus.RecordingBacking
            phase == Phase.PreparingMic || phase == Phase.Armed -> TransportStatus.Armed
            phase == Phase.Capturing -> TransportStatus.RecordingTake
            backingHandle == null && session.backingAssetId == null -> TransportStatus.Ready
            pendingSaves > 0 && !playing -> TransportStatus.Saving
            playing -> TransportStatus.Playing
            else -> TransportStatus.Stopped
        }
        val a = session.loopStartFrame
        val b = session.loopEndFrame
        val countdown = if (phase == Phase.Armed && snap.captureState == CaptureState.Armed && snap.playing) {
            LoopMath.framesToMs((b - snap.playhead).coerceAtLeast(0), sampleRate)
        } else {
            null
        }
        val key = recordingRouteKey()
        _state.value = SessionUiState(
            sessionId = sessionId,
            loading = phase == Phase.Loading,
            title = session.title,
            notes = session.notes,
            practiceDate = session.practiceDate,
            sampleRate = sampleRate,
            hasBacking = backingHandle != null && timeline > 0,
            timelineFrames = timeline,
            waveform = waveform,
            loopStart = a,
            loopEnd = b,
            playhead = if (phase == Phase.RecordingBacking) 0 else snap.playhead,
            playing = playing,
            status = status,
            preparingMic = phase == Phase.PreparingMic,
            captureMode = pending?.mode ?: pendingMode,
            countdownMs = countdown,
            recordedBackingFrames = snap.backingFramesRecorded,
            backingEnabled = session.backingEnabled,
            backingGain = session.backingGain,
            backingSaveError = backingSaveError,
            takes = takes.filter { !it.deleted }.map { t ->
                val e = t.entity
                TakeUi(
                    id = e.id, number = e.number, name = e.name, createdAt = e.createdAt, notes = e.notes,
                    startFrame = e.startFrame, frameCount = e.frameCount, gain = e.gain, enabled = e.enabled,
                    kind = e.kind, saved = t.saved, saveError = t.saveError, missingAudio = t.missing,
                    outsideSelection = LoopMath.isOutsideSelection(e.startFrame, e.frameCount, a, b),
                )
            },
            canUndo = undo.isNotEmpty() && !mixLocked(),
            canRedo = redo.isNotEmpty() && !mixLocked(),
            inputLevel = if (inputOpen) snap.inputPeak else 0f,
            outputLevel = snap.outputPeak,
            route = route,
            inputOpen = inputOpen,
            outputOpen = outputOpen,
            autoLatencyMs = autoLatencyMs,
            autoLatencyReported = autoLatencyReported,
            offsetMs = prefs.offsetMs(key),
            offsetRouteLabel = key.split("|").joinToString(" → ") { k ->
                runCatching { DeviceKind.valueOf(k).label }.getOrDefault(k)
            },
            echoStatus = if (inputOpen) echoStatus else EchoStatus.Off,
            echoSupported = echoSupported,
            echoRequested = prefs.echoCancellation,
            inputOptions = inputOptions,
            selectedInputId = prefs.inputDeviceId,
            pendingSaves = pendingSaves,
            saveFailed = saveFailed || backingSaveError != null || takes.any { it.saveError != null },
            banner = banner,
            calibrating = calibrating,
            calibrationText = calibrationText,
            messages = messages.toList(),
        )
    }
}
