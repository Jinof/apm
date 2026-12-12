package com.jinof.apm

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// Leave room below the 999-parameter limit on older Android SQLite versions.
internal const val CATALOG_BATCH_SIZE = 800

private fun Collection<String>.placeholders() = joinToString(",") { "?" }

// The wall, viewer, search and heatmap must choose the same readable URI for each content ID.
internal fun chosenLocations(ids: List<String>? = null): String {
    val filter = ids?.let { "AND photo_id IN (${it.placeholders()})" }.orEmpty()
    return """
        FROM (
            SELECT MIN(uri) AS uri FROM media_locations
            WHERE accessible = 1 $filter GROUP BY photo_id
        ) chosen JOIN media_locations l ON l.uri = chosen.uri
    """
}

private const val LOCATION_COLUMNS = "l.photo_id, l.uri, l.display_name, l.date_taken_millis"
private const val CAPTURE_ORDER = "ORDER BY l.date_taken_millis DESC, l.photo_id"
internal const val MEDIA_URI = "content://media/%/images/media/%"
private val marker = Regex("(?<![A-Z0-9])(?:PET[1-9][0-9]*|P[1-9][0-9]*)(?![A-Z0-9])")

private inline fun <T> SQLiteDatabase.rows(
    sql: String, args: Array<String>? = null, read: Cursor.() -> T,
): List<T> = rawQuery(sql, args).use { cursor ->
    buildList { while (cursor.moveToNext()) add(cursor.read()) }
}

private fun SQLiteDatabase.count(sql: String) = DatabaseUtils.longForQuery(this, sql, null).toInt()

class ApmDatabase(
    context: Context,
    databaseName: String = "apm-android.sqlite3",
) : SQLiteOpenHelper(context, databaseName, null, 9) {
    private val heatmap = CatalogHeatmap()

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE photo_assets (
                photo_id TEXT PRIMARY KEY CHECK(length(photo_id) = 64),
                media_type TEXT NOT NULL,
                byte_size INTEGER NOT NULL CHECK(byte_size >= 0),
                discovered_at TEXT NOT NULL
            )
        """)
        db.execSQL("""
            CREATE TABLE media_locations (
                uri TEXT PRIMARY KEY,
                media_store_id INTEGER NOT NULL,
                photo_id TEXT NOT NULL REFERENCES photo_assets(photo_id),
                display_name TEXT NOT NULL,
                byte_size INTEGER NOT NULL CHECK(byte_size >= 0),
                modified_seconds INTEGER NOT NULL,
                date_taken_millis INTEGER,
                accessible INTEGER NOT NULL CHECK(accessible IN (0, 1)),
                last_seen_at TEXT NOT NULL
            )
        """)
        db.execSQL("CREATE INDEX media_locations_photo ON media_locations(photo_id, accessible)")
        db.execSQL("""
            CREATE TABLE photo_annotations (
                annotation_id INTEGER PRIMARY KEY AUTOINCREMENT,
                photo_id TEXT NOT NULL REFERENCES photo_assets(photo_id),
                caption TEXT NOT NULL,
                tags_json TEXT NOT NULL,
                facets_json TEXT NOT NULL,
                visible_text TEXT NOT NULL,
                recognized_subjects_json TEXT NOT NULL DEFAULT '[]',
                subject_mentions_json TEXT NOT NULL DEFAULT '[]',
                provider TEXT NOT NULL,
                model_name TEXT NOT NULL,
                prompt_version TEXT NOT NULL,
                created_at TEXT NOT NULL,
                search_text TEXT NOT NULL
            )
        """)
        db.execSQL("CREATE INDEX photo_annotations_latest ON photo_annotations(photo_id, annotation_id DESC)")
        db.execSQL("CREATE INDEX photo_annotations_provenance ON photo_annotations(photo_id, provider, model_name, prompt_version)")
        createArchive(db, pet = false)
        createArchive(db, pet = true)
        createAnnotationSelectionTable(db)
        createVisualSimilarityTables(db)
        CatalogHeatmap.createSchema(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE photo_annotations ADD COLUMN recognized_subjects_json TEXT NOT NULL DEFAULT '[]'")
        }
        if (oldVersion < 3) createArchive(db, pet = false)
        if (oldVersion < 4) createAnnotationSelectionTable(db)
        if (oldVersion in 3..4) {
            db.execSQL("ALTER TABLE photo_faces ADD COLUMN pipeline_version TEXT NOT NULL DEFAULT 'legacy-single-scale'")
        }
        if (oldVersion < 6) {
            if (tableExists(db, "photo_annotations")) {
                db.execSQL("ALTER TABLE photo_annotations ADD COLUMN subject_mentions_json TEXT NOT NULL DEFAULT '[]'")
            }
            createArchive(db, pet = true)
        }
        if (oldVersion < 7) {
            createVisualSimilarityTables(db)
        } else if (oldVersion < 8) {
            // SQLiteOpenHelper runs upgrades in a transaction. Preserve every retained
            // vector and its original provenance; only the retired grid columns go away.
            createVisualFeatureTable(db, "photo_visual_features_without_grid")
            db.execSQL("""
                INSERT INTO photo_visual_features_without_grid
                    (photo_id, global_embedding, embedding_dimension, model_name, pipeline_version, indexed_at)
                SELECT photo_id, global_embedding, embedding_dimension, model_name, pipeline_version, indexed_at
                FROM photo_visual_features
            """)
            db.execSQL("DROP TABLE photo_visual_features")
            db.execSQL("ALTER TABLE photo_visual_features_without_grid RENAME TO photo_visual_features")
            db.execSQL("CREATE INDEX photo_visual_features_pipeline ON photo_visual_features(model_name, pipeline_version)")
        }
        if (oldVersion < 9) CatalogHeatmap.createSchema(db)
    }

    private fun createAnnotationSelectionTable(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS annotation_selection (
                photo_id TEXT PRIMARY KEY REFERENCES photo_assets(photo_id) ON DELETE CASCADE,
                selected_at TEXT NOT NULL
            )
        """)
    }

    private fun tableExists(db: SQLiteDatabase, name: String): Boolean = db.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
        arrayOf(name),
    ).use { it.moveToFirst() }

    // Keep the original v3/v6 table layouts (including column order) for legacy archives.
    private fun createArchive(db: SQLiteDatabase, pet: Boolean) {
        val kind = if (pet) "pet" else "face"
        val identities = if (pet) "pet_identities" else "person_identities"
        val templates = "${kind}_templates"
        val observations = "photo_${kind}s"
        val version = if (pet) "pipeline_version" else "model_name"
        val species = if (pet) "species TEXT NOT NULL CHECK(species IN ('cat', 'dog'))," else ""
        val templateKeys = if (pet) "identity_id, species, model_name" else "identity_id, model_name"
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS $identities (
                identity_id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL COLLATE NOCASE UNIQUE CHECK(length(trim(name)) BETWEEN 1 AND 40),
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS $templates (
                template_id INTEGER PRIMARY KEY AUTOINCREMENT,
                identity_id INTEGER NOT NULL REFERENCES $identities(identity_id) ON DELETE CASCADE,
                $species
                embedding BLOB NOT NULL,
                embedding_dimension INTEGER NOT NULL CHECK(embedding_dimension > 0),
                model_name TEXT NOT NULL,
                source_photo_id TEXT REFERENCES photo_assets(photo_id),
                bounding_box_json TEXT NOT NULL,
                created_at TEXT NOT NULL
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS ${templates}_identity ON $templates($templateKeys)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS photo_${kind}_index (
                photo_id TEXT NOT NULL REFERENCES photo_assets(photo_id),
                $version TEXT NOT NULL,
                detector_name TEXT NOT NULL,
                ${kind}_count INTEGER NOT NULL CHECK(${kind}_count >= 0),
                indexed_at TEXT NOT NULL,
                PRIMARY KEY (photo_id, $version)
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS $observations (
                ${kind}_id INTEGER PRIMARY KEY AUTOINCREMENT,
                photo_id TEXT NOT NULL REFERENCES photo_assets(photo_id),
                ${kind}_index INTEGER NOT NULL CHECK(${kind}_index >= 0),
                $species
                embedding BLOB NOT NULL,
                embedding_dimension INTEGER NOT NULL CHECK(embedding_dimension > 0),
                bounding_box_json TEXT NOT NULL,
                detector_score REAL NOT NULL CHECK(detector_score >= 0 AND detector_score <= 1),
                model_name TEXT NOT NULL,
                pipeline_version TEXT NOT NULL,
                match_state TEXT NOT NULL CHECK(match_state IN ('matched', 'unknown')),
                matched_identity_id INTEGER REFERENCES $identities(identity_id) ON DELETE SET NULL,
                similarity REAL,
                threshold REAL NOT NULL,
                indexed_at TEXT NOT NULL,
                UNIQUE(photo_id, ${kind}_index, model_name),
                CHECK(
                    (match_state = 'matched' AND matched_identity_id IS NOT NULL AND similarity >= threshold)
                    OR (match_state = 'unknown' AND matched_identity_id IS NULL)
                )
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS ${observations}_photo ON $observations(photo_id, model_name)")
        db.execSQL("CREATE INDEX IF NOT EXISTS ${observations}_identity ON $observations(matched_identity_id, match_state)")
    }

    private fun createVisualFeatureTable(db: SQLiteDatabase, tableName: String = "photo_visual_features") {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS $tableName (
                photo_id TEXT PRIMARY KEY REFERENCES photo_assets(photo_id) ON DELETE CASCADE,
                global_embedding BLOB NOT NULL,
                embedding_dimension INTEGER NOT NULL CHECK(embedding_dimension > 0),
                model_name TEXT NOT NULL,
                pipeline_version TEXT NOT NULL,
                indexed_at TEXT NOT NULL
            )
        """)
    }

    private fun createVisualSimilarityTables(db: SQLiteDatabase) {
        createVisualFeatureTable(db)
        db.execSQL("CREATE INDEX IF NOT EXISTS photo_visual_features_pipeline ON photo_visual_features(model_name, pipeline_version)")
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS photo_general_subjects (
                subject_id INTEGER PRIMARY KEY AUTOINCREMENT,
                photo_id TEXT NOT NULL REFERENCES photo_assets(photo_id) ON DELETE CASCADE,
                subject_index INTEGER NOT NULL CHECK(subject_index >= 0),
                category TEXT NOT NULL,
                embedding BLOB NOT NULL,
                embedding_dimension INTEGER NOT NULL CHECK(embedding_dimension > 0),
                bounding_box_json TEXT NOT NULL,
                detector_score REAL NOT NULL CHECK(detector_score >= 0 AND detector_score <= 1),
                detector_name TEXT NOT NULL,
                model_name TEXT NOT NULL,
                pipeline_version TEXT NOT NULL,
                indexed_at TEXT NOT NULL,
                UNIQUE(photo_id, subject_index, pipeline_version)
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS photo_general_subjects_photo ON photo_general_subjects(photo_id, pipeline_version)")
    }

    @Synchronized
    internal fun knownLocations(uris: List<String>): Map<String, KnownLocation> = buildMap {
        for (batch in uris.chunked(CATALOG_BATCH_SIZE)) {
            val sql = "SELECT uri, photo_id, byte_size, modified_seconds FROM media_locations WHERE uri IN (${batch.placeholders()})"
            readableDatabase.rawQuery(sql, batch.toTypedArray()).use { c ->
                while (c.moveToNext()) put(c.getString(0), KnownLocation(c.getString(1), c.getLong(2), c.getLong(3)))
            }
        }
    }

    @Synchronized
    fun replaceVisibleSnapshot(photos: List<ScannedPhoto>): Int = writableDatabase.transaction {
        heatmap.track(this, null) {
            execSQL("UPDATE media_locations SET accessible = 0 WHERE accessible = 1 AND uri LIKE '$MEDIA_URI'")
            writePhotos(photos)
            count("SELECT COUNT(*) FROM media_locations WHERE accessible = 0")
        }
    }

    @Synchronized
    fun upsertAccessiblePhotos(photos: List<ScannedPhoto>, unavailableUris: List<String> = emptyList()): Set<String> {
        if (photos.isEmpty() && unavailableUris.isEmpty()) return emptySet()
        return writableDatabase.transaction {
            val ids = photos.mapTo(mutableSetOf(), ScannedPhoto::photoId)
            // URI reuse may remove the previous content identity as well as adding the new one.
            val uris = photos.mapTo(mutableSetOf(), ScannedPhoto::uri)
            for (batch in (uris + unavailableUris).chunked(CATALOG_BATCH_SIZE)) {
                val sql = "SELECT photo_id FROM media_locations WHERE uri IN (${batch.placeholders()})"
                rawQuery(sql, batch.toTypedArray()).use { c ->
                    while (c.moveToNext()) ids.add(c.getString(0))
                }
            }
            heatmap.track(this, ids) {
                for (batch in unavailableUris.chunked(CATALOG_BATCH_SIZE)) {
                    execSQL("UPDATE media_locations SET accessible = 0 WHERE uri IN (${batch.placeholders()})", batch.toTypedArray())
                }
                writePhotos(photos)
                compileStatement("INSERT OR IGNORE INTO picker_locations(uri) VALUES(?)").use { insert ->
                    for (uri in uris) {
                        insert.bindString(1, uri)
                        insert.executeInsert()
                    }
                }
            }
            ids
        }
    }

    @Synchronized
    internal fun accessiblePickerUris(): List<String> = readableDatabase.rows(
        "SELECT p.uri FROM picker_locations p JOIN media_locations m ON m.uri = p.uri WHERE m.accessible = 1",
    ) { getString(0) }

    private fun SQLiteDatabase.writePhotos(photos: List<ScannedPhoto>) {
        if (photos.isEmpty()) return
        val now = Instant.now().toString()
        val locationSql = """
            INSERT OR REPLACE INTO media_locations
              (uri, media_store_id, photo_id, display_name, byte_size, modified_seconds, date_taken_millis, accessible, last_seen_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?)
        """
        compileStatement("INSERT OR IGNORE INTO photo_assets(photo_id, media_type, byte_size, discovered_at) VALUES (?, ?, ?, ?)").use { asset ->
            compileStatement(locationSql).use { location ->
                asset.bindString(4, now)
                location.bindString(8, now)
                for (photo in photos) {
                    asset.bindString(1, photo.photoId)
                    asset.bindString(2, photo.mediaType)
                    asset.bindLong(3, photo.byteSize)
                    asset.executeInsert()
                    location.bindString(1, photo.uri)
                    location.bindLong(2, photo.mediaStoreId)
                    location.bindString(3, photo.photoId)
                    location.bindString(4, photo.displayName)
                    location.bindLong(5, photo.byteSize)
                    location.bindLong(6, photo.modifiedSeconds)
                    if (photo.dateTakenMillis == null) location.bindNull(7) else location.bindLong(7, photo.dateTakenMillis)
                    location.executeInsert()
                }
            }
        }
    }

    @Synchronized
    fun replaceAnnotationSelection(photoIds: Collection<String>) = writableDatabase.transaction {
        delete("annotation_selection", null, null)
        compileStatement("INSERT INTO annotation_selection(photo_id, selected_at) VALUES (?, ?)").use { insert ->
            insert.bindString(2, Instant.now().toString())
            for (id in photoIds.distinct()) {
                insert.bindString(1, id)
                insert.executeInsert()
            }
        }
    }

    @Synchronized
    fun annotationSelectionCount(): Int = readableDatabase.count("""
        SELECT COUNT(*) FROM annotation_selection s
        WHERE EXISTS (SELECT 1 FROM media_locations l WHERE l.photo_id = s.photo_id AND l.accessible = 1)
    """)

    @Synchronized
    fun accessibleCount(): Int =
        readableDatabase.count("SELECT COUNT(DISTINCT photo_id) FROM media_locations WHERE accessible = 1")

    fun pendingAllPhotos(modelName: String, promptVersion: String) = pendingAllPhotos(modelName, listOf(promptVersion))

    fun pendingSelectedPhotos(modelName: String, promptVersion: String) =
        pendingSelectedPhotos(modelName, listOf(promptVersion))

    fun pendingAllPhotos(modelName: String, promptVersions: List<String>, protocol: ApiProtocol = ApiProtocol.CHAT) =
        pendingPhotos(modelName, promptVersions, protocol, selected = false)

    fun pendingSelectedPhotos(modelName: String, promptVersions: List<String>, protocol: ApiProtocol = ApiProtocol.CHAT) =
        pendingPhotos(modelName, promptVersions, protocol, selected = true)

    @Synchronized
    private fun pendingPhotos(model: String, versions: List<String>, protocol: ApiProtocol, selected: Boolean): List<PendingPhoto> {
        require(versions.isNotEmpty())
        val join = if (selected) "JOIN annotation_selection s ON s.photo_id = l.photo_id" else ""
        val order = if (selected) "MIN(s.selected_at), l.photo_id"
            else "COALESCE(MAX(l.date_taken_millis), MAX(l.modified_seconds) * 1000) DESC"
        val sql = """
            SELECT l.photo_id, MIN(l.uri), MIN(l.display_name)
            FROM media_locations l $join
            WHERE l.accessible = 1 AND NOT EXISTS (
                SELECT 1 FROM photo_annotations a
                WHERE a.photo_id = l.photo_id AND a.provider = ? AND a.model_name = ?
                  AND a.prompt_version IN (${versions.placeholders()})
            )
            GROUP BY l.photo_id ORDER BY $order
        """
        return readableDatabase.rows(sql, (listOf(protocol.id, model) + versions).toTypedArray()) {
            PendingPhoto(getString(0), getString(1), getString(2))
        }
    }

    @Synchronized
    fun insertAnnotation(
        photoId: String, annotation: PhotoAnnotation, modelName: String, promptVersion: String,
        protocol: ApiProtocol = ApiProtocol.CHAT, createdAt: String = Instant.now().toString(),
    ): Long {
        val valid = FacetRules.validate(annotation.copy(recognizedSubjects = emptyList()))
        val serialized = AnnotationContract.validatedJson(valid)
        val values = ContentValues().apply {
            put("photo_id", photoId)
            put("caption", valid.caption)
            put("tags_json", serialized.getJSONArray("tags").toString())
            put("facets_json", serialized.getJSONObject("facets").toString())
            put("visible_text", valid.visibleText)
            put("recognized_subjects_json", "[]")
            put("subject_mentions_json", serialized.getJSONArray("subject_mentions").toString())
            put("provider", protocol.id)
            put("model_name", modelName)
            put("prompt_version", promptVersion)
            put("created_at", createdAt)
            put("search_text", FacetRules.validatedSearchText(valid))
        }
        return writableDatabase.insertOrThrow("photo_annotations", null, values)
    }

    @Synchronized
    fun insertAnnotationGroup(
        annotations: List<Pair<String, PhotoAnnotation>>, modelName: String, promptVersion: String,
        protocol: ApiProtocol = ApiProtocol.CHAT,
    ): String = writableDatabase.transaction {
        require(annotations.size in 1..8 && annotations.distinctBy { it.first }.size == annotations.size)
        val createdAt = Instant.now().toString()
        for ((id, annotation) in annotations) insertAnnotation(id, annotation, modelName, promptVersion, protocol, createdAt)
        createdAt
    }

    @Synchronized
    internal fun preparedHeatmap(
        zone: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zone),
    ): PreparedHeatmap = heatmap.prepare(writableDatabase, zone, today)

    @Synchronized
    internal fun viewerPhotos(): List<PhotoViewerItem> = readableDatabase.rows(
        "SELECT $LOCATION_COLUMNS ${chosenLocations()} $CAPTURE_ORDER",
    ) { PhotoViewerItem(getString(0), getString(1), getString(2), captureTime()) }

    @Synchronized
    fun galleryPhotos(): List<GalleryPhotoCard> = galleryRows()

    @Synchronized
    internal fun galleryPhotos(ids: Set<String>): List<GalleryPhotoCard> =
        ids.chunked(CATALOG_BATCH_SIZE).flatMap { galleryRows(ids = it) }

    private fun Cursor.captureTime(): Long? = if (isNull(3)) null else getLong(3)

    private fun galleryRows(ids: List<String>? = null): List<GalleryPhotoCard> {
        // The (photo_id, annotation_id DESC) index finds a single latest row per chosen location.
        val source = """
            ${chosenLocations(ids)}
            LEFT JOIN photo_annotations a ON a.annotation_id = (
                SELECT annotation_id FROM photo_annotations WHERE photo_id = l.photo_id ORDER BY annotation_id DESC LIMIT 1
            )
            $CAPTURE_ORDER
        """
        return readCards(source, ids?.toTypedArray())
    }

    private fun readCards(source: String, args: Array<String>?): List<GalleryPhotoCard> {
        val sql = """
            SELECT $LOCATION_COLUMNS, a.caption, a.tags_json, a.facets_json, a.visible_text,
                   a.subject_mentions_json, a.recognized_subjects_json, a.model_name, a.prompt_version, a.created_at
            $source
        """
        val cards = readableDatabase.rows(sql, args) {
            GalleryPhotoCard(
                getString(0), getString(1), getString(2), captureTime(),
                if (isNull(4)) null else storedAnnotation(), getString(10), getString(11), getString(12),
            )
        }
        return resolveLegacySubjects(cards)
    }

    private fun Cursor.storedAnnotation(): PhotoAnnotation {
        val value = JSONObject()
            .put("caption", getString(4))
            .put("tags", JSONArray(getString(5)))
            .put("facets", JSONObject(getString(6)))
            .put("visible_text", getString(7))
        val mentions = JSONArray(getString(8))
        if (mentions.length() > 0) value.put("subject_mentions", mentions)
        else value.put("recognized_subjects", JSONArray(getString(9)))
        return AnnotationContract.parse(value)
    }

    @Synchronized
    fun search(query: String, limit: Int = 100): List<PhotoCard> {
        require(limit in 1..500)
        val term = query.trim().lowercase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        val filter = if (term.isEmpty()) "" else """
            AND (a.search_text LIKE ? ESCAPE '\'
                OR ${legacyMatch("photo_faces", "person_identities")}
                OR ${legacyMatch("photo_pets", "pet_identities")})
        """
        // Search starts with the latest annotations and looks up a readable URI only for hits.
        val source = """
            FROM photo_annotations a JOIN media_locations l ON l.uri = (
                SELECT MIN(uri) FROM media_locations WHERE accessible = 1 AND photo_id = a.photo_id
            )
            WHERE a.annotation_id IN (SELECT MAX(annotation_id) FROM photo_annotations GROUP BY photo_id)
            $filter
            ORDER BY COALESCE(l.date_taken_millis, l.modified_seconds * 1000) DESC, a.annotation_id DESC
            LIMIT $limit
        """
        val args = if (term.isEmpty()) null else Array(3) { "%$term%" }
        return readCards(source, args).map { card ->
            val annotation = checkNotNull(card.annotation)
            PhotoCard(card.photoId, card.uri, card.displayName, annotation.caption, annotation,
                checkNotNull(card.modelName), checkNotNull(card.promptVersion), checkNotNull(card.annotatedAt), card.dateTakenMillis)
        }
    }

    private fun legacyMatch(table: String, identities: String) = """
        a.photo_id IN (
            SELECT o.photo_id FROM $table o JOIN $identities i ON i.identity_id = o.matched_identity_id
            WHERE o.match_state = 'matched' AND lower(i.name) LIKE ? ESCAPE '\'
        )
    """

    // Read only the legacy observations that have markers, two queries per batch instead of per photo.
    private fun resolveLegacySubjects(cards: List<GalleryPhotoCard>): List<GalleryPhotoCard> {
        val ids = cards.mapNotNull { if (it.annotation?.subjectMentions.isNullOrEmpty()) null else it.photoId }
        if (ids.isEmpty()) return cards
        val labels = mutableMapOf<String, MutableMap<String, String>>()
        val subjects = mutableMapOf<String, MutableList<RecognizedSubject>>()
        fun read(table: String, identities: String, index: String, prefix: String, kind: String, model: String) {
            for (batch in ids.chunked(CATALOG_BATCH_SIZE)) {
                val sql = """
                    SELECT o.photo_id, o.$index, i.name FROM $table o
                    LEFT JOIN $identities i ON i.identity_id = o.matched_identity_id
                    WHERE o.model_name = ? AND o.photo_id IN (${batch.placeholders()})
                    ORDER BY o.photo_id, o.$index
                """
                readableDatabase.rawQuery(sql, (listOf(model) + batch).toTypedArray()).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val number = c.getInt(1) + 1
                        val name = c.getString(2)
                        labels.getOrPut(id) { mutableMapOf() }["$prefix$number"] = name ?: "$kind$number"
                        if (name != null) subjects.getOrPut(id) { mutableListOf() }.add(RecognizedSubject(name, kind))
                    }
                }
            }
        }
        read("photo_faces", "person_identities", "face_index", "P", "人物", "opencv-sface-2021dec@0ba9fbfa01b5")
        read("photo_pets", "pet_identities", "pet_index", "PET", "宠物", "litert-mobilenet-v3-small-float32-imagenet")
        return cards.map { card ->
            val names = labels[card.photoId] ?: return@map card
            val annotation = checkNotNull(card.annotation)
            fun substitute(text: String) = marker.replace(text) { names[it.value] ?: it.value }
            card.copy(annotation = FacetRules.validate(annotation.copy(
                caption = substitute(annotation.caption),
                subjectMentions = annotation.subjectMentions.map { it.copy(description = substitute(it.description)) },
                recognizedSubjects = subjects[card.photoId].orEmpty().distinctBy { "${it.kind}:${it.name.lowercase()}" },
            )))
        }
    }
}
