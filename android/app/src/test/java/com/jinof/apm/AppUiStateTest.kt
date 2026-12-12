package com.jinof.apm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUiStateTest {
    @Test
    fun partialAndroid14AccessAlwaysRequestsReselection() {
        assertEquals(
            PhotoAccessAction.REQUEST_RESELECTION,
            PhotoAccessPolicy.nextScanAction(34, hasFullAccess = false, hasPartialAccess = true),
        )
        assertEquals(
            PhotoAccessAction.REQUEST_RESELECTION,
            PhotoAccessPolicy.nextScanAction(35, hasFullAccess = false, hasPartialAccess = true),
        )
    }

    @Test
    fun fullAccessScansWithoutPermissionPrompt() {
        assertEquals(
            PhotoAccessAction.SCAN_NOW,
            PhotoAccessPolicy.nextScanAction(35, hasFullAccess = true, hasPartialAccess = true),
        )
    }

    @Test
    fun searchStartsDisabledWithoutPresetSuggestions() {
        val state = SearchAvailability.derive(0, listOf("天黑", "狗"))

        assertFalse(state.enabled)
        assertTrue(state.suggestions.isEmpty())
    }

    @Test
    fun firstAnnotationEnablesOnlyDerivedSuggestions() {
        val annotation = PhotoAnnotation(
            caption = "夜晚的海边有两只狗在跑步",
            tags = listOf("海边", "狗"),
            visibleText = "",
            facets = PhotoFacets(
                daylight = "天黑",
                sky = listOf("云"),
                objects = listOf(CountedObject("狗", 2, emptyList())),
                people = emptyList(),
                actions = listOf("跑步"),
                scenes = listOf("海边"),
                weather = listOf("不确定"),
            ),
            recognizedSubjects = listOf(RecognizedSubject("旺财", "宠物")),
        )

        val suggestions = SuggestionBuilder.from(listOf(annotation))
        val state = SearchAvailability.derive(1, suggestions)

        assertTrue(state.enabled)
        assertEquals(listOf("海边", "狗", "天黑", "云", "跑步", "旺财"), state.suggestions)
        assertFalse(state.suggestions.contains("不确定"))
    }

    @Test fun outOfOrderBatchesLeavePreviousGallerySnapshotsIntact() {
        val original = List(1000) { GalleryPhotoCard("p$it", "u$it", "$it", null) }
        val gallery = AnnotationGallery(original)
        val dog = PhotoAnnotation("狗", emptyList(), "", PhotoFacets("室内"))
        val first = gallery.applyBatch(listOf("p999" to dog), "model", "v1", "t1")
        val next = gallery.applyBatch(listOf("p17" to dog, "p0" to dog.copy(caption = "猫")), "model", "v1", "t2")
        assertEquals(original.map { it.photoId }, next.map { it.photoId })
        assertTrue(original.all { it.annotation == null })
        assertEquals(1, first.count { it.annotation != null })
        assertTrue(first.last() === next.last() && original[500] === next[500])
        assertEquals("t1", next.last().annotatedAt)
        assertEquals("t2", next[17].annotatedAt)
        assertEquals("猫", next.first().annotation?.caption)
        val last = gallery.applyBatch(listOf("p127" to dog, "p128" to dog, "absent" to dog), "model", "v1", "t3")
        assertEquals(setOf("absent"), gallery.missing)
        assertEquals(5, last.count { it.annotation != null })
        assertTrue(next[127].annotation == null && next[128].annotation == null)
    }

    @Test
    fun tagDirectoryCountsEveryAnnotatedPhotoOnceAndOrdersTiesByLabel() {
        val base = PhotoAnnotation("描述", emptyList(), "", PhotoFacets("室内", scenes = listOf("场景")))
        val photos = (0..501).map { index ->
            val tags = when (index) {
                0 -> listOf(" Park ", "park", "公园", "")
                500 -> listOf("PARK", "末尾才出现")
                501 -> emptyList()
                else -> listOf("公园", "编号${index % 12}")
            }
            GalleryPhotoCard("p$index", "content://apm.test/$index", "p$index", null,
                base.copy(tags = tags).takeUnless { index == 501 }, null, null, null)
        }
        val search = SearchAvailability.fromGallery(photos)
        assertEquals(501, search.annotationCount)
        assertFalse("末尾才出现" in search.suggestions)
        assertTrue("Park" in SuggestionBuilder.from(listOf(base.copy(tags = listOf(" Park ", "PARK")))))
        val counts = countGalleryTags(photos)
        assertEquals(TagCount("公园", 500), counts.first())
        assertEquals(15, counts.size)
        assertEquals(listOf(TagCount("Park", 2), TagCount("末尾才出现", 1)), counts.takeLast(2))
        assertEquals(listOf("编号1", "编号2", "编号3", "编号4", "编号5", "编号6", "编号7"),
            counts.filter { it.photoCount == 42 }.map(TagCount::label))
        assertTrue(countGalleryTags(emptyList()).isEmpty())
    }
}
