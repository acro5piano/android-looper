package app.guitarlooper.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler

class AndroidRouteResolver(context: Context) : RouteResolver {
    private val am = context.getSystemService(AudioManager::class.java)

    override fun resolve(outputDeviceId: Int, inputDeviceId: Int): RouteInfo {
        val out = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == outputDeviceId }
        val inp = am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == inputDeviceId }
        val outKind = out?.let { kindOf(it) } ?: DeviceKind.Unknown
        val inKind = inp?.let { kindOf(it) } ?: if (inputDeviceId == 0) DeviceKind.BuiltInMic else DeviceKind.Unknown
        return RouteInfo(
            outputName = out?.let { label(it) } ?: if (outputDeviceId == 0) "Not open" else "Unknown output",
            inputName = inp?.let { label(it) } ?: if (inputDeviceId == 0) "Not recording" else "Unknown input",
            outputKind = outKind,
            inputKind = inKind,
        )
    }

    override fun inputs(): List<InputOption> =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { it.isSource }
            .distinctBy { it.id }
            .map { InputOption(it.id, label(it), kindOf(it)) }

    override fun builtInMicId(): Int =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }?.id ?: 0

    private fun label(d: AudioDeviceInfo): String {
        val kind = kindOf(d).label
        val name = d.productName?.toString().orEmpty()
        val address = if (d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC && d.address.isNotBlank()) " (${d.address})" else ""
        return if (name.isBlank() || d.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
            d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
        ) {
            kind + address
        } else {
            "$kind · $name"
        }
    }

    private fun kindOf(d: AudioDeviceInfo): DeviceKind = when (d.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> DeviceKind.BuiltInSpeaker
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> DeviceKind.BuiltInEarpiece
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> DeviceKind.BuiltInMic
        AudioDeviceInfo.TYPE_USB_HEADSET -> DeviceKind.UsbHeadset
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> DeviceKind.UsbDevice
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> DeviceKind.WiredHeadset
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST,
        -> DeviceKind.Bluetooth
        else -> DeviceKind.Other
    }
}

class AndroidEchoCanceller : EchoCanceller {
    private var effect: AcousticEchoCanceler? = null

    override fun isSupported(): Boolean = AcousticEchoCanceler.isAvailable()

    override fun attach(sessionId: Int, enable: Boolean): EchoStatus {
        release()
        if (!enable) return EchoStatus.Off
        if (sessionId <= 0 || !AcousticEchoCanceler.isAvailable()) return EchoStatus.Unavailable
        val aec = runCatching { AcousticEchoCanceler.create(sessionId) }.getOrNull() ?: return EchoStatus.Unavailable
        val ok = runCatching { aec.setEnabled(true) == android.media.audiofx.AudioEffect.SUCCESS && aec.enabled }
            .getOrDefault(false)
        if (!ok) {
            aec.release()
            return EchoStatus.Unavailable
        }
        effect = aec
        return EchoStatus.Active
    }

    override fun release() {
        effect?.release()
        effect = null
    }
}

class AndroidAudioFocus(context: Context) : AudioFocus {
    private val am = context.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null
    private var onLoss: (() -> Unit)? = null

    override fun request(onLoss: () -> Unit): Boolean {
        this.onLoss = onLoss
        if (request != null) return true
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
                ) {
                    this.onLoss?.invoke()
                }
            }
            .build()
        val granted = am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) request = req
        return granted
    }

    override fun abandon() {
        request?.let { am.abandonAudioFocusRequest(it) }
        request = null
    }
}

class SharedPrefsAudioPreferences(context: Context) : AudioPreferences {
    private val prefs = context.getSharedPreferences("audio_settings", Context.MODE_PRIVATE)

    override fun offsetMs(routeKey: String): Int = prefs.getInt("offset_$routeKey", 0)
    override fun setOffsetMs(routeKey: String, ms: Int) {
        prefs.edit().putInt("offset_$routeKey", ms).apply()
    }

    override var echoCancellation: Boolean
        get() = prefs.getBoolean("echo_cancellation", false)
        set(value) = prefs.edit().putBoolean("echo_cancellation", value).apply()

    override var inputDeviceId: Int
        get() = prefs.getInt("input_device", 0)
        set(value) = prefs.edit().putInt("input_device", value).apply()
}
