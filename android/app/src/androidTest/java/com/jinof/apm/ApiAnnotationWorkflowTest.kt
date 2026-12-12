package com.jinof.apm

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.test.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.database.sqlite.transaction
import androidx.lifecycle.Lifecycle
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
import java.io.File
import java.util.UUID

/** Opt-in UI integration test: only the generated photo rows are removed. */
class ApiAnnotationWorkflowTest {
    @get:Rule val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun requireWorkflowEmulator() {
        assumeTrue(
            "Run explicitly on an emulator with -e apmApiWorkflowEmulator true",
            InstrumentationRegistry.getArguments().getString("apmApiWorkflowEmulator") == "true" &&
                (Build.FINGERPRINT.startsWith("generic") || Build.HARDWARE in setOf("ranchu", "goldfish")),
        )
    }

    private inner class Catalog(val db: ApmDatabase, val photos: List<ScannedPhoto>) {
        private var scenario: ActivityScenario<MainActivity>? = null

        fun launch(config: InferenceConfig): ActivityScenario<MainActivity> {
            SettingsStore(context).save(config)
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            return ActivityScenario.launch<MainActivity>(intent).also { scenario = it }
        }

        fun closeActivity() {
            scenario?.close()
            scenario = null
        }

        fun annotate(config: InferenceConfig, count: Int) {
            val activity = launch(config)
            openAgent()
            val selected = photos.take(count).map { it.photoId }
            db.replaceAnnotationSelection(selected)
            if (config.mergeCount > 1) selected.forEachIndexed { index, id ->
                db.writableDatabase.execSQL("UPDATE annotation_selection SET selected_at = ? WHERE photo_id = ?",
                    arrayOf("%03d".format(index), id))
            }
            activity.moveToState(Lifecycle.State.CREATED)
            activity.moveToState(Lifecycle.State.RESUMED)
            waitUntilAnnotationEnabled()
            composeRule.onNodeWithTag("annotate_selected").performClick()
        }
    }

    private fun withCatalog(colors: List<Int>, block: Catalog.() -> Unit) {
        requireWorkflowEmulator()
        val saved = SavedApiSettings(context)
        val fixtures = PhotoWallFixtures(context)
        try {
            ApmDatabase(context).use { db ->
                val selection = db.readableDatabase.rawQuery("SELECT photo_id, selected_at FROM annotation_selection", null).use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
                }
                val photos = colors.map { fixtures.png(it, System.currentTimeMillis(), 320, 320) }
                val catalog = Catalog(db, photos)
                try {
                    db.upsertAccessiblePhotos(photos)
                    catalog.block()
                } finally {
                    try { catalog.closeActivity() } finally {
                        db.writableDatabase.transaction {
                            for ((id, at) in selection) execSQL(
                                "INSERT OR REPLACE INTO annotation_selection(photo_id, selected_at) VALUES (?, ?)",
                                arrayOf(id, at),
                            )
                        }
                    }
                }
            }
        } finally {
            try { fixtures.close() }
            finally { saved.restore() }
        }
    }

    @Test fun wifiDisconnectKeepsTheBatchOnLanAndTheNextSearchUsesBase() {
        requireWorkflowEmulator()
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish") &&
            InstrumentationRegistry.getArguments().getString("apmWifiSwitch") == "true")
        fun wifi(enabled: Boolean) {
            val command = if (enabled) "svc wifi enable" else "svc wifi disable"
            val result = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(result).use { it.readBytes() }
        }
        withCatalog(listOf(Color.BLUE, Color.GREEN)) {
            val plan = JSONObject().put("summary", "搜索人物").put("queries", JSONArray(listOf("人物"))).put("match", "all")
            MockChatApi(plan).use { base -> MockChatApi().use { lan ->
                base.release.countDown()
                val config = InferenceConfig(base.endpoint, "wifi-vision", true, lan.apiKey,
                    concurrency = 1, protocol = ApiProtocol.CHAT, wifiSsid = "AndroidWifi", lanEndpoint = lan.endpoint)
                annotate(config, 2)
                composeRule.waitUntil(10_000) { lan.requests.size == 1 }
                val store = SettingsStore(context)
                assertEquals(config, store.load())
                composeRule.onNodeWithTag("agent_settings").performClick()
                val address = composeRule.onNodeWithTag("api_address_${store.loadProfiles().activeProfileId}")
                address.assertTextContains(lan.endpoint, substring = true)
                try {
                    wifi(false)
                    composeRule.waitUntil(12_000) {
                        composeRule.onAllNodes(hasText(base.endpoint, substring = true)).fetchSemanticsNodes().isNotEmpty()
                    }
                    address.assertTextContains(base.endpoint, substring = true)
                    lan.release.countDown()
                    composeRule.onNodeWithTag("settings_back_to_agent").performClick()
                    waitUntilAnnotationEnabled()
                    assertEquals(2, lan.requests.size)
                    assertTrue(base.requests.isEmpty())
                    assertTrue(photos.all { annotationRows(db, it.photoId).size == 1 })
                    composeRule.onNodeWithTag("dock_album").performClick()
                    composeRule.onNodeWithTag("open_album_search").performClick()
                    composeRule.onNodeWithTag("album_agent_search_switch").performClick()
                    composeRule.onNodeWithTag("search_input").performTextReplacement("有哪些人物")
                    composeRule.onNodeWithTag("search_input").performImeAction()
                    awaitSearchNode("album_agent_plan")
                    assertTrue(base.requests.single().body.contains("photo_search_plan"))
                    assertEquals(config, store.load())
                } finally { wifi(true) }
                composeRule.waitUntil(20_000) { store.forRequest().endpoint == lan.endpoint }
            } }
        }
    }

    @Test fun selectedAnnotationUsesOnlyChatApiAndFailureKeepsPreviousAnnotation() =
        withCatalog(listOf(Color.rgb(70, 130, 170))) {
            val photo = photos.single()
            val model = "mock-vision-${UUID.randomUUID()}"
            MockChatApi().use { server ->
                val config = InferenceConfig(server.endpoint, model, true, server.apiKey, protocol = ApiProtocol.CHAT)
                annotate(config, 1)
                composeRule.waitUntil(10_000) { server.requests.isNotEmpty() }
                composeRule.onNodeWithTag("annotation_current_photo").assertTextContains(photo.displayName, substring = true)
                composeRule.onNodeWithTag("annotation_task_eta").assertTextContains("首张完成后估算", substring = true)
                val profiles = SettingsStore(context)
                profiles.saveProfile("workflow-away", "外出测试", InferenceConfig("http://127.0.0.1:1/v1", "other-model", false, "other-key"))
                profiles.activateProfile("workflow-away")
                server.release.countDown()
                val photoId = photo.photoId
                composeRule.waitUntil(30_000) { annotationRows(db, photoId).size == 1 }
                waitUntilAnnotationEnabled()
                composeRule.onNodeWithTag("annotation_task_counts").assertTextContains("成功 1 · 失败 0", substring = true)
                val beforeFailure = annotationRows(db, photoId)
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
                awaitSearchNode("search_result_$photoId")
                composeRule.onNodeWithTag("all_tags_button").performClick()
                val personTag = hasText("人物") and hasAnyAncestor(hasTestTag("ranked_tags"))
                composeRule.waitUntil(10_000) {
                    composeRule.onAllNodes(personTag).fetchSemanticsNodes().size == 1
                }
                composeRule.onNode(personTag).performClick()
                composeRule.onNodeWithTag("search_input").assertTextContains("人物")
                awaitSearchNode("search_result_$photoId")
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
                assertEquals(beforeFailure, annotationRows(db, photoId))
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
                assertEquals(beforeFailure, annotationRows(db, photoId))
                assertEquals(listOf("/v1/chat/completions", "/v1/chat/completions"), server.requests.map { it.path })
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

        val store = SettingsStore(context)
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

    private fun withAlbumSearch(block: (MockChatApi, List<ScannedPhoto>, ActivityScenario<MainActivity>) -> Unit) =
        withCatalog(listOf(Color.rgb(69, 124, 100), Color.rgb(171, 143, 89))) {
            val plan = JSONObject().put("summary", "同时查找木栈道与芦苇")
                .put("queries", JSONArray(listOf("木栈道", "芦苇"))).put("match", "all")
            photos.forEachIndexed { index, photo ->
                val tags = if (index == 0) listOf("木栈道", "芦苇") else listOf("木栈道")
                db.insertAnnotation(photo.photoId, PhotoAnnotation("仅设备可见的标注", tags, "", PhotoFacets("天亮")),
                    "本地标注", AnnotationContract.PROMPT_VERSION)
            }
            MockChatApi(plan).use { server ->
                val activity = launch(InferenceConfig(server.endpoint, "album-planner", true, server.apiKey, protocol = ApiProtocol.CHAT))
                composeRule.onNodeWithTag("open_album_search").performClick()
                block(server, photos, activity)
            }
        }

    private fun original(photo: ScannedPhoto) =
        requireNotNull(context.contentResolver.openInputStream(Uri.parse(photo.uri))).use { it.readBytes() }

    private fun Catalog.cancelAndCheck(api: PhotoApi, before: List<List<Map<String, String?>>>) {
        closeActivity()
        api.cancelRelease()
        composeRule.waitUntil(10_000) { api.running.get() == 0 }
        assertEquals(2, api.requests.size)
        photos.forEachIndexed { index, photo -> assertEquals(before[index], annotationRows(db, photo.photoId)) }
    }

    @Test fun eightConcurrentPhotosKeepScopeIdentityFailuresAndConfigSnapshot() = parallelWorkflow(cancel = false)
    @Test fun destroyingActivityCancelsParallelRequestsWithoutLateWrites() = parallelWorkflow(cancel = true)

    private fun parallelWorkflow(cancel: Boolean) = withCatalog(List(10) { Color.rgb(it * 20, 40, 60) }) {
        val history = PhotoAnnotation("保留旧标注", emptyList(), "", PhotoFacets("不确定"))
        for (index in 1..2) db.insertAnnotation(photos[index].photoId, history, "old-model", "old-prompt")
        val oldRows = photos.map { annotationRows(db, it.photoId) }
        PhotoApi(collage = false).use { api ->
            val limit = if (cancel) 2 else 8
            val model = "parallel-${UUID.randomUUID()}"
            val config = InferenceConfig(api.endpoint, model, true, concurrency = limit, protocol = ApiProtocol.CHAT)
            annotate(config, 9)
            composeRule.waitUntil(15_000) { api.requests.size == limit }
            composeRule.onNodeWithTag("annotation_task_concurrency").assertTextEquals("并发 $limit/$limit")
            assertEquals(limit, api.peak.get())
            if (cancel) return@use cancelAndCheck(api, oldRows)
            // Every request, including the ninth refill, must use the original snapshot.
            SettingsStore(context).save(config.copy(endpoint = "http://127.0.0.1:1/v1", modelName = "changed", concurrency = 1))
            val active = api.requests.map { it.ids.single() }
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
            assertEquals((0..8).toSet(), api.requests.map { it.ids.single() }.toSet())
            assertEquals(9, api.requests.size)
            assertEquals(8, api.peak.get())
            assertTrue(api.requests.all { it.model == model })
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

    @Test fun collageGroupsMapReversedSlotsAndRejectPartialGroups() = collageWorkflow(false)
    @Test fun cancelledCollageGroupsDoNotRefillOrWriteLate() = collageWorkflow(true)

    private fun collageWorkflow(cancel: Boolean) = withCatalog(List(18) { Color.rgb(it * 12, 40, 60) }) {
        val history = PhotoAnnotation("历史保留", emptyList(), "", PhotoFacets("不确定"))
        for (i in 8..15) db.insertAnnotation(photos[i].photoId, history, "previous", "previous")
        val before = photos.map { annotationRows(db, it.photoId) }
        val originalBytes = photos.map(::original)
        PhotoApi(collage = true).use { api ->
            api.rejectSecond = true
            val config = InferenceConfig(api.endpoint, "collage-${UUID.randomUUID()}", true,
                concurrency = 2, mergeCount = 8, protocol = ApiProtocol.CHAT)
            annotate(config, 17)
            composeRule.waitUntil(15_000) { api.requests.size == 2 }
            composeRule.onNodeWithTag("annotation_task_concurrency").assertTextEquals("并发 2/2")
            composeRule.onNodeWithTag("annotation_task_batch").assertTextEquals("每组最多 8 张 · 正在处理 16 张")
            assertEquals(2, api.peak.get())
            if (cancel) {
                cancelAndCheck(api, before)
            } else {
                SettingsStore(context).save(config.copy(endpoint = "http://127.0.0.1:1/v1", mergeCount = 1, concurrency = 1))
                composeRule.onRoot().saveRoadmapScreenshot("collage-task-progress.png")
                api.release.countDown()
                waitUntilAnnotationEnabled()
                composeRule.onNodeWithTag("annotation_task_counts").assertTextContains("成功 9 · 失败 8", substring = true)
                composeRule.onNodeWithTag("annotation_task_concurrency").assertTextEquals("并发 0/2")
                assertEquals(3, api.requests.size)
                assertEquals(listOf(1, 8, 8), api.requests.map { it.ids.size }.sorted())
                assertEquals((0..16).toSet(), api.requests.flatMap { it.ids }.toSet())
                assertTrue(api.requests.all { it.model == config.modelName && it.maxTokens == 1536 * it.ids.size })
                for ((i, photo) in photos.withIndex()) {
                    val rows = annotationRows(db, photo.photoId)
                    if (i in 8..15 || i == 17) assertEquals(before[i], rows)
                    else {
                        assertEquals("合图照片 $i", rows.single()["caption"])
                        assertEquals(BatchAnnotationContract.PROMPT_VERSION, rows.single()["prompt_version"])
                        assertEquals(config.modelName, rows.single()["model_name"])
                    }
                }
                assertEquals((8..15).map { photos[it].photoId }.toSet(),
                    db.pendingSelectedPhotos(config.modelName, BatchAnnotationContract.compatiblePromptVersions).map { it.photoId }.toSet())
            }
            photos.forEachIndexed { index, photo -> assertTrue(originalBytes[index].contentEquals(original(photo))) }
        }
    }

    @Test fun collageRetriesOnlyContextOverflowAndNeverSplitsOrSendsUnreadableGroup() {
        requireWorkflowEmulator()
        PhotoWallFixtures(context).use { fixtures ->
            val photos = (0..1).map { fixtures.png(Color.rgb(it * 12, 40, 60), System.currentTimeMillis(), 320, 320) }
            PhotoApi(collage = true).use { api ->
                api.release.countDown()
                api.overflowFirst = true
                ApiVlmClient(context.contentResolver, InferenceConfig(api.endpoint, "retry", true, mergeCount = 8, protocol = ApiProtocol.CHAT)).use { client ->
                    val uris = photos.map { Uri.parse(it.uri) }
                    assertEquals(listOf("合图照片 0", "合图照片 1"), client.annotateGroup(uris).map { it.caption })
                    assertEquals(listOf(1024, 768), api.requests.map { it.edge })
                    assertTrue(api.requests.all { it.ids == listOf(0, 1) })
                    val n = api.requests.size
                    org.junit.Assert.assertThrows(Exception::class.java) {
                        client.annotateGroup(listOf(uris.first(), Uri.parse("content://media/external/images/media/999999999")))
                    }
                    assertEquals(n, api.requests.size)
                    api.status = 500
                    org.junit.Assert.assertThrows(Exception::class.java) { client.annotateGroup(uris) }
                    assertEquals(n + 1, api.requests.size)
                    api.status = 200
                    api.finishReason = "length"
                    org.junit.Assert.assertThrows(Exception::class.java) { client.annotateGroup(uris) }
                    assertEquals(n + 2, api.requests.size)
                }
            }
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

    private class MockChatApi(private val searchPlan: JSONObject? = null) :
        MockApiServer<HttpRequest>(waitSeconds = 30, timeout = 3_000, allowDisconnect = searchPlan != null) {
        val apiKey = "mock-chat-api-test-key"

        override fun parse(request: HttpRequest): HttpRequest {
            check(request.path != "/v1/chat/completions" ||
                request.header.lines().any { it.equals("Authorization: Bearer $apiKey", true) })
            return request
        }

        override fun reply(request: HttpRequest, number: Int): MockResponse {
            val code = if (request.path == "/v1/chat/completions") status else 503
            if (code != 200) return MockResponse(code, """{"error":{"code":"invalid_api_key"}}""")
            val content = searchPlan ?: JSONObject()
                .put("caption", "一个人站在室内")
                .put("tags", JSONArray().put("人物"))
                .put("visible_text", "")
                .put("facets", JSONObject().put("daylight", "室内")
                    .put("sky", JSONArray()).put("objects", JSONArray())
                    .put("people", JSONArray().put(JSONObject().put("presentation", "不确定").put("count", 1)))
                    .put("actions", JSONArray()).put("scenes", JSONArray()).put("weather", JSONArray()))
            return MockResponse(code, chatReply(content.toString(), role = "assistant"))
        }
    }

    private data class Submission(val ids: List<Int>, val edge: Int, val model: String, val maxTokens: Int)

    private class PhotoApi(private val collage: Boolean) :
        MockApiServer<Submission>(waitSeconds = 60, concurrent = true) {
        private val later = CountDownLatch(1)
        @Volatile var rejectSecond = false
        @Volatile var overflowFirst = false
        @Volatile var finishReason = "stop"

        override fun parse(request: HttpRequest): Submission {
            check(request.header.startsWith("POST /v1/chat/completions ") && request.body.isNotEmpty())
            val body = JSONObject(request.body)
            val content = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
            val url = content.getJSONObject(1).getJSONObject("image_url").getString("url")
            return withJpeg(url.substringAfter(',')) { bitmap ->
                val edge = maxOf(bitmap.width, bitmap.height)
                val model = body.getString("model")
                if (!collage) {
                    val id = (Color.red(bitmap.getPixel(0, 0)) + 10) / 20
                    return@withJpeg Submission(listOf(id), edge, model, 0)
                }
                val contract = body.getJSONObject("response_format").getJSONObject("json_schema")
                check(contract.getString("name") == "photo_annotation_batch")
                check(content.length() == 2)
                val count = contract.getJSONObject("schema").getJSONObject("properties").getJSONObject("photos").getInt("maxItems")
                val grid = CollageLayout.create(count, edge)
                val ids = (0 until count).map { index ->
                    val x = index % grid.columns * grid.cell + grid.cell / 2
                    val y = index / grid.columns * grid.cell + grid.cell / 2
                    (Color.red(bitmap.getPixel(x, y)) + 6) / 12
                }
                Submission(ids, edge, model, body.getInt("max_tokens"))
            }
        }

        private fun annotation(caption: String) = JSONObject("""{
            "tags":[],"visible_text":"","facets":{"daylight":"不确定","sky":[],"objects":[],
            "people":[],"actions":[],"scenes":[],"weather":[]}}""").put("caption", caption)

        override fun reply(request: Submission, number: Int): MockResponse {
            val ids = request.ids
            if (!collage) {
                val id = ids.single()
                if (id == 0) check(later.await(20, TimeUnit.SECONDS))
                if (id == 1) return MockResponse(429, """{"error":{"code":"rate_limit"}}""")
                val content = if (id == 2) "{}" else annotation("测试照片 $id").toString()
                return MockResponse(200, chatReply(content))
            }
            val code = if (overflowFirst && number == 1) 413 else status
            if (code != 200) {
                val error = if (code == 413) "context_length_exceeded" else "failure"
                return MockResponse(code, """{"error":{"code":"$error"}}""")
            }
            val photos = ids.indices.reversed().map { index ->
                val slot = if (rejectSecond && 8 in ids && index == ids.lastIndex) 1 else index + 1
                JSONObject().put("slot", slot).put("annotation", annotation("合图照片 ${ids[index]}"))
            }
            val result = JSONObject().put("photos", JSONArray(photos))
            return MockResponse(code, chatReply(result.toString(), finishReason))
        }

        override fun sent(request: Submission) {
            if (!collage && request.ids.single() == 8) later.countDown()
        }

        override fun cancelRelease() {
            super.cancelRelease()
            later.countDown()
        }
    }
}
