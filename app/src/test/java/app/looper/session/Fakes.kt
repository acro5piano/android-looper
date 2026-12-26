package app.looper.session

import app.looper.audio.AudioFocus
import app.looper.audio.AudioPreferences
import app.looper.audio.DeviceKind
import app.looper.audio.EchoCanceller
import app.looper.audio.EchoStatus
import app.looper.audio.InputOption
import app.looper.audio.RouteInfo
import app.looper.audio.RouteResolver

class FakePrefs : AudioPreferences {
    val offsets = mutableMapOf<String, Int>()
    override fun offsetMs(routeKey: String): Int = offsets[routeKey] ?: 0
    override fun setOffsetMs(routeKey: String, ms: Int) {
        offsets[routeKey] = ms
    }
    override var echoCancellation: Boolean = false
    override var inputDeviceId: Int = 0
}

class FakeRoutes : RouteResolver {
    override fun resolve(outputDeviceId: Int, inputDeviceId: Int) =
        RouteInfo("Simulated speaker", "Simulated mic", DeviceKind.BuiltInSpeaker, DeviceKind.BuiltInMic)
    override fun inputs() = listOf(InputOption(2, "Built-in mic", DeviceKind.BuiltInMic))
    override fun builtInMicId() = 2
}

class FakeEcho : EchoCanceller {
    override fun isSupported() = false
    override fun attach(sessionId: Int, enable: Boolean) = if (enable) EchoStatus.Unavailable else EchoStatus.Off
    override fun release() = Unit
}

class FakeFocus : AudioFocus {
    var onLoss: (() -> Unit)? = null
    override fun request(onLoss: () -> Unit): Boolean {
        this.onLoss = onLoss
        return true
    }
    override fun abandon() = Unit
}
