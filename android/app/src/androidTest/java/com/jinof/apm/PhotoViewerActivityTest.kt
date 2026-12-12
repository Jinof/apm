package com.jinof.apm

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoViewerActivityTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun opensExactPhotoZoomsResetsAndNavigatesInsideApm() {
        assumeTrue(
            "This test creates temporary emulator images only when explicitly requested.",
            InstrumentationRegistry.getArguments().getString(ARGUMENT) == "true",
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PhotoWallFixtures(context).use { fixtures ->
            val latest = ApmDatabase(context).use { it.viewerPhotos().firstOrNull()?.dateTakenMillis } ?: 0L
            val date = maxOf(System.currentTimeMillis(), latest) + 7L * 24 * 60 * 60 * 1_000
            val photos = listOf(
                fixtures.png(Color.rgb(31, 112, 170), date, 3_072, 2_048),
                fixtures.png(Color.rgb(198, 101, 48), date - 1, 2_560, 1_440),
            )
            assertEquals(2, photos.distinctBy { it.photoId }.size)
            val uri = Uri.parse(photos[0].uri)
            val originalHash = context.fixtureHash(uri)
            val originalBitmap = loadOriginalViewerBitmap(context.contentResolver, uri)
            try {
                assertEquals(3_072, originalBitmap.width)
                assertEquals(2_048, originalBitmap.height)
            } finally {
                originalBitmap.recycle()
            }
            assertEquals(originalHash, context.fixtureHash(uri))
            val totalPhotos = ApmDatabase(context).use { database ->
                database.upsertAccessiblePhotos(photos)
                database.galleryPhotos().size
            }
            val intent = PhotoViewerActivity.intent(context, photos[0].photoId, photos[0].uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<PhotoViewerActivity>(intent).use { scenario ->
                composeRule.waitUntil(10_000) {
                    composeRule.onAllNodesWithTag("photo_viewer_image").fetchSemanticsNodes().size == 1
                }
                composeRule.onNodeWithTag("photo_viewer_position").assertTextEquals("1 / $totalPhotos")
                composeRule.onNodeWithTag("photo_viewer_next").assertIsEnabled()
                val pixels = composeRule.onNodeWithTag("photo_viewer_image").captureToImage().toPixelMap()
                val verticalMargin = (pixels.height - pixels.width * 2 / 3) / 2
                val horizontalMargin = (pixels.width - pixels.height * 3 / 2) / 2
                if (verticalMargin > 2) assertEquals(Color.WHITE, pixels[pixels.width / 2, verticalMargin - 2].toArgb())
                if (horizontalMargin > 2) assertEquals(Color.WHITE, pixels[horizontalMargin - 2, pixels.height / 2].toArgb())
                assertEquals(Color.rgb(31, 112, 170), pixels[pixels.width / 2, pixels.height / 2].toArgb())

                composeRule.onNodeWithTag("photo_viewer_image").performTouchInput {
                    val midpoint = center
                    pinch(
                        start0 = Offset(midpoint.x - 40f, midpoint.y),
                        start1 = Offset(midpoint.x + 40f, midpoint.y),
                        end0 = Offset(midpoint.x - 220f, midpoint.y),
                        end1 = Offset(midpoint.x + 220f, midpoint.y),
                        durationMillis = 500,
                    )
                }
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("photo_viewer_reset_zoom")
                        .fetchSemanticsNodes().size == 1
                }
                composeRule.onNodeWithTag("photo_viewer_image").performTouchInput {
                    swipe(
                        start = center,
                        end = Offset(center.x + 160f, center.y + 100f),
                        durationMillis = 400,
                    )
                }
                composeRule.onNodeWithTag("photo_viewer_reset_zoom").performClick()
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("photo_viewer_reset_zoom")
                        .fetchSemanticsNodes().isEmpty()
                }

                composeRule.onNodeWithTag("photo_viewer_next").performClick()
                composeRule.onNodeWithTag("photo_viewer_position").assertTextEquals("2 / $totalPhotos")
                val second = hasTestTag("photo_viewer_image") and hasContentDescription(photos[1].displayName)
                fun awaitSecond() = composeRule.waitUntil(10_000) {
                    composeRule.onAllNodes(second).fetchSemanticsNodes().size == 1
                }
                awaitSecond()
                composeRule.onNodeWithTag("photo_viewer_image").assertContentDescriptionEquals(photos[1].displayName)
                scenario.recreate()
                awaitSecond()
                composeRule.onRoot().saveRoadmapScreenshot("photo-viewer-acceptance.png")

                composeRule.onNodeWithTag("photo_wall_scrubber").assertDoesNotExist()
                composeRule.onNodeWithTag("photo_viewer_previous").performClick()
                composeRule.onNodeWithTag("photo_viewer_position").assertTextEquals("1 / $totalPhotos")
                assertEquals(originalHash, context.fixtureHash(uri))
            }
        }
    }

    private companion object {
        const val ARGUMENT = "verifyPhotoViewer"
    }
}
