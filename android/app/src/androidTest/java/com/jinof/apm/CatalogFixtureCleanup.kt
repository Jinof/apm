package com.jinof.apm

import androidx.core.database.sqlite.transaction

/** Removing a fixture must also remove its contribution to the persisted daily counts. */
internal fun ApmDatabase.removeTestPhoto(photoId: String, uri: String) {
    writableDatabase.transaction {
        val id = arrayOf(photoId)
        CatalogHeatmap().track(this, setOf(photoId)) {
            if (delete("media_locations", "photo_id = ? AND uri = ?", arrayOf(photoId, uri)) > 0) {
                delete("picker_locations", "uri = ?", arrayOf(uri))
            }
            val hasOtherLocation = rawQuery("SELECT 1 FROM media_locations WHERE photo_id = ? LIMIT 1", id)
                .use { it.moveToFirst() }
            if (!hasOtherLocation) {
                for (table in listOf("annotation_selection", "photo_annotations", "photo_faces", "photo_face_index", "photo_assets")) {
                    delete(table, "photo_id = ?", id)
                }
            }
        }
    }
}
