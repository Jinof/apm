package com.jinof.apm

import java.net.URI

object EndpointPolicy {
    const val DEFAULT_ENDPOINT = ""

    fun validate(config: InferenceConfig): InferenceConfig {
        require(config.mergeCount in 1..8) { "合并张数需为 1 至 8" }
        require(config.concurrency in 1..8) { "并发度需为 1 至 8" }
        val model = config.modelName.trim()
        require(model.isNotEmpty()) { "请填写 API 模型名称" }
        require(config.allowRemote) { "请允许将照片和搜索请求发送到此 API" }
        return validateAddress(config).copy(modelName = model)
    }

    fun validateAddress(config: InferenceConfig): InferenceConfig {
        val endpoint = config.endpoint.trim().trimEnd('/')
        val uri = try {
            URI(endpoint)
        } catch (error: Exception) {
            throw IllegalArgumentException("API 地址不是有效 URL")
        }
        require(uri.scheme?.lowercase() in setOf("http", "https")) {
            "API 地址必须使用 http 或 https"
        }
        require(!uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null &&
            uri.port in -1..65535 && uri.path.orEmpty().split('/').none { it == ".." || it == "." }) {
            "API 地址必须是无账号、查询参数和片段的绝对地址"
        }
        require(config.apiKey.length <= 4096 && config.apiKey.all { it.code in 33..126 }) { "API 密钥格式无效" }
        return config.copy(endpoint = endpoint)
    }

    fun isLocalNetwork(config: InferenceConfig): Boolean {
        val host = runCatching { URI(config.endpoint).host?.lowercase()?.removeSurrounding("[", "]") }
            .getOrNull() ?: return false
        if (host == "localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1" || host.endsWith(".local")) return true
        val ip = host.split('.').map { it.toIntOrNull() ?: return false }
        if (ip.size != 4 || ip.any { it !in 0..255 }) return false
        return when (ip[0]) {
            10, 127 -> true
            172 -> ip[1] in 16..31
            192 -> ip[1] == 168
            169 -> ip[1] == 254
            else -> false
        }
    }
}
