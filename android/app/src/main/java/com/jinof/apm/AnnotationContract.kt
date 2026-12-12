package com.jinof.apm

import org.json.JSONArray
import org.json.JSONObject

internal fun objectSchema(vararg fields: Pair<String, JSONObject>) = JSONObject()
    .put("type", "object")
    .put("properties", JSONObject(fields.toMap()))
    .put("required", JSONArray(fields.map { it.first }))
    .put("additionalProperties", false)

internal fun arraySchema(items: JSONObject, max: Int) =
    JSONObject().put("type", "array").put("items", items).put("maxItems", max)

internal fun JSONObject.strings(key: String): List<String> {
    val array = getJSONArray(key)
    return List(array.length()) { i ->
        array.get(i) as? String ?: throw IllegalArgumentException("$key[$i] 必须是字符串")
    }
}

object AnnotationContract {
    const val PROMPT_VERSION = "photo-annotation-zh-v7"
    const val VISIBLE_TEXT_SCHEMA_MAX_LENGTH = 512
    const val GRAMMAR_MAX_REPETITION_EXCLUSIVE = 2000

    private const val BASE_PROMPT = """你是私人相册检索系统的照片标注器。只描述图中可见内容，不猜测人物或宠物身份、关系、地点、族裔、健康等敏感属性。
人物的男性/女性标签只表示可见外观呈现，不代表实际性别；无法判断时必须输出“不确定”。数量看不清时按明确可见的最小数量记录。
请用中文输出一句客观 caption，并分别给出：
- tags：通用检索词，不含姓名；
- visible_text：清晰可辨的原文，最多 512 字符，没有则为空字符串；
- facets.daylight：天亮、天黑、日出日落、室内、不确定之一；
- facets.sky：天空现象，如蓝天、云、晚霞；
- facets.objects：物体 name、正整数 count、可见 attributes；
- facets.people：男性呈现、女性呈现、儿童、多人混合、不确定及正整数 count；
- facets.actions：可见动作；facets.scenes：场景；facets.weather：天气；
没有内容的数组使用 []。严格符合 JSON Schema，不添加解释或身份字段。"""

    fun prompt(): String = BASE_PROMPT

    fun schema(): JSONObject {
        fun text(max: Int) = JSONObject().put("type", "string").put("maxLength", max)
        fun choices(values: Set<String>) = JSONObject().put("type", "string").put("enum", JSONArray(values))
        fun count() = JSONObject().put("type", "integer").put("minimum", 1)
        fun strings(max: Int) = arraySchema(text(100), max)

        val item = objectSchema("name" to text(80), "count" to count(), "attributes" to strings(10))
        val people = objectSchema("presentation" to choices(FacetRules.peopleValues), "count" to count())
        val facets = objectSchema(
            "daylight" to choices(FacetRules.daylightValues),
            "sky" to strings(10),
            "objects" to arraySchema(item, 30),
            "people" to arraySchema(people, 10),
            "actions" to strings(20),
            "scenes" to strings(10),
            "weather" to strings(10),
        )
        return objectSchema(
            "caption" to text(500), "tags" to strings(40),
            "visible_text" to text(VISIBLE_TEXT_SCHEMA_MAX_LENGTH), "facets" to facets,
        )
    }

    // Never expose the validation copy to callers constructing mutable request payloads.
    private val validationSchema = schema()

    fun parseVlm(value: JSONObject): PhotoAnnotation {
        validateApiValue(value, validationSchema, "标注")
        return decode(value)
    }

    /** Check new API output before org.json getters can coerce types; stored legacy rows keep their parser. */
    private fun validateApiValue(value: Any?, schema: JSONObject, path: String) {
        when (schema.getString("type")) {
            "object" -> {
                require(value is JSONObject) { "$path 必须是对象" }
                val properties = schema.getJSONObject("properties")
                require(value.length() == properties.length()) { "$path 字段不完整或包含未知字段" }
                properties.keys().forEach { key ->
                    require(value.has(key)) { "$path 缺少 $key" }
                    validateApiValue(value.get(key), properties.getJSONObject(key), "$path.$key")
                }
            }
            "array" -> {
                require(value is JSONArray) { "$path 必须是数组" }
                require(value.length() <= schema.getInt("maxItems")) { "$path 项目数量超出限制" }
                for (index in 0 until value.length()) {
                    validateApiValue(value.get(index), schema.getJSONObject("items"), "$path[$index]")
                }
            }
            "string" -> {
                require(value is String) { "$path 必须是字符串" }
                if (schema.has("maxLength")) {
                    require(value.codePointCount(0, value.length) <= schema.getInt("maxLength")) { "$path 长度超出限制" }
                }
                if (schema.has("enum")) {
                    val choices = schema.getJSONArray("enum")
                    require((0 until choices.length()).any { value == choices.getString(it) }) { "$path 取值不合法" }
                }
            }
            "integer" -> {
                val number = (value as? Number)?.toString()?.toBigDecimalOrNull()
                require(number != null && number.stripTrailingZeros().scale() <= 0 &&
                    number >= schema.getInt("minimum").toBigDecimal() && number <= Int.MAX_VALUE.toBigDecimal()) {
                    "$path 必须是范围内的整数"
                }
            }
            else -> error("标注 schema 类型不受支持")
        }
    }

    fun parse(value: JSONObject): PhotoAnnotation {
        val hasSubjects = value.has("subject_mentions") || value.has("recognized_subjects")
        val fieldCount = if (hasSubjects) 5 else 4
        require(value.length() == fieldCount &&
            value.has("caption") && value.has("tags") && value.has("visible_text") && value.has("facets")) {
            "标注字段不完整或包含未知字段"
        }
        return decode(value)
    }

    private fun JSONObject.checkFields(vararg keys: String) {
        require(length() == keys.size && keys.all(::has)) { "标注字段不完整或包含未知字段" }
    }

    private inline fun <T> JSONObject.entries(key: String, read: JSONObject.() -> T): List<T> {
        val items = getJSONArray(key)
        return List(items.length()) { items.getJSONObject(it).read() }
    }

    private fun decode(value: JSONObject): PhotoAnnotation = with(value) {
        val facets = with(getJSONObject("facets")) {
            checkFields("daylight", "sky", "objects", "people", "actions", "scenes", "weather")
            PhotoFacets(
                daylight = getString("daylight"), sky = strings("sky"),
                objects = entries("objects") {
                    checkFields("name", "count", "attributes")
                    CountedObject(getString("name"), getInt("count"), strings("attributes"))
                },
                people = entries("people") {
                    checkFields("presentation", "count")
                    PresentedPeople(getString("presentation"), getInt("count"))
                },
                actions = strings("actions"), scenes = strings("scenes"), weather = strings("weather"),
            )
        }
        FacetRules.validate(PhotoAnnotation(
            getString("caption"), strings("tags"), getString("visible_text"), facets,
            subjectMentions = if (!has("subject_mentions")) emptyList() else entries("subject_mentions") {
                checkFields("marker", "kind", "description", "actions")
                SubjectMention(getString("marker"), getString("kind"), getString("description"), strings("actions"))
            },
            recognizedSubjects = if (!has("recognized_subjects")) emptyList() else entries("recognized_subjects") {
                checkFields("name", "kind")
                RecognizedSubject(getString("name"), getString("kind"))
            },
        ))
    }

    internal fun validatedJson(valid: PhotoAnnotation): JSONObject = with(valid) {
        val attributes = JSONObject()
            .put("daylight", facets.daylight)
            .put("sky", JSONArray(facets.sky))
            .put("objects", JSONArray(facets.objects.map {
                JSONObject().put("name", it.name).put("count", it.count).put("attributes", JSONArray(it.attributes))
            }))
            .put("people", JSONArray(facets.people.map {
                JSONObject().put("presentation", it.presentation).put("count", it.count)
            }))
            .put("actions", JSONArray(facets.actions))
            .put("scenes", JSONArray(facets.scenes))
            .put("weather", JSONArray(facets.weather))
        JSONObject().put("caption", caption).put("tags", JSONArray(tags))
            .put("visible_text", visibleText).put("facets", attributes)
            .put("subject_mentions", JSONArray(subjectMentions.map {
                JSONObject().put("marker", it.marker).put("kind", it.kind)
                    .put("description", it.description).put("actions", JSONArray(it.actions))
            }))
            .put("recognized_subjects", JSONArray(recognizedSubjects.map {
                JSONObject().put("name", it.name).put("kind", it.kind)
            }))
    }
}
