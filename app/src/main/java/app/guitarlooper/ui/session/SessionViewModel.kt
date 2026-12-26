package app.guitarlooper.ui.session

import android.app.Application
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.guitarlooper.AppContainer
import app.guitarlooper.audio.AndroidAudioFocus
import app.guitarlooper.audio.AndroidEchoCanceller
import app.guitarlooper.audio.AudioEngine
import app.guitarlooper.audio.LatencyCalibrator
import app.guitarlooper.session.SessionController
import app.guitarlooper.session.SessionUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class SessionViewModel(app: Application, private val container: AppContainer, sessionId: String) : ViewModel() {
    // Outlives the ViewModel long enough to finish saving after the screen closes.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioManager = app.getSystemService(AudioManager::class.java)

    val controller = SessionController(
        sessionId = sessionId,
        engine = AudioEngine(),
        repo = container.repository,
        prefs = container.prefs,
        routes = container.routes,
        echo = AndroidEchoCanceller(),
        focus = AndroidAudioFocus(app),
        scope = scope,
        io = Dispatchers.IO,
        calibrator = LatencyCalibrator(
            createEngine = { AudioEngine() },
            advance = { _, ms -> delay(ms) },
            workDir = app.cacheDir,
            streams = Dispatchers.IO.limitedParallelism(1),
        ),
    )

    val state: StateFlow<SessionUiState> = controller.state

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = controller.onRoutesChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = controller.onRoutesChanged()
    }

    private val startJob = scope.launch {
        container.ready.join()
        controller.start()
    }

    init {
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
    }

    override fun onCleared() {
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        container.appScope.launch {
            startJob.join()
            controller.close()
            scope.cancel()
        }
    }

    companion object {
        fun factory(app: Application, container: AppContainer, id: String): ViewModelProvider.Factory =
            viewModelFactory { initializer { SessionViewModel(app, container, id) } }
    }
}
