package com.jinof.apm

import android.content.Context
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.MediaStore.Images.Media as Images
import android.util.Base64
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.system.measureNanoTime

@RunWith(AndroidJUnit4::class)
class ApmDatabaseTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val names = mutableListOf<String>()

    @After
    fun cleanup() {
        names.forEach(context::deleteDatabase)
    }

    @Test fun annotationProvenanceAndPendingWorkFollowTheSelectedProtocol() {
        ApmDatabase(context, databaseName("provider-provenance")).use { db ->
            val photo = scannedPhoto(1)
            val versions = BatchAnnotationContract.compatiblePromptVersions
            db.upsertAccessiblePhotos(listOf(photo))
            db.replaceAnnotationSelection(listOf(photo.photoId))
            for (protocol in listOf(ApiProtocol.CHAT, ApiProtocol.RESPONSES, ApiProtocol.MESSAGES)) {
                assertEquals(1, db.pendingSelectedPhotos("vision", versions, protocol).size)
                assertEquals(1, db.pendingAllPhotos("vision", versions, protocol).size)
                db.insertAnnotationGroup(listOf(photo.photoId to annotation("照片")), "vision", AnnotationContract.PROMPT_VERSION, protocol)
                assertTrue(db.pendingSelectedPhotos("vision", versions, protocol).isEmpty())
                assertTrue(db.pendingAllPhotos("vision", versions, protocol).isEmpty())
            }
            val stored = db.readableDatabase.rawQuery("SELECT DISTINCT provider FROM photo_annotations", null).use { cursor ->
                buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            assertEquals(ApiProtocol.entries.map { it.id }.toSet(), stored)
        }
    }

    @Test fun compatibleBatchAnnotationsAreSkippedAndGroupWritesAreAtomic() {
        ApmDatabase(context, databaseName("collage-atomic")).use { db ->
            val photos = (1..3).map(::scannedPhoto)
            db.upsertAccessiblePhotos(photos)
            db.replaceAnnotationSelection(photos.map { it.photoId })
            db.insertAnnotation(photos[0].photoId, annotation("单张历史"), "model", AnnotationContract.PROMPT_VERSION)
            db.insertAnnotation(photos[1].photoId, annotation("合图历史"), "model", BatchAnnotationContract.PROMPT_VERSION)
            assertEquals(listOf(photos[2].photoId), db.pendingAllPhotos("model", BatchAnnotationContract.compatiblePromptVersions).map { it.photoId })
            assertEquals(listOf(photos[2].photoId), db.pendingSelectedPhotos("model", BatchAnnotationContract.compatiblePromptVersions).map { it.photoId })
            val before = storedRows(db.readableDatabase)
            assertThrows(Exception::class.java) {
                db.insertAnnotationGroup(listOf(photos[2].photoId to annotation("不得部分写入"), "missing-photo" to annotation("失败")), "model", BatchAnnotationContract.PROMPT_VERSION)
            }
            assertEquals(before, storedRows(db.readableDatabase))
            assertEquals(listOf(photos[2].photoId), db.pendingAllPhotos("model", BatchAnnotationContract.compatiblePromptVersions).map { it.photoId })
            val group = photos.map { it.photoId to annotation("同批次") }
            val createdAt = db.insertAnnotationGroup(group, "model", BatchAnnotationContract.PROMPT_VERSION)
            assertEquals(List(photos.size) { createdAt }, db.galleryPhotos().map { it.annotatedAt })
        }
    }

    @Test
    fun selectedAnnotationScopeIsExactAndSelectionImportPreservesOtherPhotos() {
        ApmDatabase(context, databaseName("annotation-selection")).use { database ->
            val original = (1..3).map(::scannedPhoto)
            database.replaceVisibleSnapshot(original)
            val imported = scannedPhoto(4).copy(uri = "content://media/picker/media/4")
            database.upsertAccessiblePhotos(listOf(imported))

            database.replaceAnnotationSelection(listOf(original[0].photoId, imported.photoId))

            assertEquals(4, database.accessibleCount())
            assertEquals(2, database.annotationSelectionCount())
            assertEquals(
                setOf(original[0].photoId, imported.photoId),
                database.pendingSelectedPhotos("qwen3-vl:4b", AnnotationContract.PROMPT_VERSION)
                    .map(PendingPhoto::photoId)
                    .toSet(),
            )

            database.replaceAnnotationSelection(listOf(original[2].photoId))

            assertEquals(1, database.annotationSelectionCount())
            assertEquals(
                listOf(original[2].photoId),
                database.pendingSelectedPhotos("qwen3-vl:4b", AnnotationContract.PROMPT_VERSION)
                    .map(PendingPhoto::photoId),
            )
        }
    }

    @Test
    fun legacyProviderAnnotationRemainsReadableAndDoesNotSkipExternalApiAnnotation() {
        ApmDatabase(context, databaseName("annotation-provider")).use { database ->
            val photo = scannedPhoto(42)
            val model = "same-model-name"
            database.upsertAccessiblePhotos(listOf(photo))
            database.replaceAnnotationSelection(listOf(photo.photoId))
            val oldId = database.insertAnnotation(photo.photoId, annotation("旧服务标注"), model, AnnotationContract.PROMPT_VERSION)
            database.writableDatabase.execSQL(
                "UPDATE photo_annotations SET provider = 'ollama' WHERE annotation_id = ?",
                arrayOf(oldId),
            )
            assertEquals(listOf(photo.photoId), database.pendingAllPhotos(model, AnnotationContract.PROMPT_VERSION).map { it.photoId })
            assertEquals(listOf(photo.photoId), database.pendingSelectedPhotos(model, AnnotationContract.PROMPT_VERSION).map { it.photoId })
            assertEquals("旧服务标注", database.galleryPhotos().single().annotation?.caption)

            val newId = database.insertAnnotation(photo.photoId, annotation("外部 API 标注"), model, AnnotationContract.PROMPT_VERSION)
            assertTrue(newId > oldId)
            assertTrue(database.pendingAllPhotos(model, AnnotationContract.PROMPT_VERSION).isEmpty())
            assertTrue(database.pendingSelectedPhotos(model, AnnotationContract.PROMPT_VERSION).isEmpty())
            database.readableDatabase.rawQuery(
                "SELECT annotation_id, provider, caption FROM photo_annotations WHERE photo_id = ? ORDER BY annotation_id",
                arrayOf(photo.photoId),
            ).use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(oldId, cursor.getLong(0))
                assertEquals("ollama", cursor.getString(1))
                assertEquals("旧服务标注", cursor.getString(2))
                assertTrue(cursor.moveToNext())
                assertEquals(newId, cursor.getLong(0))
                assertEquals("openai-compatible", cursor.getString(1))
                assertEquals("外部 API 标注", cursor.getString(2))
            }
            assertEquals("外部 API 标注", database.galleryPhotos().single().annotation?.caption)
        }
    }

    @Test
    fun fullAnnotationScopeHasNoTwentyPhotoBatchCap() {
        ApmDatabase(context, databaseName("annotation-all")).use { database ->
            database.replaceVisibleSnapshot((1..25).map(::scannedPhoto))

            val pending = database.pendingAllPhotos("qwen3-vl:4b", AnnotationContract.PROMPT_VERSION)

            assertEquals(25, pending.size)
            assertEquals((1..25).map { scannedPhoto(it).photoId }.toSet(), pending.map(PendingPhoto::photoId).toSet())
        }
    }

    @Test
    fun photoWallIncludesAllDistinctAccessiblePhotosWithoutAnnotationOrSearchCap() {
        ApmDatabase(context, databaseName("photo-wall-all")).use { database ->
            val visible = (1..120).map(::scannedPhoto)
            val inaccessible = scannedPhoto(121)
            database.replaceVisibleSnapshot(visible + inaccessible)
            fun annotate(photo: ScannedPhoto, value: PhotoAnnotation) =
                database.insertAnnotation(photo.photoId, value, "qwen3-vl:4b", AnnotationContract.PROMPT_VERSION)
            annotate(visible.first(), annotation("旧标注").copy(tags = listOf("旧标签")))
            annotate(visible.first(), annotation("最新标注"))
            annotate(inaccessible, annotation("不可访问标注").copy(tags = listOf("不可访问标签")))
            val duplicateLocation = visible.first().copy(
                uri = "content://media/external/images/media/10001",
                mediaStoreId = 10_001,
                displayName = "duplicate-location.jpg",
            )
            database.replaceVisibleSnapshot(visible + duplicateLocation)

            val wall = database.galleryPhotos()

            assertEquals(120, wall.size)
            assertEquals(120, wall.map(GalleryPhotoCard::photoId).distinct().size)
            assertEquals(119, wall.count { it.annotation == null })
            assertEquals("最新标注", wall.single { it.photoId == visible.first().photoId }.annotation?.caption)
            assertEquals(listOf(TagCount("人物", 1)), countGalleryTags(wall))
            assertFalse(wall.any { it.photoId == inaccessible.photoId })
            assertEquals(wall.map { it.photoId }, database.viewerPhotos().map { it.photoId })
            assertTrue(database.search("旧标签").isEmpty())
            assertTrue(database.search("不可访问标签").isEmpty())
        }
    }

    @Test
    fun viewerProjectionMatchesGallery() {
        ApmDatabase(context, databaseName("viewer")).use { db ->
            val undated = scannedPhoto(1).copy(dateTakenMillis = null)
            val dated = scannedPhoto(2)
            val tied = scannedPhoto(3).copy(dateTakenMillis = dated.dateTakenMillis)
            val alias = dated.copy(uri = "content://z/2", dateTakenMillis = 1)
            db.replaceVisibleSnapshot(listOf(undated, tied, dated, alias))
            db.insertAnnotationGroup(listOf(
                dated.photoId to annotation("前景 10%_"),
                tied.photoId to annotation("前景 100点"),
                undated.photoId to annotation("前景 未知"),
            ), "model", "v1")
            val expected = listOf(dated, tied, undated).map { PhotoViewerItem(it.photoId, it.uri, it.displayName, it.dateTakenMillis) }
            assertEquals(expected, db.viewerFromGallery())
            assertEquals(expected, db.viewerPhotos())
            assertEquals(dated.photoId, db.search("%_").single().photoId)
            assertEquals(listOf(tied.photoId, dated.photoId), db.search("前景", 2).map { it.photoId })
            assertEquals(3, db.search("").size)
            db.writableDatabase.execSQL("UPDATE photo_annotations SET tags_json = 'invalid'")
            assertEquals(expected, db.viewerPhotos())
        }
        if (InstrumentationRegistry.getArguments().getString("apmBenchmark") == "true") benchmarkViewer()
    }

    private fun ApmDatabase.viewerFromGallery() = galleryPhotos().map {
        PhotoViewerItem(it.photoId, it.uri, it.displayName, it.dateTakenMillis)
    }

    private fun benchmarkViewer() {
        ApmDatabase(context, databaseName("benchmark")).use { db ->
            val photos = (1..2000).map(::scannedPhoto)
            db.replaceVisibleSnapshot(photos)
            val value = annotation("测试照片")
            repeat(3) { version ->
                for (group in photos.chunked(8)) db.insertAnnotationGroup(group.map { it.photoId to value }, "model", "v$version")
            }
            repeat(3) { assertEquals(db.viewerFromGallery(), db.viewerPhotos()) }
            val full = LongArray(15)
            val viewer = LongArray(15)
            for (i in full.indices) {
                if (i % 2 == 0) full[i] = measureNanoTime { db.viewerFromGallery() }
                viewer[i] = measureNanoTime { db.viewerPhotos() }
                if (i % 2 != 0) full[i] = measureNanoTime { db.viewerFromGallery() }
            }
            fun LongArray.medianUs() = sorted()[size / 2] / 1000
            Log.i("APM.Benchmark", "photos=2000 versions=3 runs=15 galleryMedianUs=${full.medianUs()} viewerMedianUs=${viewer.medianUs()}")
        }
    }

    @Test
    fun cachedScanMetadataHonorsBatchBoundariesAndReappearingUris() {
        ApmDatabase(context, databaseName("scan-cache")).use { db ->
            val photos = (1..1005).map(::scannedPhoto)
            db.replaceVisibleSnapshot(photos)
            db.replaceVisibleSnapshot(photos.drop(1))
            val ids = photos.map { it.photoId }.toSet()
            assertEquals(photos.size - 1, db.galleryPhotos(ids).size)
            val rows = MatrixCursor(arrayOf(Images._ID, Images.DISPLAY_NAME, Images.MIME_TYPE, Images.SIZE,
                Images.DATE_MODIFIED, Images.DATE_TAKEN))
            for (photo in photos) rows.addRow(arrayOf<Any?>(photo.mediaStoreId, photo.displayName, photo.mediaType,
                photo.byteSize, photo.modifiedSeconds, photo.dateTakenMillis))
            var progress = 0
            val report = MediaStoreScanner(context, db).scanSnapshot(rows) { done, total, name ->
                assertEquals(++progress, done)
                assertEquals(photos.size, total)
                assertEquals(photos[done - 1].displayName, name)
            }
            assertEquals(photos.size, progress)
            assertEquals(ScanReport(photos.size, 0, photos.size, 0, emptyList()), report)
            assertEquals(ids, db.viewerPhotos().map { it.photoId }.toSet())
        }
    }

    @Test
    fun vlmInferenceUsesBoundedJpegAndRecognizesContextOverflow() {
        val source = Bitmap.createBitmap(2048, 1024, Bitmap.Config.ARGB_8888)
        try {
            val primary = VlmThumbnailEncoder.encode(
                source = source,
                maxEdge = VlmInferencePolicy.PRIMARY_MAX_EDGE,
            )
            assertEquals(1024, primary.width)
            assertEquals(512, primary.height)
            val primaryBytes = Base64.decode(primary.base64, Base64.NO_WRAP)
            val primaryBitmap = BitmapFactory.decodeByteArray(primaryBytes, 0, primaryBytes.size)
            try {
                assertEquals(1024, primaryBitmap.width)
                assertEquals(512, primaryBitmap.height)
            } finally {
                primaryBitmap.recycle()
            }

            val retry = VlmThumbnailEncoder.encode(
                source = source,
                maxEdge = VlmInferencePolicy.RETRY_MAX_EDGE,
            )
            assertEquals(768, retry.width)
            assertEquals(384, retry.height)
        } finally {
            source.recycle()
        }

        val overflow = VlmInferencePolicy.isContextOverflow("request (4459 tokens) exceeds the available context size (4096 tokens)")
        assertTrue(VlmInferencePolicy.shouldRetryContextOverflow(0, 400, overflow))
        assertFalse(VlmInferencePolicy.shouldRetryContextOverflow(1, 400, overflow))
        assertFalse(VlmInferencePolicy.shouldRetryContextOverflow(0, 500, overflow))
        assertFalse(VlmInferencePolicy.isContextOverflow("connection refused"))
    }

    @Test
    fun preMarkerAnnotationKeepsItsStoredLabelsAndProvenance() {
        val name = databaseName("legacy-labels")
        val photo = scannedPhoto(106)
        lateinit var before: Map<String, List<String>>
        ApmDatabase(context, name).use { database ->
            database.replaceVisibleSnapshot(listOf(photo))
            val id = database.insertAnnotation(photo.photoId, annotation("旧标签在室内"), "old-model", "photo-annotation-zh-v3")
            database.writableDatabase.execSQL(
                "UPDATE photo_annotations SET recognized_subjects_json = ?, provider = 'ollama' WHERE annotation_id = ?",
                arrayOf("""[{"name":"旧标签","kind":"人物"}]""", id),
            )
            before = storedRows(database.readableDatabase)
        }
        ApmDatabase(context, name).use { database ->
            val expected = listOf(RecognizedSubject("旧标签", "人物"))
            assertEquals(expected, database.galleryPhotos().single().annotation!!.recognizedSubjects)
            assertEquals(expected, database.search("旧标签").single().annotation.recognizedSubjects)
            assertEquals(before, storedRows(database.readableDatabase))
        }
    }

    @Test
    fun openingLegacyCatalogPreservesEveryStoredRowAndRendersOldLabels() {
        for (version in listOf(7, 8)) {
            val name = databaseName("legacy-$version")
            val photo = scannedPhoto(105)
            lateinit var before: Map<String, List<String>>
            ApmDatabase(context, name).use { database ->
                database.replaceVisibleSnapshot(listOf(photo))
                database.insertAnnotation(photo.photoId, annotation("P1和PET1在室内").copy(
                    subjectMentions = listOf(SubjectMention("P1", "人物", "P1站立", emptyList()),
                        SubjectMention("PET1", "宠物", "PET1坐着", emptyList())),
                ), "legacy-model", "photo-annotation-zh-v6-grammar-safe")
                val db = database.writableDatabase
                val personModel = "opencv-sface-2021dec@0ba9fbfa01b5"
                val petModel = "litert-mobilenet-v3-small-float32-imagenet"
                db.execSQL("INSERT INTO person_identities VALUES (1,'历史人物','created','updated')")
                db.execSQL("INSERT INTO pet_identities VALUES (1,'历史宠物','created','updated')")
                db.execSQL("INSERT INTO face_templates VALUES (1,1,X'0000803F',1,?,?,'{}','created')", arrayOf(personModel, photo.photoId))
                db.execSQL("INSERT INTO pet_templates VALUES (1,1,'dog',X'0000803F',1,?,?,'{}','created')", arrayOf(petModel, photo.photoId))
                db.execSQL("INSERT INTO photo_face_index VALUES (?,?,'detector',1,'indexed')", arrayOf(photo.photoId, personModel))
                db.execSQL("INSERT INTO photo_pet_index VALUES (?,?,'detector',1,'indexed')", arrayOf(photo.photoId, petModel))
                db.execSQL("""INSERT INTO photo_faces
                    (face_id,photo_id,face_index,embedding,embedding_dimension,bounding_box_json,detector_score,
                     model_name,pipeline_version,match_state,matched_identity_id,similarity,threshold,indexed_at)
                    VALUES (1,?,0,X'0000803F',1,'{}',1,?,'pipeline','matched',1,1,0.5,'indexed')""", arrayOf(photo.photoId, personModel))
                db.execSQL("""INSERT INTO photo_pets
                    (pet_id,photo_id,pet_index,species,embedding,embedding_dimension,bounding_box_json,detector_score,
                     model_name,pipeline_version,match_state,matched_identity_id,similarity,threshold,indexed_at)
                    VALUES (1,?,0,'dog',X'0000803F',1,'{}',1,?,'pipeline','matched',1,1,0.9,'indexed')""", arrayOf(photo.photoId, petModel))
                db.execSQL("INSERT INTO photo_visual_features VALUES (?,X'0000803F',1,'legacy-model','legacy-pipeline','indexed')", arrayOf(photo.photoId))
                db.execSQL("INSERT INTO photo_general_subjects VALUES (1,?,0,'car',X'0000803F',1,'{}',1,'detector','model','pipeline','indexed')", arrayOf(photo.photoId))
                if (version == 7) {
                    db.execSQL("ALTER TABLE photo_visual_features ADD COLUMN patch_grid BLOB NOT NULL DEFAULT X'00'")
                    db.execSQL("ALTER TABLE photo_visual_features ADD COLUMN grid_size INTEGER NOT NULL DEFAULT 4")
                }
                before = storedRows(db)
                db.version = version
            }
            ApmDatabase(context, name).use { database ->
                assertEquals(9, database.readableDatabase.version)
                assertEquals("历史人物和历史宠物在室内", database.galleryPhotos().single().annotation!!.caption)
                assertEquals(photo.photoId, database.search("历史人物").single().photoId)
                assertEquals(photo.photoId, database.search("历史宠物").single().photoId)
                assertEquals(before, storedRows(database.readableDatabase))
            }
        }
    }

    private fun storedRows(db: SQLiteDatabase): Map<String, List<String>> {
        val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        return tables.associateWith { table ->
            db.rawQuery("SELECT * FROM $table", null).use { cursor ->
                val columns = cursor.columnNames.indices.filter { cursor.columnNames[it] !in listOf("patch_grid", "grid_size") }
                buildList {
                    while (cursor.moveToNext()) add(columns.joinToString("|") { index ->
                        when (cursor.getType(index)) {
                            android.database.Cursor.FIELD_TYPE_NULL -> "NULL"
                            android.database.Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(index).joinToString("") { "%02x".format(it) }
                            else -> cursor.getString(index)
                        }
                    })
                }.sorted()
            }
        }
    }

    private fun annotation(caption: String) = PhotoAnnotation(
        caption = caption,
        tags = listOf("人物"),
        visibleText = "",
        facets = PhotoFacets("室内"),
    )

    private fun scannedPhoto(index: Int) = ScannedPhoto(
        uri = "content://media/external/images/media/$index",
        mediaStoreId = index.toLong(),
        photoId = index.toString(16).padStart(64, '0'),
        displayName = "photo-$index.jpg",
        mediaType = "image/jpeg",
        byteSize = 100L + index,
        modifiedSeconds = index.toLong(),
        dateTakenMillis = index.toLong() * 1_000,
    )

    private fun databaseName(suffix: String): String = "apm-$suffix-${System.nanoTime()}.sqlite3".also(names::add)
}
