package com.jinof.apm

import android.content.Context
import android.content.ContentUris
import android.provider.MediaStore.Images.Media
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(AndroidJUnit4::class)
class PhotoWallVisualSeedTest {
    @Test
    fun seedExplicitPublicPhotoWallFixture() {
        assumeTrue(
            "This fixture mutates only the emulator app database and requires an explicit argument.",
            InstrumentationRegistry.getArguments().getString(ARGUMENT) == "true",
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dates = mapOf(
            "apm-reference.jpg" to captured(2026, 8, 16, 12),
            "apm-query-same.jpg" to captured(2026, 8, 15, 10),
            "apm-query-different.jpg" to captured(2026, 8, 15, 14),
            "apm-main-v7.png" to captured(2026, 8, 14, 9),
            "apm-identity-v7.png" to captured(2026, 8, 14, 11),
            "APM_WALL_20260816_1.jpg" to captured(2026, 8, 14, 13),
            "APM_WALL_20260814_SCREEN.png" to captured(2026, 8, 14, 15),
        )
        val photos = publicFixturePhotos(context, dates)
        assertEquals(dates.keys, photos.map(ScannedPhoto::displayName).toSet())

        ApmDatabase(context).use { database ->
            database.upsertAccessiblePhotos(photos)
            val fixtureIds = photos.map(ScannedPhoto::photoId).toSet()
            val wall = database.galleryPhotos().filter { it.photoId in fixtureIds }
            val heatmap = PhotoWallOrganizer.heatmap(2026, wall, ZoneId.systemDefault())
            assertEquals(7, wall.size)
            assertEquals(7, heatmap.totalCount)
            assertEquals(4, heatmap.maxDayCount)
            assertTrue(wall.all { it.uri.startsWith("content://media/") })
        }
    }

    private fun publicFixturePhotos(context: Context, dates: Map<String, Long>): List<ScannedPhoto> {
        val columns = arrayOf(Media._ID, Media.DISPLAY_NAME, Media.SIZE, Media.DATE_MODIFIED, Media.MIME_TYPE)
        val names = dates.keys.toTypedArray()
        val filter = "${Media.DISPLAY_NAME} IN (${names.joinToString(",") { "?" }})"
        val collection = Media.EXTERNAL_CONTENT_URI
        return context.contentResolver.query(collection, columns, filter, names, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1)
                    val date = dates[name] ?: continue
                    val id = cursor.getLong(0)
                    val uri = ContentUris.withAppendedId(collection, id)
                    add(ScannedPhoto(uri.toString(), id, context.fixtureHash(uri), name,
                        cursor.getString(4) ?: "image/jpeg", cursor.getLong(2), cursor.getLong(3), date))
                }
            }
        }.orEmpty()
    }

    private fun captured(year: Int, month: Int, day: Int, hour: Int): Long =
        ZonedDateTime.of(year, month, day, hour, 0, 0, 0, ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

    private companion object {
        const val ARGUMENT = "seedPhotoWallUi"
    }
}
