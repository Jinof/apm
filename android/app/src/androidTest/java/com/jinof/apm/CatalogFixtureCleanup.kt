package com.jinof.apm

/** Removing a fixture must also remove its contribution to the persisted daily counts. */
internal fun ApmDatabase.removeTestPhoto(photoId: String, uri: String) {
    val db = writableDatabase
    val id = arrayOf(photoId)
    db.beginTransaction()
    try {
        CatalogHeatmap().track(db, setOf(photoId)) {
            if (db.delete("media_locations", "photo_id = ? AND uri = ?", arrayOf(photoId, uri)) > 0) {
                db.delete("picker_locations", "uri = ?", arrayOf(uri))
            }
            val hasOtherLocation = db.rawQuery("SELECT 1 FROM media_locations WHERE photo_id = ? LIMIT 1", id)
                .use { it.moveToFirst() }
            if (!hasOtherLocation) {
                for (table in listOf("annotation_selection", "photo_annotations", "photo_faces", "photo_face_index", "photo_assets")) {
                    db.delete(table, "photo_id = ?", id)
                }
            }
        }
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}
