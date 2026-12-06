package com.jinof.apm

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.security.MessageDigest
import java.time.Instant
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Opt-in UI integration test: only the generated photo rows are removed. */
class ApiAnnotationWorkflowTest {
    @get:Rule val composeRule = createEmptyComposeRule()

    @Test
    fun selectedAnnotationUsesOnlyChatApiAndFailureKeepsPreviousAnnotation() {
        assumeTrue(
            "Run explicitly on an emulator with -e apmApiWorkflowEmulator true",
            InstrumentationRegistry.getArguments().getString("apmApiWorkflowEmulator") == "true" &&
                (Build.FINGERPRINT.startsWith("generic") || Build.HARDWARE in setOf("ranchu", "goldfish")),
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val model = "mock-vision-$id"
        val settings = SavedApiSettings(context)
        val database = ApmDatabase(context)
        val oldSelection = database.readableDatabase.rawQuery(
            "SELECT photo_id, selected_at FROM annotation_selection", null,
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1)) } }
        var photo: ScannedPhoto? = null
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            photo = createPhoto(context, id)
            database.upsertAccessiblePhotos(listOf(photo))
            MockChatApi().use { server ->
                val config = InferenceConfig(server.endpoint, model, true, server.apiKey, protocol = ApiProtocol.CHAT)
                SettingsStore(context).save(config)
                scenario = ActivityScenario.launch(
                    Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
                openAgent()
                database.replaceAnnotationSelection(listOf(photo.photoId))
                requireNotNull(scenario).moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                requireNotNull(scenario).moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                waitUntilAnnotationEnabled()
                composeRule.onNodeWithTag("annotate_selected").performClick()
                composeRule.waitUntil(10_000) { server.requests.isNotEmpty() }
                composeRule.onNodeWithTag("annotation_current_photo").assertTextContains(photo.displayName, substring = true)
                composeRule.onNodeWithTag("annotation_task_eta").assertTextContains("首张完成后估算", substring = true)
                val profiles = SettingsStore(context)
                profiles.saveProfile("workflow-away", "外出测试", InferenceConfig("http://127.0.0.1:1/v1", "other-model", false, "other-key"))
                profiles.activateProfile("workflow-away")
                server.release.countDown()
                val photoId = photo.photoId
                composeRule.waitUntil(30_000) { annotationRows(database, photoId).size == 1 }
                waitUntilAnnotationEnabled()
                composeRule.onNodeWithTag("annotation_task_counts").assertTextContains("成功 1 · 失败 0", substring = true)
                val beforeFailure = annotationRows(database, photoId)
                assertEquals("一个人站在室内", beforeFailure.single()["caption"])
                assertEquals(model, beforeFailure.single()["model_name"])
                assertEquals("[]", beforeFailure.single()["recognized_subjects_json"])
                assertEquals(listOf("/v1/chat/completions"), server.requests.map { it.path })
                val request = JSONObject(server.requests.single().body)
                assertEquals(model, request.getString("model"))
                val content = request.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
                assertFalse(content.getJSONObject(0).getString("text").contains("P1"))
                assertTrue(content.getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/jpeg;base64,"))
                assertEquals("json_schema", request.getJSONObject("response_format").getString("type"))

                assertEquals("other-model", profiles.load().modelName)
                val encryptedBeforeDetails = File(context.noBackupFilesDir, "external-api.enc").readBytes()
                composeRule.onNodeWithTag("dock_album").performClick()
                composeRule.onNodeWithTag("photo_wall_gesture_surface")
                    .performScrollToNode(hasTestTag("photo_wall_thumbnail_$photoId"))
                composeRule.onNode(hasTestTag("photo_annotation_badge") and
                    hasAnyAncestor(hasTestTag("photo_wall_thumbnail_$photoId")), useUnmergedTree = true).performClick()
                composeRule.onNodeWithTag("annotation_detail_caption").assertTextEquals("一个人站在室内")
                composeRule.onNodeWithTag("annotation_detail_model").performScrollTo().assertTextEquals(model)
                composeRule.onNodeWithTag("close_annotation_details").performClick()
                val tile = composeRule.onNodeWithTag("photo_wall_thumbnail_$photoId")
                val originalPosition = tile.fetchSemanticsNode().boundsInRoot
                composeRule.onNodeWithTag("open_album_search").performClick()
                composeRule.onNodeWithTag("search_input").performTextReplacement("站在室内")
                composeRule.onNodeWithTag("search_input").performImeAction()
                composeRule.waitUntil(10_000) {
                    composeRule.onAllNodesWithTag("search_result_$photoId").fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag("all_tags_button").performClick()
                val personTag = hasText("人物") and hasAnyAncestor(hasTestTag("ranked_tags"))
                composeRule.waitUntil(10_000) {
                    composeRule.onAllNodes(personTag).fetchSemanticsNodes().size == 1
                }
                composeRule.onNode(personTag).performClick()
                composeRule.onNodeWithTag("search_input").assertTextContains("人物")
                composeRule.waitUntil(10_000) {
                    composeRule.onAllNodesWithTag("search_result_$photoId").fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag("search_result_$photoId").performClick()
                composeRule.onNodeWithTag("photo_viewer_back").performClick()
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("photo_viewer_back").fetchSemanticsNodes().isEmpty()
                }
                composeRule.onNodeWithTag("album_search").assertIsDisplayed()
                // The sheet is already composed while the viewer's window is still animating out.
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                val downTime = SystemClock.uptimeMillis()
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    assertTrue(automation.injectInputEvent(KeyEvent(downTime, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK, 0), true))
                }
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("album_search").fetchSemanticsNodes().isEmpty()
                }
                assertEquals(originalPosition, tile.fetchSemanticsNode().boundsInRoot)
                assertEquals(beforeFailure, annotationRows(database, photoId))
                assertTrue(encryptedBeforeDetails.contentEquals(File(context.noBackupFilesDir, "external-api.enc").readBytes()))
                assertEquals(1, server.requests.size)

                // A different model makes the existing photo pending without deleting its annotation.
                profiles.activateProfile("default")
                openAgent()
                server.status = 401
                SettingsStore(context).save(config.copy(modelName = "$model-retry"))
                composeRule.onNodeWithTag("annotate_selected").performClick()
                composeRule.waitUntil(30_000) { server.requests.size == 2 }
                waitUntilAnnotationEnabled()
                composeRule.onNodeWithTag("annotation_task_counts").assertTextContains("成功 0 · 失败 1", substring = true)
                assertEquals(beforeFailure, annotationRows(database, photoId))
                assertEquals(listOf("/v1/chat/completions", "/v1/chat/completions"), server.requests.map { it.path })
            }
        } finally {
            scenario?.close()
            try {
                val sql = database.writableDatabase
                sql.beginTransaction()
                try {
                    photo?.let { database.removeTestPhoto(it.photoId, it.uri) }
                    oldSelection.forEach { (photoId, selectedAt) ->
                        sql.insertWithOnConflict("annotation_selection", null, ContentValues().apply {
                            put("photo_id", photoId)
                            put("selected_at", selectedAt)
                        }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
                    }
                    sql.setTransactionSuccessful()
                } finally { sql.endTransaction() }
                photo?.let { context.contentResolver.delete(android.net.Uri.parse(it.uri), null, null) }
            } finally {
                database.close()
                settings.restore()
            }
        }
    }

    @Test fun albumSearchSwitchRoutesOneFieldToKeywordsOrTheActivePlanner() = withAlbumSearch { server, photos, scenario ->
        val input = composeRule.onNodeWithTag("search_input")
        val toggle = composeRule.onNodeWithTag("album_agent_search_switch")
        val submit = composeRule.onNodeWithContentDescription("提交搜索")
        val first = "search_result_${photos[0].photoId}"
        val second = "search_result_${photos[1].photoId}"
        val question = "周末去哪儿散步"
        server.release.countDown()
        toggle.assertIsOff()
        input.performTextReplacement("木栈道")
        input.performImeAction()
        awaitSearchNode(first)
        composeRule.onNodeWithTag(second).assertExists()
        composeRule.onNodeWithTag("album_search").saveRoadmapScreenshot("album-keyword-search.png")
        toggle.performClick().assertIsOn()
        input.assertTextContains("木栈道")
        composeRule.onNodeWithTag(first).assertDoesNotExist()
        composeRule.onNodeWithTag("all_tags_button").assertIsDisplayed()
        input.performTextReplacement(question)
        scenario.recreate()
        toggle.assertIsOn()
        input.assertTextContains(question)
        assertTrue(server.requests.isEmpty())

        val store = SettingsStore(InstrumentationRegistry.getInstrumentation().targetContext)
        val config = store.load()
        store.save(config.copy(allowRemote = false))
        submit.performClick()
        awaitSearchNode("album_search_error").assertTextContains("请允许", substring = true)
        assertTrue(server.requests.isEmpty())

        store.save(config)
        server.status = 401
        submit.performClick()
        awaitSearchNode("album_search_error").assertTextContains("API 鉴权失败", substring = true)
        assertEquals(1, server.requests.size)
        server.status = 200
        input.performImeAction()
        awaitSearchNode(first)
        composeRule.onNodeWithTag(second).assertDoesNotExist()
        composeRule.onNodeWithTag("album_agent_plan").assertTextEquals("同时查找木栈道与芦苇")
        composeRule.onNodeWithTag("album_search_error").assertDoesNotExist()
        composeRule.onNodeWithTag("album_search").saveRoadmapScreenshot("album-agent-search.png")
        assertEquals(2, server.requests.size)
        val request = server.requests.last()
        assertEquals("/v1/chat/completions", request.path)
        val body = JSONObject(request.body)
        assertEquals(config.modelName, body.getString("model"))
        val schema = body.getJSONObject("response_format").getJSONObject("json_schema")
        assertEquals("photo_search_plan", schema.getString("name"))
        assertTrue(schema.getBoolean("strict"))
        val messages = body.getJSONArray("messages")
        assertEquals(1, messages.length())
        assertTrue((messages.getJSONObject(0).get("content") as String).endsWith(question))
        for (privateValue in listOf(server.apiKey, photos[0].uri, "仅设备可见的标注", "image_url")) {
            assertFalse(request.body.contains(privateValue))
        }

        composeRule.onNodeWithTag(first).performClick()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ApmDatabase(context).use { db ->
            val annotation = db.search("木栈道").first { it.photoId == photos[1].photoId }.annotation
            db.insertAnnotation(photos[1].photoId, annotation.copy(tags = annotation.tags + "芦苇"),
                "本地标注", AnnotationContract.PROMPT_VERSION)
        }
        composeRule.onNodeWithTag("photo_viewer_back").performClick()
        awaitSearchNode(second)
        toggle.assertIsOn()
        composeRule.onNodeWithTag("close_album_search").performClick()
        composeRule.onNodeWithTag("open_album_search").performClick()
        input.assertTextContains(question)
        assertEquals(2, server.requests.size)
        toggle.performClick().assertIsOff()
        input.assertTextContains(question)
        submit.performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("没有找到匹配照片，试试其他关键词。").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("album_agent_plan").assertDoesNotExist()
        assertEquals(2, server.requests.size)
        composeRule.onNodeWithTag("close_album_search").performClick()
        openAgent()
        composeRule.onNodeWithTag("agent_settings").assertIsDisplayed()
        composeRule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }

    @Test fun tagAndSuggestionSubmissionsUseTheSelectedEngine() = withAlbumSearch { server, photos, _ ->
        server.release.countDown()
        val toggle = composeRule.onNodeWithTag("album_agent_search_switch")
        val directory = composeRule.onNodeWithTag("all_tags_button")
        val chip = composeRule.onNode(hasText("木栈道") and hasAnyAncestor(hasTestTag("search_suggestions")))
        toggle.performClick().assertIsOn()
        chip.assertIsDisplayed()
        assertTrue(server.requests.isEmpty())
        chip.performClick()
        awaitSearchNode("album_agent_plan")
        val input = composeRule.onNodeWithTag("search_input")
        input.assertTextContains("木栈道")
        assertEquals(1, server.requests.size)
        fun lastPrompt() = JSONObject(server.requests.last().body).getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(lastPrompt().endsWith("木栈道"))

        directory.performClick()
        val reed = composeRule.onNode(hasText("芦苇") and hasAnyAncestor(hasTestTag("ranked_tags")))
        reed.performClick()
        awaitSearchNode("album_agent_plan")
        input.assertTextContains("芦苇")
        assertEquals(2, server.requests.size)
        assertTrue(lastPrompt().endsWith("芦苇"))

        toggle.performClick().assertIsOff()
        chip.performClick()
        awaitSearchNode("search_result_${photos[1].photoId}")
        assertEquals(2, server.requests.size)
    }

    @Test fun switchingBackDuringAgentRequestLetsKeywordResultsWin() = withAlbumSearch { server, photos, _ ->
        val input = composeRule.onNodeWithTag("search_input")
        val toggle = composeRule.onNodeWithTag("album_agent_search_switch")
        toggle.performClick()
        input.performTextReplacement("周末去哪儿散步")
        input.performImeAction()
        composeRule.waitUntil(5_000) { server.requests.size == 1 }
        composeRule.onNodeWithText("Agent 搜索中…").assertIsDisplayed()
        toggle.performClick()
        input.performTextReplacement("木栈道")
        input.performImeAction()
        val keywordOnly = "search_result_${photos[1].photoId}"
        awaitSearchNode(keywordOnly)
        server.release.countDown()
        assertTrue(server.responded.await(5, TimeUnit.SECONDS))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(keywordOnly).assertExists()
        composeRule.onNodeWithTag("album_search_error").assertDoesNotExist()
        composeRule.onNodeWithTag("album_agent_plan").assertDoesNotExist()
        toggle.assertIsOff()
        assertEquals(1, server.requests.size)
    }

    private fun awaitSearchNode(tag: String): SemanticsNodeInteraction {
        composeRule.waitUntil(10_000) { composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        return composeRule.onNodeWithTag(tag)
    }

    private fun withAlbumSearch(block: (MockChatApi, List<ScannedPhoto>, ActivityScenario<MainActivity>) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("apmApiWorkflowEmulator") == "true" &&
            (Build.FINGERPRINT.startsWith("generic") || Build.HARDWARE in setOf("ranchu", "goldfish")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val saved = SavedApiSettings(context)
        val photos = mutableListOf<ScannedPhoto>()
        val plan = JSONObject().put("summary", "同时查找木栈道与芦苇")
            .put("queries", JSONArray(listOf("木栈道", "芦苇"))).put("match", "all")
        val facets = PhotoFacets("天亮", emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        ApmDatabase(context).use { db ->
            try {
                for (color in listOf(Color.rgb(69, 124, 100), Color.rgb(171, 143, 89))) {
                    photos += createPhoto(context, UUID.randomUUID().toString(), color)
                }
                db.upsertAccessiblePhotos(photos)
                photos.forEachIndexed { index, photo ->
                    val tags = if (index == 0) listOf("木栈道", "芦苇") else listOf("木栈道")
                    db.insertAnnotation(photo.photoId, PhotoAnnotation("仅设备可见的标注", tags, "", facets),
                        "本地标注", AnnotationContract.PROMPT_VERSION)
                }
                MockChatApi(plan).use { server ->
                    SettingsStore(context).save(InferenceConfig(server.endpoint, "album-planner", true, server.apiKey, protocol = ApiProtocol.CHAT))
                    ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)).use { scenario ->
                        composeRule.onNodeWithTag("open_album_search").performClick()
                        block(server, photos, scenario)
                    }
                }
            } finally {
                saved.restore()
                photos.forEach { photo ->
                    db.removeTestPhoto(photo.photoId, photo.uri)
                    context.contentResolver.delete(android.net.Uri.parse(photo.uri), null, null)
                }
            }
        }
    }

    @Test fun eightConcurrentPhotosKeepScopeIdentityFailuresAndConfigSnapshot() = parallelWorkflow(cancel = false)
    @Test fun destroyingActivityCancelsParallelRequestsWithoutLateWrites() = parallelWorkflow(cancel = true)

    private fun parallelWorkflow(cancel: Boolean) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("apmApiWorkflowEmulator") == "true" &&
            (Build.FINGERPRINT.startsWith("generic") || Build.HARDWARE in setOf("ranchu", "goldfish")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val saved = SavedApiSettings(context)
        val db = ApmDatabase(context)
        val photos = mutableListOf<ScannedPhoto>()
        var scenario: ActivityScenario<MainActivity>? = null
        val oldSelection = db.readableDatabase.rawQuery("SELECT photo_id FROM annotation_selection", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        try {
            repeat(10) { index -> photos += createPhoto(context, UUID.randomUUID().toString(), Color.rgb(index * 20, 40, 60)) }
            db.upsertAccessiblePhotos(photos)
            val history = PhotoAnnotation("保留旧标注", emptyList(), "", PhotoFacets("不确定", emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
            for (index in listOf(1, 2)) db.insertAnnotation(photos[index].photoId, history, "old-model", "old-prompt")
            val oldRows = listOf(1, 2).associateWith { annotationRows(db, photos[it].photoId) }
            ParallelChatApi().use { api ->
                val limit = if (cancel) 2 else 8
                val model = "parallel-${UUID.randomUUID()}"
                val config = InferenceConfig(api.endpoint, model, true, concurrency = limit, protocol = ApiProtocol.CHAT)
                SettingsStore(context).save(config)
                scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                openAgent()
                db.replaceAnnotationSelection(photos.take(9).map { it.photoId })
                scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                waitUntilAnnotationEnabled()
                composeRule.onNodeWithTag("annotate_selected").performClick()
                composeRule.waitUntil(15_000) { api.ids.size == limit }
                composeRule.onNodeWithTag("annotation_task_concurrency").assertTextEquals("并发 $limit/$limit")
                assertEquals(limit, api.peak.get())
                if (cancel) {
                    scenario!!.close(); scenario = null
                    api.cancelRelease()
                    composeRule.waitUntil(10_000) { api.running.get() == 0 }
                    assertEquals(2, api.ids.size)
                    for (index in photos.indices) assertEquals(oldRows[index] ?: emptyList<Map<String, String?>>(), annotationRows(db, photos[index].photoId))
                } else {
                    // Every request, including the ninth refill, must use the original snapshot.
                    SettingsStore(context).save(config.copy(endpoint = "http://127.0.0.1:1/v1", modelName = "changed", concurrency = 1))
                    val active = synchronized(api.ids) { api.ids.toList() }
                    composeRule.onNodeWithTag("dock_album").performClick()
                    for (index in listOf(active.first(), active.last())) {
                        composeRule.onNodeWithTag("photo_wall_gesture_surface")
                            .performScrollToNode(hasTestTag("photo_wall_thumbnail_${photos[index].photoId}"))
                        composeRule.onNode(hasTestTag("photo_annotation_running") and hasAnyAncestor(
                            hasTestTag("photo_wall_thumbnail_${photos[index].photoId}")), useUnmergedTree = true).assertExists()
                    }
                    composeRule.onRoot().saveRoadmapScreenshot("parallel-annotation.png")
                    openAgent()
                    api.release.countDown()
                    waitUntilAnnotationEnabled()
                    composeRule.onNodeWithTag("annotation_task_counts").assertTextContains("成功 7 · 失败 2", substring = true)
                    composeRule.onNodeWithTag("annotation_task_concurrency").assertTextEquals("并发 0/8")
                    assertEquals((0..8).toSet(), api.ids.toSet())
                    assertEquals(9, api.ids.size)
                    assertEquals(8, api.peak.get())
                    assertTrue(api.models.all { it == model })
                    for (index in photos.indices) {
                        val rows = annotationRows(db, photos[index].photoId)
                        when (index) {
                            1, 2 -> assertEquals(oldRows[index], rows)
                            9 -> assertTrue(rows.isEmpty())
                            else -> {
                                assertEquals("测试照片 $index", rows.single()["caption"])
                                assertEquals(model, rows.single()["model_name"])
                            }
                        }
                    }
                }
            }
        } finally {
            scenario?.close()
            val sql = db.writableDatabase
            sql.beginTransaction()
            try {
                photos.forEach { db.removeTestPhoto(it.photoId, it.uri) }
                sql.setTransactionSuccessful()
            } finally { sql.endTransaction() }
            db.replaceAnnotationSelection(oldSelection)
            photos.forEach { context.contentResolver.delete(android.net.Uri.parse(it.uri), null, null) }
            db.close(); saved.restore()
        }
    }

    private class ParallelChatApi : Closeable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val endpoint = "http://127.0.0.1:${server.localPort}/v1"
        val ids = Collections.synchronizedList(mutableListOf<Int>())
        val models = Collections.synchronizedList(mutableListOf<String>())
        val running = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        val release = CountDownLatch(1)
        private val later = CountDownLatch(1)
        private val workers = Collections.synchronizedList(mutableListOf<Thread>())
        private val failure = AtomicReference<Throwable?>()
        private val acceptor = thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    workers += thread {
                        socket.use {
                            var counted = false
                            try {
                                socket.soTimeout = 5000
                                val input = socket.getInputStream()
                                val head = StringBuilder()
                                while (!head.endsWith("\r\n\r\n")) {
                                    val byte = input.read(); check(byte >= 0 && head.length < 16384); head.append(byte.toChar())
                                }
                                check(head.startsWith("POST /v1/chat/completions "))
                                val length = head.lines().first { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
                                check(length in 1..2097152)
                                val bytes = ByteArray(length)
                                java.io.DataInputStream(input).readFully(bytes)
                                val body = JSONObject(String(bytes, Charsets.UTF_8))
                                val url = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
                                    .getJSONObject(1).getJSONObject("image_url").getString("url")
                                val jpeg = android.util.Base64.decode(url.substringAfter(','), android.util.Base64.NO_WRAP)
                                val bitmap = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                                val id = try { (Color.red(bitmap.getPixel(0, 0)) + 10) / 20 } finally { bitmap.recycle() }
                                models += body.getString("model")
                                peak.accumulateAndGet(running.incrementAndGet(), ::maxOf); counted = true
                                ids += id
                                check(release.await(60, TimeUnit.SECONDS))
                                if (id == 0) check(later.await(20, TimeUnit.SECONDS))
                                val status = if (id == 1) 429 else 200
                                val content = if (id == 2) "{}" else JSONObject().put("caption", "测试照片 $id")
                                    .put("tags", JSONArray()).put("visible_text", "")
                                    .put("facets", JSONObject().put("daylight", "不确定").put("sky", JSONArray())
                                        .put("objects", JSONArray()).put("people", JSONArray()).put("actions", JSONArray())
                                        .put("scenes", JSONArray()).put("weather", JSONArray())).toString()
                                val response = if (status != 200) "{\"error\":{\"code\":\"rate_limit\"}}" else JSONObject()
                                    .put("choices", JSONArray().put(JSONObject().put("finish_reason", "stop")
                                        .put("message", JSONObject().put("content", content)))).toString()
                                val data = response.toByteArray(Charsets.UTF_8)
                                socket.getOutputStream().apply {
                                    write("HTTP/1.1 $status Mock\r\nContent-Type: application/json\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    write(data); flush()
                                }
                                if (id == 8) later.countDown()
                            } catch (_: java.io.IOException) { /* Client cancellation closes its connection. */ }
                            catch (error: Throwable) { failure.compareAndSet(null, error) }
                            finally { if (counted) running.decrementAndGet() }
                        }
                    }
                }
            } catch (error: SocketException) { if (!server.isClosed) failure.set(error) }
        }
        fun cancelRelease() { release.countDown(); later.countDown() }
        override fun close() {
            release.countDown(); later.countDown(); server.close(); acceptor.join(3000)
            synchronized(workers) { workers.toList() }.forEach { it.join(3000) }
            failure.get()?.let { throw AssertionError("Parallel API fixture failed", it) }
        }
    }

    @Test fun collageGroupsMapReversedSlotsAndRejectPartialGroups() = collageWorkflow(false)
    @Test fun cancelledCollageGroupsDoNotRefillOrWriteLate() = collageWorkflow(true)

    private fun collageWorkflow(cancel: Boolean) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("apmApiWorkflowEmulator") == "true" &&
            (Build.FINGERPRINT.startsWith("generic") || Build.HARDWARE in setOf("ranchu", "goldfish")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val saved = SavedApiSettings(context);val db = ApmDatabase(context)
        val photos = mutableListOf<ScannedPhoto>();var scenario: ActivityScenario<MainActivity>? = null
        val oldSelection = db.readableDatabase.rawQuery("SELECT photo_id, selected_at FROM annotation_selection", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }
        try {
            repeat(18) { photos += createPhoto(context, UUID.randomUUID().toString(), Color.rgb(it * 12, 40, 60)) }
            db.upsertAccessiblePhotos(photos)
            val history = PhotoAnnotation("历史保留", emptyList(), "", PhotoFacets("不确定", emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
            for (i in 8..15) db.insertAnnotation(photos[i].photoId, history, "previous", "previous")
            val before = photos.associate { it.photoId to annotationRows(db, it.photoId) }
            val originalBytes = photos.map { context.contentResolver.openInputStream(android.net.Uri.parse(it.uri))!!.use { input -> input.readBytes() } }
            CollageChatApi().use { api ->
                api.rejectSecond = true
                val config = InferenceConfig(api.endpoint, "collage-${UUID.randomUUID()}", true, concurrency = 2, mergeCount = 8, protocol = ApiProtocol.CHAT)
                SettingsStore(context).save(config)
                scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                openAgent()
                db.replaceAnnotationSelection(photos.take(17).map { it.photoId })
                photos.take(17).forEachIndexed { i, photo -> db.writableDatabase.execSQL(
                    "UPDATE annotation_selection SET selected_at = ? WHERE photo_id = ?", arrayOf("%03d".format(i), photo.photoId)) }
                scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                waitUntilAnnotationEnabled()
                composeRule.onNodeWithTag("annotate_selected").performClick()
                composeRule.waitUntil(15_000) { api.requests.size == 2 }
                composeRule.onNodeWithTag("annotation_task_concurrency").assertTextEquals("并发 2/2")
                composeRule.onNodeWithTag("annotation_task_batch").assertTextEquals("每组最多 8 张 · 正在处理 16 张")
                assertEquals(2, api.peak.get())
                if (cancel) {
                    scenario!!.close();scenario = null;api.release.countDown()
                    composeRule.waitUntil(10_000) { api.running.get() == 0 }
                    assertEquals(2, api.requests.size)
                    for (photo in photos) assertEquals(before[photo.photoId], annotationRows(db, photo.photoId))
                } else {
                    SettingsStore(context).save(config.copy(endpoint = "http://127.0.0.1:1/v1", mergeCount = 1, concurrency = 1))
                    composeRule.onRoot().saveRoadmapScreenshot("collage-task-progress.png")
                    api.release.countDown();waitUntilAnnotationEnabled()
                    composeRule.onNodeWithTag("annotation_task_counts").assertTextContains("成功 9 · 失败 8", substring = true)
                    composeRule.onNodeWithTag("annotation_task_concurrency").assertTextEquals("并发 0/2")
                    assertEquals(3, api.requests.size)
                    assertEquals(listOf(1, 8, 8), api.requests.map { it.ids.size }.sorted())
                    assertEquals((0..16).toSet(), api.requests.flatMap { it.ids }.toSet())
                    assertTrue(api.requests.all { it.model == config.modelName && it.maxTokens == 1536 * it.ids.size })
                    for ((i, photo) in photos.withIndex()) {
                        val rows = annotationRows(db, photo.photoId)
                        if (i in 8..15 || i == 17) assertEquals(before[photo.photoId], rows)
                        else {
                            assertEquals("合图照片 $i", rows.single()["caption"])
                            assertEquals(BatchAnnotationContract.PROMPT_VERSION, rows.single()["prompt_version"])
                            assertEquals(config.modelName, rows.single()["model_name"])
                        }
                    }
                    assertEquals((8..15).map { photos[it].photoId }.toSet(),
                        db.pendingSelectedPhotos(config.modelName, BatchAnnotationContract.compatiblePromptVersions).map { it.photoId }.toSet())
                }
                for ((i, photo) in photos.withIndex()) assertTrue(originalBytes[i].contentEquals(
                    context.contentResolver.openInputStream(android.net.Uri.parse(photo.uri))!!.use { it.readBytes() }))
            }
        } finally {
            scenario?.close()
            val sql = db.writableDatabase;sql.beginTransaction()
            try {
                photos.forEach { db.removeTestPhoto(it.photoId, it.uri) }
                oldSelection.forEach { (id, at) -> sql.insertWithOnConflict("annotation_selection", null,
                    ContentValues().apply { put("photo_id", id);put("selected_at", at) }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE) }
                sql.setTransactionSuccessful()
            } finally { sql.endTransaction() }
            photos.forEach { context.contentResolver.delete(android.net.Uri.parse(it.uri), null, null) }
            db.close();saved.restore()
        }
    }

    @Test fun collageRetriesOnlyContextOverflowAndNeverSplitsOrSendsUnreadableGroup() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("apmApiWorkflowEmulator") == "true" &&
            (Build.FINGERPRINT.startsWith("generic") || Build.HARDWARE in setOf("ranchu", "goldfish")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val photos = (0..1).map { createPhoto(context, UUID.randomUUID().toString(), Color.rgb(it * 12, 40, 60)) }
        try {
            CollageChatApi().use { api ->
                api.release.countDown();api.overflowFirst = true
                ApiVlmClient(context.contentResolver, InferenceConfig(api.endpoint, "retry", true, mergeCount = 8, protocol = ApiProtocol.CHAT)).use { client ->
                    val uris = photos.map { android.net.Uri.parse(it.uri) }
                    assertEquals(listOf("合图照片 0", "合图照片 1"), client.annotateGroup(uris).map { it.caption })
                    assertEquals(listOf(1024, 768), api.requests.map { it.edge })
                    assertTrue(api.requests.all { it.ids == listOf(0, 1) })
                    val n = api.requests.size
                    org.junit.Assert.assertThrows(Exception::class.java) {
                        client.annotateGroup(listOf(uris.first(), android.net.Uri.parse("content://media/external/images/media/999999999")))
                    }
                    assertEquals(n, api.requests.size)
                    api.status = 500
                    org.junit.Assert.assertThrows(Exception::class.java) { client.annotateGroup(uris) }
                    assertEquals(n + 1, api.requests.size)
                    api.status = 200;api.finishReason = "length"
                    org.junit.Assert.assertThrows(Exception::class.java) { client.annotateGroup(uris) }
                    assertEquals(n + 2, api.requests.size)
                }
            }
        } finally { photos.forEach { context.contentResolver.delete(android.net.Uri.parse(it.uri), null, null) } }
    }

    private class CollageChatApi : Closeable {
        data class Request(val ids: List<Int>, val edge: Int, val model: String, val maxTokens: Int)
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val endpoint = "http://127.0.0.1:${server.localPort}/v1"
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val running = java.util.concurrent.atomic.AtomicInteger();val peak = java.util.concurrent.atomic.AtomicInteger()
        val release = CountDownLatch(1)
        @Volatile var rejectSecond = false
        @Volatile var overflowFirst = false
        @Volatile var status = 200
        @Volatile var finishReason = "stop"
        private val failure = AtomicReference<Throwable?>()
        private val workers = Collections.synchronizedList(mutableListOf<Thread>())
        private val acceptor = thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    workers += thread {
                        socket.use {
                            var counted = false
                            try {
                                socket.soTimeout = 5000
                                val input = socket.getInputStream();val header = StringBuilder()
                                while (!header.endsWith("\r\n\r\n")) {
                                    val byte = input.read();check(byte >= 0 && header.length < 16384);header.append(byte.toChar())
                                }
                                check(header.startsWith("POST /v1/chat/completions "))
                                val length = header.lines().first { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
                                check(length in 1..2097152)
                                val bytes = ByteArray(length);java.io.DataInputStream(input).readFully(bytes)
                                val body = JSONObject(String(bytes, Charsets.UTF_8))
                                val contract = body.getJSONObject("response_format").getJSONObject("json_schema")
                                check(contract.getString("name") == "photo_annotation_batch")
                                val count = contract.getJSONObject("schema").getJSONObject("properties").getJSONObject("photos").getInt("maxItems")
                                val content = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
                                check(content.length() == 2)
                                val url = content.getJSONObject(1).getJSONObject("image_url").getString("url")
                                val jpeg = android.util.Base64.decode(url.substringAfter(','), android.util.Base64.NO_WRAP)
                                val bitmap = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                                val edge = maxOf(bitmap.width, bitmap.height)
                                val grid = CollageLayout.create(count, edge)
                                val ids = try { (0 until count).map { index ->
                                    val x = index % grid.columns * grid.cell + grid.cell / 2
                                    val y = index / grid.columns * grid.cell + grid.cell / 2
                                    (Color.red(bitmap.getPixel(x, y)) + 6) / 12
                                } } finally { bitmap.recycle() }
                                peak.accumulateAndGet(running.incrementAndGet(), ::maxOf);counted = true
                                val number = synchronized(requests) {
                                    requests += Request(ids, edge, body.getString("model"), body.getInt("max_tokens"));requests.size
                                }
                                check(release.await(60, TimeUnit.SECONDS))
                                val code = if (overflowFirst && number == 1) 413 else status
                                val result = JSONObject().put("photos", JSONArray((count - 1 downTo 0).map { index ->
                                    JSONObject().put("slot", if (rejectSecond && ids.contains(8) && index == count - 1) 1 else index + 1)
                                        .put("annotation", JSONObject().put("caption", "合图照片 ${ids[index]}")
                                            .put("tags", JSONArray()).put("visible_text", "")
                                            .put("facets", JSONObject().put("daylight", "不确定").put("sky", JSONArray()).put("objects", JSONArray())
                                                .put("people", JSONArray()).put("actions", JSONArray()).put("scenes", JSONArray()).put("weather", JSONArray())))
                                }))
                                val response = if (code != 200) JSONObject().put("error", JSONObject().put("code",
                                    if (code == 413) "context_length_exceeded" else "failure")).toString()
                                else JSONObject().put("choices", JSONArray().put(JSONObject().put("finish_reason", finishReason)
                                    .put("message", JSONObject().put("content", result.toString())))).toString()
                                val data = response.toByteArray(Charsets.UTF_8)
                                socket.getOutputStream().apply {
                                    write("HTTP/1.1 $code Mock\r\nContent-Type: application/json\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    write(data);flush()
                                }
                            } catch (_: java.io.IOException) { }
                            catch (error: Throwable) { failure.compareAndSet(null, error) }
                            finally { if (counted) running.decrementAndGet() }
                        }
                    }
                }
            } catch (error: SocketException) { if (!server.isClosed) failure.set(error) }
        }
        override fun close() {
            release.countDown();server.close();acceptor.join(3000)
            synchronized(workers) { workers.toList() }.forEach { it.join(3000) }
            failure.get()?.let { throw AssertionError("Collage mock failed", it) }
        }
    }

    private fun openAgent() {
        composeRule.waitUntil(10_000) { composeRule.onAllNodesWithTag("dock_agent").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("dock_agent").performClick()
        composeRule.onNodeWithTag("annotate_selected").assertExists()
    }

    private fun waitUntilAnnotationEnabled() {
        composeRule.waitUntil(30_000) {
            runCatching { composeRule.onNodeWithTag("annotate_selected").assertIsEnabled() }.isSuccess
        }
    }

    private fun annotationRows(database: ApmDatabase, photoId: String): List<Map<String, String?>> =
        database.readableDatabase.rawQuery("SELECT * FROM photo_annotations WHERE photo_id = ? ORDER BY annotation_id", arrayOf(photoId)).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.columnNames.indices.associate { index ->
                cursor.getColumnName(index) to if (cursor.isNull(index)) null else cursor.getString(index)
            }) }
        }

    private fun createPhoto(context: Context, id: String, color: Int = Color.rgb(70, 130, 170)): ScannedPhoto {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "api-workflow-$id.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/APMApiWorkflowTest")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                resolver.openOutputStream(uri).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(it))) }
            } finally { bitmap.recycle() }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
            return ScannedPhoto(uri.toString(), ContentUris.parseId(uri), digest, "api-workflow-$id.png", "image/png", 100, 1, Instant.now().toEpochMilli())
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    /** Restores encrypted bytes and legacy preferences exactly, including an initially missing file. */
    private class SavedApiSettings(private val context: Context) {
        private val files = listOf("external-api.enc", "visual-service.enc").associate { name ->
            val file = File(context.noBackupFilesDir, name)
            file to if (file.exists()) file.readBytes() else null
        }
        private val preferences = context.getSharedPreferences("inference", Context.MODE_PRIVATE)
        private val values = preferences.all.toMap()
        fun restore() {
            files.forEach { (file, bytes) -> if (bytes == null) file.delete() else file.writeBytes(bytes) }
            val editor = preferences.edit().clear()
            values.forEach { (name, value) -> when (value) {
                is String -> editor.putString(name, value)
                is Boolean -> editor.putBoolean(name, value)
                is Int -> editor.putInt(name, value)
                is Long -> editor.putLong(name, value)
                is Float -> editor.putFloat(name, value)
                is Set<*> -> editor.putStringSet(name, value.filterIsInstance<String>().toSet())
                else -> error("Unsupported preference type")
            } }
            check(editor.commit())
        }
    }

    private class MockChatApi(private val searchPlan: JSONObject? = null) : Closeable {
        data class Request(val path: String, val body: String)
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val failure = AtomicReference<Throwable?>()
        val origin = "http://127.0.0.1:${server.localPort}"
        val endpoint = "$origin/v1"
        val apiKey = "mock-chat-api-test-key"
        val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())
        val release = CountDownLatch(1)
        val responded = CountDownLatch(1)
        @Volatile var status = 200
        private val worker = thread(name = "apm-chat-api-workflow") {
            try {
                while (!server.isClosed) server.accept().use { socket ->
                    socket.soTimeout = 3_000
                    val input = socket.getInputStream()
                    val header = StringBuilder()
                    while (!header.endsWith("\r\n\r\n")) {
                        val next = input.read()
                        check(next >= 0 && header.length < 16_384)
                        header.append(next.toChar())
                    }
                    val lines = header.toString().split("\r\n")
                    val path = lines.first().split(' ')[1]
                    val length = lines.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                    check(length in 0..2_097_152)
                    val bytes = ByteArray(length)
                    var received = 0
                    while (received < length) {
                        val count = input.read(bytes, received, length - received)
                        check(count > 0)
                        received += count
                    }
                    requests += Request(path, String(bytes, Charsets.UTF_8))
                    check(path != "/v1/chat/completions" || lines.any { it.equals("Authorization: Bearer $apiKey", true) })
                    check(release.await(30, TimeUnit.SECONDS))
                    val responseStatus = if (path == "/v1/chat/completions") status else 503
                    val body = if (responseStatus == 200) response() else JSONObject().put("error", JSONObject().put("code", "invalid_api_key")).toString()
                    val output = body.toByteArray(Charsets.UTF_8)
                    try {
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 $responseStatus Mock\r\nContent-Type: application/json\r\nContent-Length: ${output.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(output)
                            flush()
                        }
                    } catch (error: SocketException) {
                        if (searchPlan != null) return@use // A mode switch can disconnect a pending plan.
                        throw error
                    } finally {
                        responded.countDown()
                    }
                }
            } catch (error: Throwable) {
                if (error !is SocketException || !server.isClosed) failure.set(error)
            }
        }
        private fun response(): String {
            val content = searchPlan ?: JSONObject()
                .put("caption", "一个人站在室内")
                .put("tags", JSONArray().put("人物"))
                .put("visible_text", "")
                .put("facets", JSONObject().put("daylight", "室内")
                    .put("sky", JSONArray()).put("objects", JSONArray())
                    .put("people", JSONArray().put(JSONObject().put("presentation", "不确定").put("count", 1)))
                    .put("actions", JSONArray()).put("scenes", JSONArray()).put("weather", JSONArray()))
            return JSONObject().put("choices", JSONArray().put(JSONObject().put("finish_reason", "stop")
                .put("message", JSONObject().put("role", "assistant").put("content", content.toString())))).toString()
        }
        override fun close() {
            release.countDown()
            server.close()
            worker.join(3_000)
            check(!worker.isAlive)
            failure.get()?.let { throw AssertionError("Mock Chat API failed", it) }
        }
    }
}
