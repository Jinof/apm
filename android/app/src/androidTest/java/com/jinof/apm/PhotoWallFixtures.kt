package com.jinof.apm

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore.Images.Media
import java.io.Closeable
import java.security.MessageDigest
import java.util.UUID

internal fun Context.fixtureHash(uri: Uri): String {
    val digest = MessageDigest.getInstance("SHA-256")
    requireNotNull(contentResolver.openInputStream(uri)).use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** Own only the MediaStore rows created by this test, including any partially written PNG. */
internal class PhotoWallFixtures(private val context: Context) : Closeable {
    private val resolver = context.contentResolver
    private val created = mutableListOf<Uri>()
    private val photos = mutableListOf<ScannedPhoto>()

    fun png(color: Int, date: Long?, width: Int = 80, height: Int = 80): ScannedPhoto {
        val id = UUID.randomUUID().toString()
        val name = "apm-test-$id.png"
        val uri = requireNotNull(resolver.insert(Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(Media.DISPLAY_NAME, name)
            put(Media.MIME_TYPE, "image/png")
            put(Media.RELATIVE_PATH, "Pictures/APM-Test")
            put(Media.IS_PENDING, 1)
        }))
        created.add(uri)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            // Give the fixture a unique identity without changing its center color.
            id.forEachIndexed { index, char -> bitmap.setPixel(index, height - 1, Color.rgb(char.code, 0, 255)) }
            requireNotNull(resolver.openOutputStream(uri)).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        resolver.update(uri, ContentValues().apply { put(Media.IS_PENDING, 0) }, null, null)
        val bytes = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
        return ScannedPhoto(uri.toString(), ContentUris.parseId(uri), context.fixtureHash(uri), name,
            "image/png", bytes, System.currentTimeMillis() / 1000L, date).also { photos.add(it) }
    }

    override fun close() {
        try {
            ApmDatabase(context).use { db -> photos.forEach { db.removeTestPhoto(it.photoId, it.uri) } }
        } finally {
            created.forEach { resolver.delete(it, null, null) }
        }
    }
}
