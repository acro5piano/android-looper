package app.guitarlooper

import android.app.Application
import android.content.Context
import app.guitarlooper.audio.AndroidRouteResolver
import app.guitarlooper.audio.SharedPrefsAudioPreferences
import app.guitarlooper.data.AppDatabase
import app.guitarlooper.data.AudioFileStore
import app.guitarlooper.data.SessionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class AppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val files = AudioFileStore(File(context.filesDir, "audio"))
    val repository = SessionRepository(AppDatabase.open(context), files)
    val prefs = SharedPrefsAudioPreferences(context)
    val routes = AndroidRouteResolver(context)

    /** Completes once interrupted writes from a previous run have been reconciled. */
    val ready: Job = appScope.launch(Dispatchers.IO) {
        runCatching { repository.reconcile() }
    }
}

class LooperApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
