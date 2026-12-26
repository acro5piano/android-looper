package app.guitarlooper.session

import app.guitarlooper.audio.AudioFocus
import app.guitarlooper.audio.AudioPreferences
import app.guitarlooper.audio.DeviceKind
import app.guitarlooper.audio.EchoCanceller
import app.guitarlooper.audio.EchoStatus
import app.guitarlooper.audio.InputOption
import app.guitarlooper.audio.RouteInfo
import app.guitarlooper.audio.RouteResolver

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
