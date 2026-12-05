package com.jinof.apm

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Native request and reply formats for the same annotation or search contract. */
internal object ProviderPayload {
    fun request(
        protocol: ApiProtocol, model: String, prompt: String, schemaName: String, schema: JSONObject,
        image: String? = null, maxTokens: Int? = null,
    ): JSONObject {
        val body = JSONObject().put("model", model).put("stream", false)
        val content = JSONArray()
        val message = JSONObject().put("role", "user")
        when (protocol) {
            ApiProtocol.CHAT -> {
                if (image == null) message.put("content", prompt) else {
                    content.put(JSONObject().put("type", "text").put("text", prompt))
                    content.put(JSONObject().put("type", "image_url").put("image_url",
                        JSONObject().put("url", "data:image/jpeg;base64,$image")))
                    message.put("content", content)
                }
                body.put("messages", JSONArray().put(message)).put("response_format", JSONObject()
                    .put("type", "json_schema").put("json_schema",
                        JSONObject().put("name", schemaName).put("strict", true).put("schema", schema)))
                maxTokens?.let { body.put("max_tokens", it) }
            }
            ApiProtocol.RESPONSES -> {
                content.put(JSONObject().put("type", "input_text").put("text", prompt))
                if (image != null) content.put(JSONObject().put("type", "input_image")
                    .put("image_url", "data:image/jpeg;base64,$image"))
                body.put("input", JSONArray().put(message.put("content", content))).put("store", false)
                    .put("text", JSONObject().put("format", JSONObject().put("type", "json_schema")
                        .put("name", schemaName).put("strict", true).put("schema", portableSchema(schema))))
                maxTokens?.let { body.put("max_output_tokens", it) }
            }
            ApiProtocol.MESSAGES -> {
                if (image != null) content.put(JSONObject().put("type", "image").put("source", JSONObject()
                    .put("type", "base64").put("media_type", "image/jpeg").put("data", image)))
                content.put(JSONObject().put("type", "text").put("text", prompt))
                body.put("messages", JSONArray().put(message.put("content", content)))
                    .put("max_tokens", maxTokens ?: 4096)
                    .put("output_config", JSONObject().put("format", JSONObject()
                        .put("type", "json_schema").put("schema", portableSchema(schema))))
            }
        }
        return body
    }

    // Both native structured-output APIs accept this subset. Preserve limits as model
    // guidance and enforce the full original schema locally before using a response.
    private fun portableSchema(schema: JSONObject): JSONObject {
        val result = JSONObject()
        val limits = mutableListOf<String>()
        for (key in schema.keys()) {
            when (key) {
                "minimum", "maximum", "minLength", "maxLength", "minItems", "maxItems" ->
                    limits.add("$key=${schema.get(key)}")
                "properties" -> {
                    val fields = schema.getJSONObject(key)
                    val copy = JSONObject()
                    for (name in fields.keys()) copy.put(name, portableSchema(fields.getJSONObject(name)))
                    result.put(key, copy)
                }
                "items" -> result.put(key, portableSchema(schema.getJSONObject(key)))
                else -> result.put(key, schema.get(key))
            }
        }
        if (limits.isNotEmpty()) result.put("description", limits.joinToString(", "))
        return result
    }

    fun result(protocol: ApiProtocol, response: JSONObject): JSONObject {
        try {
            val text = when (protocol) {
                ApiProtocol.CHAT -> {
                    val choices = response.getJSONArray("choices")
                    check(choices.length() == 1) { "API 返回的候选结果数量无效" }
                    val choice = choices.getJSONObject(0)
                    val message = choice.getJSONObject("message")
                    check(message.isNull("refusal") || message.optString("refusal").isEmpty()) { "API 拒绝了此请求" }
                    check(choice.getString("finish_reason") == "stop") { "API 返回的内容未完整生成" }
                    message.get("content") as String
                }
                ApiProtocol.RESPONSES -> {
                    check(response.getString("status") == "completed") { "API 返回的内容未完整生成" }
                    val output = response.getJSONArray("output")
                    buildString {
                        for (i in 0 until output.length()) {
                            val item = output.getJSONObject(i)
                            if (item.getString("type") == "reasoning") continue
                            check(item.getString("type") == "message" && item.optString("status", "completed") == "completed") {
                                "API 返回的内容未完整生成"
                            }
                            append(textBlocks(item.getJSONArray("content"), "output_text"))
                        }
                    }
                }
                ApiProtocol.MESSAGES -> {
                    check(response.getString("stop_reason") in setOf("end_turn", "stop_sequence")) { "API 返回的内容未完整生成" }
                    textBlocks(response.getJSONArray("content"), "text")
                }
            }
            return parseObject(text)
        } catch (error: IllegalStateException) {
            throw error
        } catch (_: Exception) {
            throw IllegalStateException("API 返回的结构化内容无效")
        }
    }

    private fun textBlocks(blocks: JSONArray, type: String) = buildString {
        for (i in 0 until blocks.length()) {
            val block = blocks.getJSONObject(i)
            when (block.getString("type")) {
                type -> append(block.get("text") as String)
                "thinking", "redacted_thinking" -> continue
                "refusal" -> error("API 拒绝了此请求")
                else -> error("API 返回的结构化内容无效")
            }
        }
    }

    fun parseObject(text: String): JSONObject {
        val tokens = JSONTokener(text)
        val value = tokens.nextValue()
        check(value is JSONObject && tokens.nextClean() == '\u0000') { "API 返回的结构化内容无效" }
        return value
    }
}
