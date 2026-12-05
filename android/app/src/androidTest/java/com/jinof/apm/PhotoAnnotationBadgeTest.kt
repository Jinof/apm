package com.jinof.apm

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PhotoAnnotationBadgeTest {
    @get:Rule val rule = createComposeRule()

    @Test fun storedAnnotationShowsGreenBottomRightBadgeInWallAndSearchAndKeepsPhotoClickable() {
        val annotation = PhotoAnnotation("一张已标注照片", emptyList(), "", PhotoFacets(
            "室内", emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(),
        ))
        val stored = mutableStateOf<PhotoAnnotation?>(null)
        val dark = mutableStateOf(false)
        val running = mutableStateOf(false)
        var opened = 0
        rule.setContent {
            MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                val photo = GalleryPhotoCard("badge-photo", "content://apm.test/badge", "测试照片", null,
                    stored.value, "older-model", "older-prompt", null)
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Box(Modifier.size(64.dp)) { PhotoWallThumbnail(photo, annotating = running.value) { opened++ } }
                    Spacer(Modifier.height(16.dp))
                    stored.value?.let { saved ->
                        Box(Modifier.testTag("search_badge_photo")) {
                            PhotoResultCard(PhotoCard(photo.photoId, photo.uri, photo.displayName, saved.caption, saved,
                                "older-model", "older-prompt", "", null), annotating = running.value) { opened++ }
                        }
                    }
                }
            }
        }
        rule.onAllNodesWithTag("photo_annotation_badge", useUnmergedTree = true).assertCountEquals(0)
        rule.runOnIdle { stored.value = annotation }
        fun badges() = rule.onAllNodesWithTag("photo_annotation_badge", useUnmergedTree = true)
        badges().assertCountEquals(2)
        for (tag in listOf("photo_wall_thumbnail_badge-photo", "search_badge_photo")) {
            val badge = rule.onNode(hasTestTag("photo_annotation_badge") and
                hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
            badge.assertIsDisplayed().assertContentDescriptionEquals("已标注，查看详情")
            val tile = if (tag.startsWith("photo_wall")) tag else "result_thumbnail_badge-photo"
            val image = rule.onNodeWithTag(tile, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val dot = rule.onNode(hasTestTag("photo_annotation_dot") and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
            val bounds = dot.fetchSemanticsNode().boundsInRoot
            assertEquals(bounds.width, bounds.height, 1f)
            assertTrue(image.right - bounds.right in 0f..bounds.width && image.bottom - bounds.bottom in 0f..bounds.height)
            val pixels = dot.captureToImage().toPixelMap()
            val green = pixels[pixels.width / 2, pixels.height / 2]
            assertTrue(green.green > green.red * 2 && green.green > green.blue * 1.5)
            for (y in pixels.height / 4 until pixels.height * 3 / 4) for (x in pixels.width / 4 until pixels.width * 3 / 4) {
                assertEquals("The center of the annotation dot must be solid", green, pixels[x, y])
            }
            assertNotEquals(green, pixels[0, 0])
            dot.performTouchInput { click(center) }
            rule.onNodeWithTag("annotation_details_dialog").assertIsDisplayed()
            rule.onNodeWithTag("annotation_detail_caption").assertTextEquals(annotation.caption)
            rule.onNodeWithTag("annotation_detail_model").performScrollTo().assertTextEquals("older-model")
            rule.onNodeWithTag("annotation_detail_prompt").performScrollTo().assertTextEquals("older-prompt")
            rule.onNodeWithTag("annotation_detail_time").performScrollTo().assertTextEquals("未记录")
            rule.runOnIdle { assertEquals(if (tag.startsWith("photo_wall")) 0 else 1, opened) }
            rule.onNodeWithTag("close_annotation_details").performClick()
            rule.onNodeWithTag("annotation_details_dialog").assertDoesNotExist()
            if (tag.startsWith("photo_wall")) rule.onNodeWithTag(tag).performTouchInput { click(center) }
            else rule.onNodeWithTag("result_thumbnail_badge-photo", useUnmergedTree = true).performTouchInput { click(center) }
        }
        rule.runOnIdle { assertEquals(2, opened); dark.value = true }
        badges().assertCountEquals(2)
        val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        if (output != null) {
            val file = File(output, "annotation-badges-dark.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        rule.runOnIdle { running.value = true }
        badges().assertCountEquals(0)
        rule.onAllNodesWithTag("photo_annotation_running", useUnmergedTree = true).assertCountEquals(2)
        rule.runOnIdle { running.value = false }
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("photo_annotation_badge", useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
        badges().assertCountEquals(2)
        rule.onAllNodesWithTag("photo_annotation_running", useUnmergedTree = true).assertCountEquals(0)
        rule.runOnIdle { stored.value = null }
        badges().assertCountEquals(0)
    }
}
