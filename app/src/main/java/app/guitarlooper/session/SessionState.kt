package app.guitarlooper.session

import app.guitarlooper.audio.CaptureMode
import app.guitarlooper.audio.EchoStatus
import app.guitarlooper.audio.InputOption
import app.guitarlooper.audio.RouteInfo
import app.guitarlooper.data.TakeKind

enum class TransportStatus(val label: String) {
    Loading("Loading"),
    Ready("Ready"),
    RecordingBacking("Recording Backing"),
    Playing("Playing"),
    Armed("Armed"),
    RecordingTake("Recording Take"),
    Stopped("Stopped"),
    Saving("Saving"),
}

data class TakeUi(
    val id: String,
    val number: Int,
    val name: String,
    val createdAt: Long,
    val notes: String,
    val startFrame: Long,
    val frameCount: Long,
    val gain: Float,
    val enabled: Boolean,
    val kind: TakeKind,
    val saved: Boolean,
    val saveError: String?,
    val missingAudio: Boolean,
    val outsideSelection: Boolean,
)

enum class MessageAction(val label: String) {
    OpenAppSettings("Settings"),
    RetrySave("Retry"),
    RecordBackingAgain("Try again"),
}

data class UiMessage(val id: Long, val text: String, val action: MessageAction? = null)

// waveform is compared by reference (array identity), which is what recomposition needs.
data class SessionUiState(
    val sessionId: String,
    val loading: Boolean = true,
    val title: String = "",
    val notes: String = "",
    val practiceDate: Long = 0,
    val sampleRate: Int = 48000,
    val hasBacking: Boolean = false,
    val timelineFrames: Long = 0,
    val waveform: FloatArray? = null,
    val loopStart: Long = 0,
    val loopEnd: Long = 0,
    val playhead: Long = 0,
    val playing: Boolean = false,
    val status: TransportStatus = TransportStatus.Loading,
    val preparingMic: Boolean = false,
    val captureMode: CaptureMode? = null,
    val countdownMs: Long? = null,
    val recordedBackingFrames: Long = 0,
    val backingEnabled: Boolean = true,
    val backingGain: Float = 1f,
    val backingSaveError: String? = null,
    val takes: List<TakeUi> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val inputLevel: Float = 0f,
    val outputLevel: Float = 0f,
    val route: RouteInfo = RouteInfo.UNKNOWN,
    val inputOpen: Boolean = false,
    val outputOpen: Boolean = false,
    val autoLatencyMs: Double? = null,
    val autoLatencyReported: Boolean = false,
    val offsetMs: Int = 0,
    val offsetRouteLabel: String = "",
    val echoStatus: EchoStatus = EchoStatus.Off,
    val echoSupported: Boolean = false,
    val echoRequested: Boolean = false,
    val inputOptions: List<InputOption> = emptyList(),
    val selectedInputId: Int = 0,
    val pendingSaves: Int = 0,
    val saveFailed: Boolean = false,
    val banner: String? = null,
    val calibrating: Boolean = false,
    val calibrationText: String? = null,
    val messages: List<UiMessage> = emptyList(),
) {
    /** Markers and seeking are locked while armed or recording. */
    val markersLocked: Boolean
        get() = status == TransportStatus.Armed || status == TransportStatus.RecordingTake ||
            status == TransportStatus.RecordingBacking || preparingMic

    val keepScreenOn: Boolean
        get() = playing || status == TransportStatus.Armed || status == TransportStatus.RecordingTake ||
            status == TransportStatus.RecordingBacking

    val isCapturing: Boolean
        get() = status == TransportStatus.Armed || status == TransportStatus.RecordingTake || preparingMic

}
