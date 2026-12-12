package com.jinof.apm

import java.util.Locale

data class CountedObject(val name: String, val count: Int, val attributes: List<String>)

data class PresentedPeople(val presentation: String, val count: Int)

data class RecognizedSubject(val name: String, val kind: String)

data class SubjectMention(
    val marker: String,
    val kind: String,
    val description: String,
    val actions: List<String>,
)

data class PhotoFacets(
    val daylight: String,
    val sky: List<String> = emptyList(),
    val objects: List<CountedObject> = emptyList(),
    val people: List<PresentedPeople> = emptyList(),
    val actions: List<String> = emptyList(),
    val scenes: List<String> = emptyList(),
    val weather: List<String> = emptyList(),
)

data class PhotoAnnotation(
    val caption: String,
    val tags: List<String>,
    val visibleText: String,
    val facets: PhotoFacets,
    val subjectMentions: List<SubjectMention> = emptyList(),
    val recognizedSubjects: List<RecognizedSubject> = emptyList(),
)

enum class ApiProtocol(val id: String, val label: String) {
    RESPONSES("openai-responses", "OpenAI Responses"),
    MESSAGES("anthropic-messages", "Anthropic Messages"),
    CHAT("openai-compatible", "Chat Completions"),
}

data class InferenceConfig(
    val endpoint: String = EndpointPolicy.DEFAULT_ENDPOINT,
    val modelName: String = "",
    val allowRemote: Boolean = false,
    val apiKey: String = "",
    val concurrency: Int = 8,
    val mergeCount: Int = 1,
    val protocol: ApiProtocol = ApiProtocol.RESPONSES,
    val wifiSsid: String = "",
    val lanEndpoint: String = "",
) {
    val hasWifiRule: Boolean get() = wifiSsid.isNotEmpty() || lanEndpoint.isNotEmpty()

    fun usesLan(ssid: String?): Boolean =
        wifiSsid.isNotBlank() && ssid == wifiSsid && lanEndpoint.isNotBlank()

    /** Resolve a copy for one operation. Never save this copy as the profile. */
    fun forWifi(ssid: String?): InferenceConfig =
        if (usesLan(ssid)) copy(endpoint = lanEndpoint) else this

    val versionedBase: String get() = endpoint.trim().trimEnd('/').let {
        if (it.endsWith("/v1")) it else "$it/v1"
    }

    override fun toString(): String = "InferenceConfig(redacted)"
}

data class ScannedPhoto(
    val uri: String,
    val mediaStoreId: Long,
    val photoId: String,
    val displayName: String,
    val mediaType: String,
    val byteSize: Long,
    val modifiedSeconds: Long,
    val dateTakenMillis: Long?,
)

data class KnownLocation(val photoId: String, val byteSize: Long, val modifiedSeconds: Long)

data class PendingPhoto(val photoId: String, val uri: String, val displayName: String)

data class PhotoCard(
    val photoId: String,
    val uri: String,
    val displayName: String,
    val caption: String,
    val annotation: PhotoAnnotation,
    val modelName: String,
    val promptVersion: String,
    val annotatedAt: String,
    val dateTakenMillis: Long?,
)

data class GalleryPhotoCard(
    val photoId: String,
    val uri: String,
    val displayName: String,
    val dateTakenMillis: Long? = null,
    val annotation: PhotoAnnotation? = null,
    val modelName: String? = null,
    val promptVersion: String? = null,
    val annotatedAt: String? = null,
)

data class ScanReport(
    val visible: Int,
    val hashed: Int,
    val reused: Int,
    val inaccessible: Int,
    val errors: List<String>,
)

data class SelectedScanReport(
    val scan: ScanReport,
    val photoIds: List<String>,
    val affectedPhotoIds: Set<String>,
)

object FacetRules {
    private val marker = Regex("P(?:ET)?[1-9][0-9]*")
    val daylightValues = setOf("天亮", "天黑", "日出日落", "室内", "不确定")
    val peopleValues = setOf("男性呈现", "女性呈现", "儿童", "多人混合", "不确定")

    fun validate(annotation: PhotoAnnotation): PhotoAnnotation {
        require(annotation.caption.isNotBlank() && annotation.caption.length <= 500) {
            "caption 必须是 1 到 500 字的描述"
        }
        require(annotation.tags.size <= 40) { "tags 最多 40 项" }
        require(annotation.visibleText.length <= 4000) { "visible_text 最多 4000 字" }
        require(annotation.facets.daylight in daylightValues) { "daylight 取值不合法" }
        require(annotation.facets.sky.size <= 10) { "sky 最多 10 项" }
        require(annotation.facets.objects.size <= 30) { "objects 最多 30 项" }
        require(annotation.facets.people.size <= 10) { "people 最多 10 项" }
        require(annotation.facets.actions.size <= 20) { "actions 最多 20 项" }
        require(annotation.facets.scenes.size <= 10) { "scenes 最多 10 项" }
        require(annotation.facets.weather.size <= 10) { "weather 最多 10 项" }
        require(annotation.recognizedSubjects.size <= 20) { "recognized_subjects 最多 20 项" }
        require(annotation.subjectMentions.size <= 40) { "subject_mentions 最多 40 项" }
        annotation.facets.objects.forEach {
            require(it.name.isNotBlank() && it.name.length <= 80) { "object.name 不合法" }
            require(it.count in 1..999) { "object.count 必须大于 0" }
            require(it.attributes.size <= 10) { "object.attributes 最多 10 项" }
        }
        annotation.facets.people.forEach {
            require(it.presentation in peopleValues) { "people.presentation 取值不合法" }
            require(it.count in 1..999) { "people.count 必须大于 0" }
        }
        annotation.recognizedSubjects.forEach {
            require(it.kind == "人物" || it.kind == "宠物") { "recognized_subjects.kind 不合法" }
            require(it.name.isNotBlank() && it.name.length <= 40) { "recognized_subjects.name 不合法" }
        }
        annotation.subjectMentions.forEach {
            require(it.marker.matches(marker)) {
                "subject_mentions.marker 不合法"
            }
            require(it.kind == "人物" || it.kind == "宠物") { "subject_mentions.kind 不合法" }
            require(it.description.isNotBlank() && it.description.length <= 100) {
                "subject_mentions.description 不合法"
            }
            require(it.actions.size <= 10) { "subject_mentions.actions 最多 10 项" }
        }
        return annotation.copy(
            caption = annotation.caption.trim(),
            tags = deduplicate(annotation.tags),
            visibleText = annotation.visibleText.trim(),
            facets = annotation.facets.copy(
                sky = deduplicate(annotation.facets.sky),
                objects = annotation.facets.objects.map { item ->
                    item.copy(name = item.name.trim(), attributes = deduplicate(item.attributes))
                },
                actions = deduplicate(annotation.facets.actions),
                scenes = deduplicate(annotation.facets.scenes),
                weather = deduplicate(annotation.facets.weather),
            ),
            subjectMentions = deduplicateMentions(annotation.subjectMentions),
            recognizedSubjects = deduplicateSubjects(annotation.recognizedSubjects),
        )
    }

    fun searchText(annotation: PhotoAnnotation): String = validatedSearchText(validate(annotation))

    internal fun validatedSearchText(normalized: PhotoAnnotation): String {
        val terms = mutableListOf(
            normalized.caption,
            normalized.visibleText,
            normalized.facets.daylight,
        )
        terms += normalized.tags
        terms += normalized.facets.sky
        normalized.facets.objects.forEach { item ->
            terms += item.name
            terms += "${item.count}只${item.name}"
            terms += "${item.count}个${item.name}"
            terms += "${item.name}${item.count}"
            chineseCount(item.count)?.let { count ->
                terms += "${count}只${item.name}"
                terms += "${count}个${item.name}"
            }
            terms += item.attributes
        }
        normalized.facets.people.forEach { item ->
            terms += item.presentation
            terms += "${item.presentation}${item.count}"
            when (item.presentation) {
                "男性呈现" -> terms += listOf("男人", "男性")
                "女性呈现" -> terms += listOf("女人", "女性")
                else -> Unit
            }
        }
        terms += normalized.facets.actions
        terms += normalized.facets.scenes
        terms += normalized.facets.weather
        normalized.recognizedSubjects.forEach { subject ->
            terms += subject.name
            terms += "${subject.kind}${subject.name}"
        }
        normalized.subjectMentions.forEach { mention ->
            terms += mention.description
            terms += mention.actions
        }
        return terms.joinToString(" ").lowercase(Locale.ROOT)
    }

    private fun deduplicate(values: List<String>): List<String> {
        if (values.isEmpty()) return emptyList()
        val seen = hashSetOf<String>()
        return buildList {
            for (value in values) {
                require(value.isNotBlank() && value.length <= 100) { "标签必须是 1 到 100 字" }
                val label = value.trim()
                if (seen.add(label.lowercase(Locale.ROOT))) add(label)
            }
        }
    }

    private fun deduplicateSubjects(values: List<RecognizedSubject>) =
        values.map { it.copy(name = it.name.trim()) }.distinctBy { it.kind to it.name.lowercase(Locale.ROOT) }

    private fun deduplicateMentions(values: List<SubjectMention>) =
        values.map { it.copy(description = it.description.trim(), actions = deduplicate(it.actions)) }
            .distinctBy { it.kind to it.marker }

    private fun chineseCount(count: Int) = "一两三四五六七八九十".getOrNull(count - 1)
}
