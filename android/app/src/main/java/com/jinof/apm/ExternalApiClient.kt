package com.jinof.apm

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import org.json.JSONObject

internal class ApiRequestException(
    val status: Int,
    val contextOverflow: Boolean,
) : IllegalStateException(when {
    status == 401 || status == 403 -> "API 鉴权失败，请检查密钥和服务权限"
    status == 429 -> "API 请求过于频繁，请稍后重试"
    contextOverflow -> "API 上下文容量不足，请调整模型或请求"
    else -> "API 请求失败（HTTP $status）"
})

/** Inference always validates consent and model before any photo is read. */
internal class ExternalApiClient(candidateConfig: InferenceConfig, readTimeoutMillis: Int = 180_000) : java.io.Closeable {
    val config = EndpointPolicy.validate(candidateConfig)
    private val http = ProviderHttp(config, readTimeoutMillis)
    override fun close() = http.close()

    fun complete(body: JSONObject): JSONObject {
        val url = when (config.protocol) {
            ApiProtocol.CHAT -> "${config.endpoint}/chat/completions"
            ApiProtocol.RESPONSES -> "${config.versionedBase}/responses"
            ApiProtocol.MESSAGES -> "${config.versionedBase}/messages"
        }
        return ProviderPayload.result(config.protocol, http.request(url, body))
    }

    companion object {
        internal const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

        fun fetchModels(candidate: InferenceConfig): List<String> {
            val config = EndpointPolicy.validateAddress(candidate.copy(apiKey = candidate.apiKey.trim()))
            val endpoint = "${config.versionedBase}/models"
            val ids = linkedSetOf<String>()
            ProviderHttp(config, 30_000).use { http ->
                val cursors = mutableSetOf<String>()
                var url = endpoint
                while (true) {
                    val response = http.request(url)
                    val data = response.optJSONArray("data") ?: error("API 的模型列表格式无效")
                    for (i in 0 until data.length()) {
                        val id = data.optJSONObject(i)?.opt("id") as? String
                        if (!id.isNullOrBlank()) ids.add(id.trim())
                    }
                    if (config.protocol != ApiProtocol.MESSAGES || !response.optBoolean("has_more")) break
                    val cursor = response.opt("last_id") as? String
                    check(!cursor.isNullOrBlank() && cursors.add(cursor)) { "API 的模型列表分页无效" }
                    url = "$endpoint?after_id=" + java.net.URLEncoder.encode(cursor, "UTF-8")
                }
            }
            check(ids.isNotEmpty()) { "API 未返回可选模型" }
            return ids.toList()
        }
    }
}

private class ProviderHttp(private val config: InferenceConfig, private val readTimeoutMillis: Int) : java.io.Closeable {
    private val local = EndpointPolicy.isLocalNetwork(config)
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
    private val connections = java.util.concurrent.ConcurrentHashMap.newKeySet<HttpURLConnection>()
    init { require(readTimeoutMillis in 1..180_000) }

    override fun close() {
        closed.set(true)
        connections.forEach { it.disconnect() }
    }

    fun request(address: String, body: JSONObject? = null): JSONObject {
        if (closed.get() || Thread.currentThread().isInterrupted) throw InterruptedException()
        val url = URL(address)
        val connection = (if (local) {
            url.openConnection(Proxy.NO_PROXY)
        } else {
            url.openConnection()
        }) as HttpURLConnection
        connections.add(connection)
        try {
            if (closed.get() || Thread.currentThread().isInterrupted) throw InterruptedException()
            connection.requestMethod = if (body == null) "GET" else "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = readTimeoutMillis
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            if (config.protocol == ApiProtocol.MESSAGES) {
                connection.setRequestProperty("anthropic-version", "2023-06-01")
                if (config.apiKey.isNotEmpty()) connection.setRequestProperty("x-api-key", config.apiKey)
            } else if (config.apiKey.isNotEmpty()) {
                connection.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= ExternalApiClient.MAX_RESPONSE_BYTES) { "API 响应过大" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            } ?: byteArrayOf()
            val response = runCatching { ProviderPayload.parseObject(String(bytes, Charsets.UTF_8)) }.getOrNull()
            if (status !in 200..299) {
                val error = response?.optJSONObject("error")
                val overflow = error?.let {
                    val code = it.optString("code")
                    code in setOf("context_length_exceeded", "context_window_exceeded", "context_limit_exceeded") ||
                        VlmInferencePolicy.isContextOverflow(it.optString("message"))
                } ?: false
                throw ApiRequestException(status, overflow)
            }
            check(response != null) { "API 返回了无效的 JSON 响应" }
            check(response.isNull("error")) { "API 返回错误，未生成结果" }
            return response
        } catch (error: InterruptedException) {
            throw error
        } catch (error: IllegalStateException) {
            throw error
        } catch (_: java.net.SocketTimeoutException) {
            throw IllegalStateException("API 请求超时，请稍后重试")
        } catch (_: Exception) {
            if (closed.get() || Thread.currentThread().isInterrupted) throw InterruptedException()
            throw IllegalStateException("无法连接 API，请检查网络和设置")
        } finally {
            connections.remove(connection)
            connection.disconnect()
        }
    }
}
