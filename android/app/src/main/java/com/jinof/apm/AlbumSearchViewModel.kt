package com.jinof.apm

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class AlbumSearchState(
    val open: Boolean = false,
    val query: String = "",
    val agentEnabled: Boolean = false,
    val searching: Boolean = false,
    val result: PhotoSearchResults? = null,
    val error: String? = null,
)

/** One foreground search session survives rotation. Planning and SQLite reads run off the UI thread. */
internal class AlbumSearchViewModel(private val app: Application) : AndroidViewModel(app) {
    var state by mutableStateOf(AlbumSearchState())
        private set
    private var task: Job? = null
    private var catalogRevision = 0L

    fun setOpen(open: Boolean) {
        if (!open && state.searching) reset()
        state = state.copy(open = open)
    }

    fun changeQuery(value: String) {
        if (value.trim() == state.query.trim()) state = state.copy(query = value)
        else reset(query = value)
    }

    fun setAgentEnabled(enabled: Boolean) {
        if (enabled != state.agentEnabled) reset(agentEnabled = enabled)
    }

    private fun reset(query: String = state.query, agentEnabled: Boolean = state.agentEnabled) {
        task?.cancel()
        state = AlbumSearchState(open = state.open, query = query, agentEnabled = agentEnabled)
    }

    fun submit(query: String, available: Boolean, onSuccess: ((Int) -> Unit)? = null) {
        if (!available || query.isBlank()) return
        changeQuery(query)
        if (!state.searching) search(refresh = false, onSuccess = onSuccess)
    }

    fun catalogChanged(available: Boolean) {
        catalogRevision++
        if (!available) reset(query = "")
        else if (state.result != null && task?.isActive != true) search(refresh = true)
    }

    private fun search(refresh: Boolean, onSuccess: ((Int) -> Unit)? = null) {
        val current = state
        val query = current.query.trim()
        task?.cancel()
        if (!refresh) state = current.copy(searching = true, result = null, error = null)
        task = viewModelScope.launch {
            try {
                val plan = when {
                    refresh -> (current.result as? AgentSearchResult)?.plan
                    current.agentEnabled -> requestPlan(query)
                    else -> null
                }
                var revision: Long
                var result: PhotoSearchResults
                do {
                    revision = catalogRevision
                    result = withContext(Dispatchers.IO) {
                        ApmDatabase(app).use { db ->
                            if (plan == null) KeywordSearchResults(db.search(query))
                            else SearchAgent.execute(plan, DatabasePhotoSearchSkill(db))
                        }
                    }
                } while (revision != catalogRevision)
                state = state.copy(searching = false, result = result, error = null)
                onSuccess?.invoke(result.photos.size)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                val prefix = if (current.agentEnabled) "Agent 搜索失败" else "搜索失败"
                state = state.copy(searching = false, result = null, error = "$prefix：${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private suspend fun requestPlan(query: String): AgentSearchPlan = coroutineScope {
        val planner = withContext(Dispatchers.IO) { ApiSearchPlanner(SettingsStore(app).load()) }
        try {
            async(Dispatchers.IO) { SearchAgent.plan(query, planner) }.await()
        } finally {
            // Closing on cancellation disconnects the old HTTP request even if it is blocked reading.
            withContext(NonCancellable + Dispatchers.IO) { planner.close() }
        }
    }
}
