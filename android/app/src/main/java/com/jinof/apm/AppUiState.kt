package com.jinof.apm

import java.time.ZoneId
import java.util.Locale

enum class PhotoAccessAction { SCAN_NOW, REQUEST_INITIAL_ACCESS, REQUEST_RESELECTION }

object PhotoAccessPolicy {
    fun nextScanAction(sdkInt: Int, hasFullAccess: Boolean, hasPartialAccess: Boolean) = when {
        hasFullAccess -> PhotoAccessAction.SCAN_NOW
        sdkInt >= 34 && hasPartialAccess -> PhotoAccessAction.REQUEST_RESELECTION
        else -> PhotoAccessAction.REQUEST_INITIAL_ACCESS
    }
}

data class SearchAvailability private constructor(val annotationCount: Int, val suggestions: List<String>) {
    val enabled get() = annotationCount > 0

    companion object {
        fun fromGallery(photos: List<GalleryPhotoCard>): SearchAvailability {
            val sample = mutableListOf<PhotoAnnotation>()
            var count = 0
            for (photo in photos) {
                val annotation = photo.annotation ?: continue
                if (++count <= 500) sample.add(annotation)
            }
            return derive(count, SuggestionBuilder.from(sample))
        }

        fun derive(annotationCount: Int, suggestions: List<String>): SearchAvailability {
            require(annotationCount >= 0)
            return SearchAvailability(annotationCount, if (annotationCount > 0) suggestions else emptyList())
        }
    }
}

internal data class TagCount(val label: String, val photoCount: Int)

// A repeated term contributes once per photo, even across different facets.
private class TermCounter(private val suggestions: Boolean) {
    private val counts = linkedMapOf<String, TagCount>()
    private val seen = hashSetOf<String>()
    private val ignored = if (suggestions) setOf("", "无", "不确定", "unknown") else setOf("")

    fun nextPhoto() = seen.clear()
    fun add(value: String) {
        val label = value.trim()
        val key = label.lowercase(Locale.ROOT)
        if (key in ignored || !seen.add(key)) return
        val previous = counts[key]
        val displayed = if (suggestions || previous == null) label else previous.label
        counts[key] = TagCount(displayed, (previous?.photoCount ?: 0) + 1)
    }

    fun ranked(): List<TagCount> {
        val byCount = compareByDescending<TagCount> { it.photoCount }
        return counts.values.sortedWith(if (suggestions) byCount else byCount.thenBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }
}

internal fun countGalleryTags(photos: List<GalleryPhotoCard>): List<TagCount> {
    val counter = TermCounter(suggestions = false)
    for (photo in photos) {
        counter.nextPhoto()
        photo.annotation?.tags?.forEach(counter::add)
    }
    return counter.ranked()
}

object SuggestionBuilder {
    fun from(annotations: List<PhotoAnnotation>, limit: Int = 8): List<String> {
        require(limit >= 1)
        val counter = TermCounter(suggestions = true)
        for (annotation in annotations) {
            counter.nextPhoto()
            annotation.tags.forEach(counter::add)
            with(annotation.facets) {
                counter.add(daylight)
                sky.forEach(counter::add)
                objects.forEach { counter.add(it.name) }
                people.forEach { counter.add(it.presentation.removeSuffix("呈现")) }
                actions.forEach(counter::add)
                scenes.forEach(counter::add)
                weather.forEach(counter::add)
            }
            annotation.recognizedSubjects.forEach { counter.add(it.name) }
        }
        return counter.ranked().take(limit).map(TagCount::label)
    }
}

private const val PAGE_SIZE = 128

/** The catalog worker copies only the page directory and the pages touched by a committed group. */
internal class AnnotationGallery(photos: List<GalleryPhotoCard>) {
    private val positions = photos.indices.associateBy { photos[it].photoId }
    private var pages = photos.chunked(PAGE_SIZE) { it.toTypedArray() }.toTypedArray()
    val missing = mutableSetOf<String>()

    private class Snapshot(
        private val pages: Array<Array<GalleryPhotoCard>>, override val size: Int,
    ) : AbstractList<GalleryPhotoCard>(), RandomAccess {
        override fun get(index: Int) = pages[index / PAGE_SIZE][index % PAGE_SIZE]
    }

    fun applyBatch(
        rows: List<Pair<String, PhotoAnnotation>>, model: String, prompt: String, savedAt: String,
    ): List<GalleryPhotoCard> {
        val next = pages.copyOf()
        for ((id, annotation) in rows) {
            val index = positions[id]
            if (index == null) {
                missing.add(id)
                continue
            }
            val page = index / PAGE_SIZE
            val slot = index % PAGE_SIZE
            if (next[page] === pages[page]) next[page] = pages[page].copyOf()
            next[page][slot] = pages[page][slot].copy(
                annotation = annotation, modelName = model, promptVersion = prompt, annotatedAt = savedAt,
            )
        }
        pages = next
        return Snapshot(next, positions.size)
    }
}

data class GalleryUiState(
    val galleryPhotos: List<GalleryPhotoCard> = emptyList(),
    val search: SearchAvailability = SearchAvailability.derive(0, emptyList()),
    val catalogError: String? = null,
    val selectedCount: Int = 0,
    val busy: Boolean = false,
    val status: String = "",
    val annotationTask: AnnotationTaskProgress? = null,
    val captureZone: ZoneId = ZoneId.systemDefault(),
    val captureSpan: String = PhotoWallOrganizer.captureSpanLabel(galleryPhotos, captureZone),
)
