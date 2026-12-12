package com.jinof.apm

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class WifiSource(val label: String) {
    CURRENT("当前连接"), RECENT("最近连接"), PROFILE("API 已配置"),
}

internal fun wifiChoices(current: String?, recent: List<String>, profiles: ApiProfiles): Map<String, WifiSource> =
    buildMap {
        if (!current.isNullOrBlank()) put(current, WifiSource.CURRENT)
        for (name in recent) if (name.isNotBlank()) putIfAbsent(name, WifiSource.RECENT)
        for (profile in profiles.profiles) {
            val name = profile.config.wifiSsid
            if (name.isNotBlank()) putIfAbsent(name, WifiSource.PROFILE)
        }
    }

internal fun recentWifiNames(current: String, previous: List<String>): List<String> =
    (listOf(current) + previous).distinct().take(20)

/** Only a user-enabled history receives live connection events. It never supplies a request route. */
internal class WifiHistory(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val writes = Mutex()
    var names by mutableStateOf<List<String>?>(null)
        private set
    val enabled get() = names != null
    var changing by mutableStateOf(true)
        private set
    var error by mutableStateOf("")
        private set

    init {
        viewModelScope.launch {
            try {
                names = withContext(Dispatchers.IO) { store.loadWifiHistory() }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "无法读取 Wi-Fi 记录"
            } finally { changing = false }
        }
    }

    fun setEnabled(value: Boolean, current: String?) {
        if (changing || enabled == value) return
        changing = true
        update(toggle = true) { if (value) listOfNotNull(current) else null }
    }

    fun connected(name: String) {
        if (!enabled || changing || name.isBlank()) return
        update(toggle = false) { old -> old?.let { recentWifiNames(name, it) } }
    }

    private fun update(toggle: Boolean, change: (List<String>?) -> List<String>?) {
        viewModelScope.launch {
            try {
                writes.withLock {
                    val next = change(names)
                    if (next == names) return@withLock
                    withContext(Dispatchers.IO) { store.saveWifiHistory(next) }
                    names = next
                    error = ""
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "无法更新 Wi-Fi 记录，请重试"
            } finally { if (toggle) changing = false }
        }
    }
}
