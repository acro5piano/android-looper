package app.looper.session

import app.looper.audio.EchoStatus
import app.looper.audio.InputOption
import app.looper.audio.RouteInfo

enum class TransportStatus(val label: String) {
    Loading("Loading"),
    Ready("Ready"),
    RecordingBacking("Recording"),
    Playing("Playing"),
    Armed("Armed"),
    Overdubbing("Overdubbing"),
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
    val countdownMs: Long? = null,
    /** Pass being recorded (1-based) while overdubbing, else 0. */
    val overdubPass: Int = 0,
    /** Position in the song (1-based) when layers span several passes of the loop. */
    val songPass: Int = 1,
    val songPasses: Int = 1,
    val recordedBackingFrames: Long = 0,
    val backingName: String = "Layer 1",
    val backingEnabled: Boolean = true,
    val backingGain: Float = 1f,
    val backingSaveError: String? = null,
    val takes: List<TakeUi> = emptyList(),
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
        get() = status == TransportStatus.Armed || status == TransportStatus.Overdubbing ||
            status == TransportStatus.RecordingBacking || preparingMic

    val keepScreenOn: Boolean
        get() = playing || status == TransportStatus.Armed || status == TransportStatus.Overdubbing ||
            status == TransportStatus.RecordingBacking

    val isCapturing: Boolean
        get() = status == TransportStatus.Armed || status == TransportStatus.Overdubbing || preparingMic

}
