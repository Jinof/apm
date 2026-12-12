package com.jinof.apm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.*

/** Draft credentials survive rotation only in memory, never in saved instance state. */
class ApiSettingsEditor : ViewModel() {
    var profiles by mutableStateOf(ApiProfiles.single())
        private set
    var draft by mutableStateOf(profiles.active)
        private set
    var editing by mutableStateOf(false)
        private set
    var apiTesting by mutableStateOf(false)
        private set
    var apiTestStatus by mutableStateOf("")
        private set
    var fetchingModels by mutableStateOf(false)
        private set
    var catalogStatus by mutableStateOf("")
        private set
    var modelPickerKey by mutableStateOf<String?>(null)
    var wifiPickerOpen by mutableStateOf(false)
    val busy get() = apiTesting || fetchingModels
    private var initialized = false
    val dirty get() = profiles.profiles.find { it.id == draft.id } != draft

    fun initialize(store: SettingsStore) {
        if (!initialized) {
            profiles = store.loadProfiles()
            draft = profiles.active
            initialized = true
        }
    }
    fun rename(name: String) { select(draft.copy(name = name)) }
    fun edit(config: InferenceConfig) { select(draft.copy(config = config)) }
    private fun select(profile: ApiProfile) {
        draft = profile
        apiTestStatus = ""
        catalogStatus = ""
        modelPickerKey = null
        wifiPickerOpen = false
    }
    fun open(profile: ApiProfile) { select(profile); editing = true }
    fun add() { open(ApiProfile(UUID.randomUUID().toString(), "新配置", InferenceConfig())) }
    fun closeEditor() { select(profiles.active); editing = false }
    fun save(store: SettingsStore) {
        profiles = store.saveProfile(draft.id, draft.name, draft.config)
        draft = profiles.profiles.single { it.id == draft.id }
        editing = false
    }
    fun activate(store: SettingsStore, id: String) {
        profiles = store.activateProfile(id)
        select(profiles.active)
    }
    fun delete(store: SettingsStore, id: String) {
        profiles = store.deleteProfile(id)
        closeEditor()
    }
    fun fetchModels(store: SettingsStore) {
        if (busy) return
        fetchingModels = true
        catalogStatus = ""
        viewModelScope.launch {
            try {
                val candidate = store.forRequest(draft.config.copy(apiKey = draft.config.apiKey.trim()))
                val refreshed = withContext(Dispatchers.IO) {
                    val ids = ExternalApiClient.fetchModels(candidate)
                    store.saveModelCatalog(candidate, ids)
                }
                profiles = refreshed
                catalogStatus = candidate.routeLabel() + "已保存 ${refreshed.modelsFor(candidate).size} 个模型"
                modelPickerKey = ApiProfiles.catalogKey(candidate)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                catalogStatus = when (error) {
                    is IllegalArgumentException, is IllegalStateException -> error.message ?: "获取失败"
                    else -> "无法保存模型列表"
                }
            } finally { fetchingModels = false }
        }
    }

    fun testConnection(store: SettingsStore) {
        if (busy) return
        apiTesting = true
        apiTestStatus = ""
        viewModelScope.launch {
            try {
                val candidate = store.forRequest(draft.config)
                apiTestStatus = candidate.routeLabel() + withContext(Dispatchers.IO) { ApiConnectionTest.run(candidate) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                apiTestStatus = "测试失败：${error.message ?: "无法连接 API"}"
            } finally { apiTesting = false }
        }
    }

    private fun InferenceConfig.routeLabel() = when {
        !hasWifiRule -> ""
        endpoint == lanEndpoint -> "内网 · "
        else -> "Base URL · "
    }
}
