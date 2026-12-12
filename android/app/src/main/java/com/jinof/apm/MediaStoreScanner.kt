package com.jinof.apm

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media as Images
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.security.MessageDigest

private typealias ScanProgress = (processed: Int, total: Int, name: String) -> Unit

class MediaStoreScanner(context: Context, private val database: ApmDatabase) {
    private val resolver = context.contentResolver
    private val collection = Images.getContentUri(MediaStore.VOLUME_EXTERNAL)

    private data class Source(
        val uri: Uri, val id: Long, val name: String, val size: Long,
        val modified: Long, val taken: Long?, val type: String? = null,
    )

    fun scan(onProgress: ScanProgress): ScanReport {
        val fields = arrayOf(Images._ID, Images.DISPLAY_NAME, Images.MIME_TYPE, Images.SIZE, Images.DATE_MODIFIED, Images.DATE_TAKEN)
        val cursor = resolver.query(collection, fields, null, null, "${Images.DATE_TAKEN} DESC")
            ?: error("系统没有返回可读取的 MediaStore 游标")
        return scanSnapshot(cursor, onProgress)
    }

    internal fun scanSnapshot(cursor: Cursor, onProgress: ScanProgress): ScanReport {
        val scan = cursor.use { c ->
            val result = Scan(c.count, onProgress)
            val id = c.getColumnIndexOrThrow(Images._ID)
            val name = c.getColumnIndexOrThrow(Images.DISPLAY_NAME)
            val type = c.getColumnIndexOrThrow(Images.MIME_TYPE)
            val size = c.getColumnIndexOrThrow(Images.SIZE)
            val modified = c.getColumnIndexOrThrow(Images.DATE_MODIFIED)
            val taken = c.getColumnIndexOrThrow(Images.DATE_TAKEN)
            val sources = sequence {
                while (c.moveToNext()) {
                    val row = c.getLong(id)
                    yield(Source(
                        ContentUris.withAppendedId(collection, row), row, c.getString(name) ?: "照片-$row",
                        c.getLong(size).coerceAtLeast(0), c.getLong(modified).coerceAtLeast(0),
                        if (c.isNull(taken)) null else c.getLong(taken), c.getString(type) ?: "image/unknown",
                    ))
                }
            }
            for (batch in sources.chunked(CATALOG_BATCH_SIZE)) {
                val known = database.knownLocations(batch.map { it.uri.toString() })
                for (source in batch) result.add(source, known[source.uri.toString()])
            }
            result
        }
        return scan.report(database.replaceVisibleSnapshot(scan.photos))
    }

    fun scanSelected(uris: List<Uri>, onProgress: ScanProgress): SelectedScanReport {
        val unique = uris.distinct()
        val result = Scan(unique.size, onProgress)
        unique.forEachIndexed { index, uri -> result.add(selectedMetadata(uri, index)) }
        val affected = database.upsertAccessiblePhotos(result.photos, result.unavailable)
        return SelectedScanReport(
            result.report(result.unavailable.size), result.photos.map(ScannedPhoto::photoId).distinct(), affected,
        )
    }

    private inner class Scan(private val total: Int, private val progress: ScanProgress) {
        val photos = mutableListOf<ScannedPhoto>()
        val unavailable = mutableListOf<String>()
        private val errors = mutableListOf<String>()
        private val digest = MessageDigest.getInstance("SHA-256")
        private val buffer = ByteArray(64 * 1024)
        private var processed = 0
        private var reused = 0

        fun report(inaccessible: Int) = ScanReport(photos.size, processed - reused, reused, inaccessible, errors)

        // Only the full MediaStore scan supplies a prior fingerprint. Picker grants always rehash.
        fun add(source: Source, known: KnownLocation? = null) = with(source) {
            progress(++processed, total, name)
            try {
                val hash = if (known != null && known.byteSize == size && known.modifiedSeconds == modified) {
                    reused++
                    known.photoId
                } else sha256(uri)
                val mime = type ?: resolver.getType(uri) ?: "image/unknown"
                photos += ScannedPhoto(uri.toString(), id, hash, name, mime, size, modified, taken)
            } catch (error: Exception) {
                if (type == null && (error is SecurityException || (error is FileNotFoundException && missingPickerRow(uri)))) {
                    unavailable += uri.toString()
                }
                errors += "$name：${error.message ?: error.javaClass.simpleName}"
            }
        }

        @OptIn(ExperimentalStdlibApi::class)
        private fun sha256(uri: Uri): String {
            digest.reset()
            val input = resolver.openInputStream(uri) ?: error("无法读取照片内容")
            input.use {
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().toHexString()
        }
    }

    // A provider can be temporarily offline. Only an explicit missing row or denied grant removes a location.
    private fun missingPickerRow(uri: Uri): Boolean = try {
        if (uri.authority == MediaStore.AUTHORITY && "com.android.providers.media.photopicker" in uri.pathSegments) {
            // Local picker metadata can outlive its image. Only local providers get a descriptor check.
            try {
                resolver.openFileDescriptor(uri, "r")?.close()
                false
            } catch (_: FileNotFoundException) {
                true
            }
        } else {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { !it.moveToFirst() } ?: false
        }
    } catch (_: SecurityException) {
        true
    } catch (_: Exception) {
        false
    }

    fun reconcilePickerAccess(): Set<String> {
        val unavailable = database.accessiblePickerUris().filter { missingPickerRow(Uri.parse(it)) }
        return database.upsertAccessiblePhotos(emptyList(), unavailable)
    }

    private fun selectedMetadata(uri: Uri, index: Int): Source {
        val fallback = "所选照片-${index + 1}"
        var name = fallback
        var size = 0L
        var modified = 0L
        var taken: Long? = null
        fun Cursor.column(field: String) = getColumnIndex(field).takeIf { it >= 0 && !isNull(it) }
        fun read(fields: Array<String>?) {
            runCatching {
                resolver.query(uri, fields, null, null, null)?.use { c ->
                    if (!c.moveToFirst()) return@use
                    c.column(OpenableColumns.DISPLAY_NAME)?.let { name = c.getString(it) }
                    c.column(OpenableColumns.SIZE)?.let { size = c.getLong(it).coerceAtLeast(0) }
                    c.column(Images.DATE_MODIFIED)?.let { modified = c.getLong(it).coerceAtLeast(0) }
                    c.column(Images.DATE_TAKEN)?.let { taken = c.getLong(it).takeIf { time -> time > 0 } }
                }
            }
        }
        // A picker's default projection may supply DATE_TAKEN without supporting DATE_MODIFIED.
        read(null)
        if (name == fallback || size == 0L) read(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        if (size == 0L) size = runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.coerceAtLeast(0) } ?: 0L
        }.getOrDefault(0L)
        val id = uri.lastPathSegment?.toLongOrNull() ?: (uri.toString().hashCode().toLong() and Long.MAX_VALUE)
        return Source(uri, id, name, size, modified, taken)
    }
}
