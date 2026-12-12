package com.jinof.apm

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject
import org.json.JSONArray

data class ApiProfile(val id: String, val name: String, val config: InferenceConfig)
data class ApiProfiles(
    val profiles: List<ApiProfile>,
    val activeProfileId: String,
    val modelCatalogs: Map<String, List<String>> = emptyMap(),
) {
    fun modelsFor(config: InferenceConfig): List<String> = modelCatalogs[catalogKey(config)].orEmpty()

    val active: ApiProfile get() = profiles.single { it.id == activeProfileId }
    companion object {
        internal fun catalogKey(config: InferenceConfig): String {
            val scope = JSONArray(listOf(config.versionedBase, config.protocol.id, config.apiKey.trim()))
            return Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(scope.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }

        internal fun catalogKeys(profile: ApiProfile): Set<String> = with(profile.config) {
            setOf(catalogKey(this), catalogKey(forWifi(wifiSsid)))
        }

        fun single(config: InferenceConfig = InferenceConfig()) = ApiProfiles(
            listOf(ApiProfile("default", "默认配置", config)), "default",
        )
    }
}

/** Profiles, active selection and credentials remain in one encrypted atomic file. */
class SettingsStore(context: Context) {
    private val app = context.applicationContext
    private val preferences = context.getSharedPreferences("inference", Context.MODE_PRIVATE)
    private val file = File(context.noBackupFilesDir, "external-api.enc")
    private val wifiFile = File(context.noBackupFilesDir, "wifi-history.enc")

    // null means disabled. Wi-Fi history must never rewrite an API key or a profile draft.
    internal fun loadWifiHistory(): List<String>? = synchronized(LOCK) {
        if (!wifiFile.isFile) return@synchronized null
        val names = decrypt(wifiFile, WIFI_KEY_ALIAS).getJSONArray("names")
        (0 until names.length()).map { names.getString(it) }
    }

    internal fun saveWifiHistory(names: List<String>?) = synchronized(LOCK) {
        if (names == null) {
            AtomicFile(wifiFile).delete()
            check(!wifiFile.exists())
        } else {
            encrypt(wifiFile, WIFI_KEY_ALIAS, JSONObject().put("names", JSONArray(names)))
        }
    }

    fun load(): InferenceConfig = loadProfiles().active.config

    // A live read at submission is independent of the last preview shown in settings.
    internal fun forRequest(config: InferenceConfig = load()): InferenceConfig {
        if (!config.hasWifiRule) return config
        return EndpointPolicy.validateAddress(config).forWifi(app.readWifi().ssid)
    }

    fun loadProfiles(): ApiProfiles = readProfiles(forUpdate = false)

    private fun readProfiles(forUpdate: Boolean): ApiProfiles = synchronized(LOCK) {
        if (file.isFile) return@synchronized runCatching {
            val value = decrypt(file, KEY_ALIAS)
            if (!value.has("profiles")) {
                // Read old encrypted settings without rewriting them on application startup.
                ApiProfiles.single(configFromJson(value))
            } else {
                require(value.getInt("version") == 2)
                val array = value.getJSONArray("profiles")
                val profiles = (0 until array.length()).map { index ->
                    val entry = array.getJSONObject(index)
                    ApiProfile(entry.getString("id"), entry.getString("name"), configFromJson(entry))
                }
                require(profiles.isNotEmpty() && profiles.all { it.id.isNotBlank() && it.name.isNotBlank() })
                require(profiles.map { it.id }.distinct().size == profiles.size)
                val catalogs = value.optJSONObject("modelCatalogs") ?: JSONObject()
                val lists = buildMap {
                    for (key in catalogs.keys()) {
                        val ids = catalogs.optJSONArray(key) ?: continue
                        put(key, (0 until ids.length()).mapNotNull { ids.opt(it) as? String })
                    }
                }
                ApiProfiles(profiles, value.getString("activeProfileId"), lists).also { it.active }
            }
        }.getOrElse {
            if (forUpdate) error("无法读取已有的加密 API 设置")
            ApiProfiles.single()
        }
        val explicitlySaved = preferences.contains("endpoint") || preferences.contains("model") || preferences.contains("updated_at")
        if (!explicitlySaved) return@synchronized ApiProfiles.single()
        val legacy = ApiProfiles.single(InferenceConfig(
            endpoint = migratedEndpoint(preferences.getString("endpoint", "").orEmpty()),
            modelName = preferences.getString("model", "").orEmpty(),
            allowRemote = preferences.getBoolean("allow_remote", false),
            protocol = ApiProtocol.CHAT,
        ))
        runCatching { persist(legacy, clearLegacy = true) }.getOrElse { ApiProfiles.single() }
    }

    private inline fun update(clearLegacy: Boolean = false, change: ApiProfiles.() -> ApiProfiles): ApiProfiles = synchronized(LOCK) {
        val before = readProfiles(forUpdate = true)
        val next = before.change()
        if (next === before) before else persist(next, clearLegacy)
    }

    fun save(candidate: InferenceConfig) = update(clearLegacy = true) { withProfile(active.id, active.name, candidate) }.active.config

    fun saveProfile(id: String, name: String, candidate: InferenceConfig) = update(clearLegacy = true) { withProfile(id, name, candidate) }

    private fun ApiProfiles.withProfile(id: String, name: String, candidate: InferenceConfig): ApiProfiles {
        require(id.isNotBlank())
        require(candidate.mergeCount in 1..8) { "合并张数需为 1 至 8" }
        require(candidate.concurrency in 1..8) { "并发度需为 1 至 8" }
        val label = name.trim()
        require(label.isNotEmpty() && label.length <= 60) { "配置名称需为 1 至 60 个字符" }
        val normalized = candidate.copy(endpoint = candidate.endpoint.trim().trimEnd('/'), modelName = candidate.modelName.trim(), apiKey = candidate.apiKey.trim())
        val saved = when {
            normalized.allowRemote -> EndpointPolicy.validate(normalized)
            normalized.hasWifiRule -> EndpointPolicy.validateAddress(normalized)
            else -> normalized
        }
        val profile = ApiProfile(id, label, saved)
        val next = if (profiles.any { it.id == id }) profiles.map { if (it.id == id) profile else it }
            else profiles + profile
        return copy(profiles = next)
    }

    fun saveModelCatalog(config: InferenceConfig, ids: List<String>) = update {
        copy(modelCatalogs = modelCatalogs + (ApiProfiles.catalogKey(config) to ids))
    }

    fun activateProfile(id: String) = update {
        require(profiles.any { it.id == id }) { "配置不存在" }
        if (activeProfileId == id) this else copy(activeProfileId = id)
    }

    fun deleteProfile(id: String) = update {
        require(id != activeProfileId) { "请先切换到其他配置，再删除当前配置" }
        val removed = requireNotNull(profiles.singleOrNull { it.id == id }) { "配置不存在" }
        val remaining = profiles - removed
        val unused = ApiProfiles.catalogKeys(removed) - remaining.flatMap { ApiProfiles.catalogKeys(it) }.toSet()
        copy(profiles = remaining, modelCatalogs = modelCatalogs - unused)
    }

    private fun configFromJson(value: JSONObject) = InferenceConfig(
        value.getString("endpoint"), value.getString("model"), value.getBoolean("consent"), value.getString("key"),
        (value.opt("concurrency") as? Int)?.takeIf { it in 1..8 } ?: 8,
        (value.opt("mergeCount") as? Int)?.takeIf { it in 1..8 } ?: 1,
        ApiProtocol.entries.single { it.id == value.optString("protocol", ApiProtocol.CHAT.id) },
        wifiSsid = value.opt("wifiSsid") as? String ?: "",
        lanEndpoint = value.opt("lanEndpoint") as? String ?: "",
    )

    private fun persist(state: ApiProfiles, clearLegacy: Boolean): ApiProfiles {
        val entries = state.profiles.map { p -> JSONObject().put("id", p.id).put("name", p.name)
            .put("endpoint", p.config.endpoint).put("model", p.config.modelName)
            .put("wifiSsid", p.config.wifiSsid).put("lanEndpoint", p.config.lanEndpoint)
            .put("protocol", p.config.protocol.id).put("consent", p.config.allowRemote).put("key", p.config.apiKey).put("concurrency", p.config.concurrency).put("mergeCount", p.config.mergeCount) }
        val value = JSONObject().put("version", 2).put("activeProfileId", state.activeProfileId)
            .put("profiles", JSONArray(entries)).put("modelCatalogs", JSONObject(state.modelCatalogs.mapValues { JSONArray(it.value) }))
        encrypt(file, KEY_ALIAS, value)
        // Do not remove the legacy copy until the encrypted file is durable.
        if (clearLegacy && preferences.all.isNotEmpty()) preferences.edit().clear().commit()
        return state
    }

    private fun decrypt(source: File, alias: String): JSONObject {
        val wrapper = JSONObject(source.readText())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(alias), GCMParameterSpec(128, Base64.decode(wrapper.getString("iv"), Base64.NO_WRAP)))
        return JSONObject(String(cipher.doFinal(Base64.decode(wrapper.getString("data"), Base64.NO_WRAP)), Charsets.UTF_8))
    }

    private fun encrypt(target: File, alias: String, value: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(alias)) }
        val wrapper = JSONObject().put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(cipher.doFinal(value.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
        val atomic = AtomicFile(target)
        val stream = atomic.startWrite()
        try { stream.write(wrapper.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) }
        catch (error: Exception) { atomic.failWrite(stream); throw error }
    }

    private fun key(alias: String): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    companion object {
        private val LOCK = Any()
        private const val KEY_ALIAS = "apm-external-api-v1"
        private const val WIFI_KEY_ALIAS = "apm-wifi-history-v1"
        internal fun migratedEndpoint(endpoint: String): String = runCatching {
            val uri = URI(endpoint.trim())
            require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null)
            val oldPath = uri.path.orEmpty().trimEnd('/')
            val path = if (oldPath.endsWith("/v1")) oldPath else "$oldPath/v1"
            URI(uri.scheme, null, uri.host, uri.port, path, null, null).toString()
        }.getOrDefault("")
    }
}
