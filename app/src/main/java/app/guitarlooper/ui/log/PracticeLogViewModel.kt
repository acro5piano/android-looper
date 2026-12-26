package app.guitarlooper.ui.log

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.guitarlooper.AppContainer
import app.guitarlooper.data.SessionSummary
import app.guitarlooper.domain.LoopMath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PracticeLogViewModel(private val container: AppContainer) : ViewModel() {
    private val repo = container.repository
    val query = MutableStateFlow("")
    private val error = MutableStateFlow<String?>(null)

    val sessions: StateFlow<List<SessionSummary>?> =
        combine(repo.observeSummaries(), query) { list, q -> filter(list, q) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val errors: StateFlow<String?> = error

    fun setQuery(q: String) {
        query.value = q
    }

    fun rename(id: String, title: String) = launchSafely("Couldn't rename the session.") {
        repo.rename(id, title.trim().ifBlank { "Untitled practice" }, System.currentTimeMillis())
    }

    fun delete(id: String) = launchSafely("Couldn't delete the session.") {
        container.ready.join()
        repo.deleteSession(id)
    }

    fun practiceAgain(id: String, onCreated: (String) -> Unit) = launchSafely("Couldn't create a new entry.") {
        val now = System.currentTimeMillis()
        repo.practiceAgain(id, now, LoopMath.defaultTitle(now))?.let(onCreated)
    }

    fun clearError() {
        error.value = null
    }

    private fun launchSafely(failure: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { block() }.onFailure { error.value = failure }
        }
    }

    companion object {
        fun filter(list: List<SessionSummary>, q: String): List<SessionSummary> {
            val terms = q.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (terms.isEmpty()) return list
            return list.filter { s -> terms.all { s.searchText.contains(it, ignoreCase = true) } }
        }

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { PracticeLogViewModel(container) }
        }
    }
}
