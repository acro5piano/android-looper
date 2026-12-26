package app.guitarlooper.audio

/** Describes the devices a stream is actually using. */
data class RouteInfo(
    val outputName: String,
    val inputName: String,
    val outputKind: DeviceKind,
    val inputKind: DeviceKind,
) {
    /** Recording offsets are stored per output/input pairing. */
    val key: String get() = "${outputKind.name}|${inputKind.name}"

    companion object {
        val UNKNOWN = RouteInfo("Unknown output", "Unknown input", DeviceKind.Unknown, DeviceKind.Unknown)
    }
}

enum class DeviceKind(val label: String) {
    BuiltInSpeaker("Built-in speaker"),
    BuiltInEarpiece("Earpiece"),
    BuiltInMic("Built-in mic"),
    UsbHeadset("USB headset"),
    UsbDevice("USB audio"),
    WiredHeadset("Wired headset"),
    Bluetooth("Bluetooth"),
    Other("Other device"),
    Unknown("Unknown"),
}

data class InputOption(val deviceId: Int, val label: String, val kind: DeviceKind)

interface RouteResolver {
    fun resolve(outputDeviceId: Int, inputDeviceId: Int): RouteInfo
    fun inputs(): List<InputOption>
    /** Id of the built-in microphone, preferred so USB-C headphones can be used with the phone's mic. */
    fun builtInMicId(): Int
}

enum class EchoStatus(val label: String) {
    Off("Off"),
    Active("On (system echo canceller)"),
    Unavailable("Not available on this capture path"),
}

interface EchoCanceller {
    fun isSupported(): Boolean
    fun attach(sessionId: Int, enable: Boolean): EchoStatus
    fun release()
}

interface AudioFocus {
    fun request(onLoss: () -> Unit): Boolean
    fun abandon()
}

interface AudioPreferences {
    fun offsetMs(routeKey: String): Int
    fun setOffsetMs(routeKey: String, ms: Int)
    var echoCancellation: Boolean
    /** 0 = automatic (built-in mic when available). */
    var inputDeviceId: Int
}
