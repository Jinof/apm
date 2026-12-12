package com.jinof.apm

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class ApiConnectionSettingsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val settingsFile get() = File(context.noBackupFilesDir, "external-api.enc")
    private val store get() = SettingsStore(context)
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun wifiChoice(name: String) = hasText(name) and hasAnyAncestor(hasTestTag("wifi_list"))

    @Test fun wifiPickerSelectsOnlyTheDraftNameAndLabelsConfiguredNetworks() = withSettings { original ->
        val saved = original.copy(wifiSsid = "客厅 Wi-Fi", lanEndpoint = "http://10.0.0.9/v1")
        store.saveProfile("second", "另一个 API", saved.copy(apiKey = "another-key"))
        val bytes = settingsFile.readBytes()
        launchSettings().use { activity ->
            reveal("edit_profile_default").performClick()
            reveal("choose_wifi").performClick()
            rule.onNodeWithTag("system_wifi_settings").assertExists()
            rule.onNodeWithText("关闭").performClick()
            reveal("wifi_ssid_input").assertTextContains("")
            reveal("lan_endpoint_input").performTextReplacement("http://10.0.0.1/v1")
            reveal("choose_wifi").performClick()
            activity.recreate()
            rule.onNode(wifiChoice(saved.wifiSsid)).assertTextContains("API 已配置").performClick()
            rule.onNodeWithTag("wifi_list").assertDoesNotExist()
            reveal("wifi_ssid_input").assertTextContains(saved.wifiSsid)
            reveal("lan_endpoint_input").assertTextContains("http://10.0.0.1/v1")
            assertTrue(bytes.contentEquals(settingsFile.readBytes()))
            reveal("save_settings").performClick()
            assertEquals(original.copy(wifiSsid = saved.wifiSsid, lanEndpoint = "http://10.0.0.1/v1"), store.load())
            reveal("add_api_profile").performClick()
            reveal("choose_wifi").performClick()
            rule.onAllNodes(wifiChoice(saved.wifiSsid)).assertCountEquals(1)
            rule.onNode(wifiChoice(saved.wifiSsid)).performClick()
            reveal("wifi_ssid_input").assertTextContains(saved.wifiSsid)
            reveal("api_editor_back").performClick()
            rule.onNodeWithTag("discard_profile_changes").performClick()
            assertEquals(2, store.loadProfiles().profiles.size)
        }
    }

    @Test fun wifiPickerRemembersARealConnectionAcrossDisconnectOnlyAfterOptIn() {
        org.junit.Assume.assumeTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish") &&
            InstrumentationRegistry.getArguments().getString("apmWifiSwitch") == "true")
        fun wifi(enabled: Boolean) {
            val command = if (enabled) "svc wifi enable" else "svc wifi disable"
            val result = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(result).use { it.readBytes() }
        }
        val name = "AndroidWifi"
        val history = File(context.noBackupFilesDir, "wifi-history.enc")
        check(!history.exists())
        withSettings { saved ->
            store.saveProfile("office", "办公室", saved.copy(wifiSsid = "Office", lanEndpoint = "http://10.0.0.2/v1"))
            val bytes = settingsFile.readBytes()
            launchSettings().use {
                reveal("edit_profile_default").performClick()
                reveal("choose_wifi").performClick()
                rule.onNode(wifiChoice(name)).assertTextContains("当前连接")
                assertFalse(history.exists())
                rule.onNodeWithTag("remember_wifi").assertIsOff().performClick()
                rule.waitUntil(5_000) { store.loadWifiHistory() == listOf(name) }
                rule.onNode(isDialog()).saveRoadmapScreenshot("wifi-picker-connected.png")
                rule.onNode(wifiChoice(name)).performClick()
                reveal("wifi_ssid_input").assertTextContains(name)
                assertEquals(saved, store.load())
            }
            try {
                wifi(false)
                rule.waitUntil(10_000) { context.readWifi().ssid == null }
                launchSettings().use {
                    reveal("edit_profile_default").performClick()
                    reveal("choose_wifi").performClick()
                    rule.waitUntil(5_000) { rule.onAllNodes(wifiChoice(name)).fetchSemanticsNodes().isNotEmpty() }
                    rule.onNode(isDialog()).saveRoadmapScreenshot("wifi-picker-history.png")
                    rule.onNode(wifiChoice(name)).assertTextContains("最近连接").performClick()
                    reveal("wifi_ssid_input").assertTextContains(name)
                    reveal("lan_endpoint_input").performTextReplacement("http://10.0.0.1/v1")
                    reveal("wifi_route_status").assertTextContains("当前使用 Base URL", substring = true)
                    reveal("choose_wifi").performClick()
                    rule.onNodeWithTag("remember_wifi").assertIsOn().performClick()
                    rule.waitUntil(5_000) { !history.exists() }
                    rule.onNode(wifiChoice(name)).assertDoesNotExist()
                    rule.onNode(wifiChoice("Office")).assertExists()
                    // Enable while offline, then reconnect with the picker closed.
                    rule.onNodeWithTag("remember_wifi").assertIsOff().performClick()
                    rule.waitUntil(5_000) { store.loadWifiHistory() == emptyList<String>() }
                    rule.onNodeWithText("关闭").performClick()
                    reveal("wifi_ssid_input").assertTextContains(name)
                    wifi(true)
                    rule.waitUntil(20_000) { store.loadWifiHistory() == listOf(name) }
                    reveal("wifi_route_status").assertTextContains("当前使用内网地址", substring = true)
                    assertTrue(bytes.contentEquals(settingsFile.readBytes()))
                }
            } finally {
                wifi(true)
                if (history.exists()) store.saveWifiHistory(null)
            }
        }
    }

    @Test fun wifiPairSurvivesRotationAndCanBeRemovedWithoutChangingTheBase() = withSettings { saved ->
        val configured = saved.copy(wifiSsid = "家庭 Wi-Fi", lanEndpoint = "http://192.168.1.5:3000/v1")
        launchSettings().use { activity ->
            reveal("edit_profile_default").performClick()
            reveal("wifi_ssid_input").performTextReplacement(configured.wifiSsid)
            reveal("save_settings").performClick()
            reveal("api_settings_status").assertTextContains("同时填写", substring = true)
            assertEquals(saved, store.load())
            reveal("lan_endpoint_input").performTextReplacement(configured.lanEndpoint)
            activity.recreate()
            reveal("wifi_ssid_input").assertTextContains(configured.wifiSsid)
            reveal("lan_endpoint_input").assertTextContains(configured.lanEndpoint)
            reveal("save_settings").performClick()
            assertEquals(configured, store.load())
            reveal("edit_profile_default").performClick()
            reveal("wifi_ssid_input").performTextClearance()
            reveal("lan_endpoint_input").performTextClearance()
            rule.onNodeWithTag("wifi_route_status").assertDoesNotExist()
            reveal("save_settings").performClick()
            assertEquals(saved, store.load())
        }
    }

    @Test fun wifiDraftRoutesDiscoveryAndTestToOneServer() {
        val state = InstrumentationRegistry.getArguments().getString("apmWifiState")
        org.junit.Assume.assumeTrue(state in listOf("connected", "mismatch", "denied", "locationOff", "disconnected"))
        val matched = state == "connected"
        withSettings { original ->
            MockChatConnectionServer().use { base -> MockChatConnectionServer().use { lan ->
                val chosen = if (matched) lan else base
                val other = if (matched) base else lan
                val config = original.copy(endpoint = base.endpoint, allowRemote = true, protocol = ApiProtocol.MESSAGES,
                    wifiSsid = if (state == "mismatch") "androidwifi" else "AndroidWifi", lanEndpoint = lan.endpoint)
                launchSettings().use { activity ->
                    awaitStartup(activity)
                    reveal("edit_profile_default").performClick()
                    reveal("endpoint_input").performTextReplacement(config.endpoint)
                    reveal("wifi_ssid_input").performTextReplacement(config.wifiSsid)
                    reveal("lan_endpoint_input").performTextReplacement(config.lanEndpoint)
                    val expected = when (state) {
                        "connected" -> "当前使用内网地址"
                        "mismatch" -> "名称不匹配"
                        "denied" -> "未授权"
                        "locationOff" -> "系统定位已关闭"
                        else -> "未识别到 Wi-Fi"
                    }
                    reveal("wifi_route_status").assertTextContains(expected, substring = true)
                    if (state == "denied") reveal("wifi_permission").assertIsEnabled()
                    reveal("protocol_anthropic-messages").performClick()
                    reveal("editing_api_profile").performScrollTo()
                    rule.onRoot().saveRoadmapScreenshot("wifi-$state.png")
                    reveal("remote_consent").performClick()
                    assertTrue(base.requests.isEmpty() && lan.requests.isEmpty())
                    reveal("fetch_models").performClick()
                    rule.waitUntil(10_000) { rule.onAllNodesWithTag("model_list").fetchSemanticsNodes().isNotEmpty() }
                    rule.onNodeWithText("关闭").performClick()
                    assertEquals(listOf("/v1/models", "/v1/models?after_id=vision-a"), chosen.requests.map { it.path })
                    val profiles = store.loadProfiles()
                    assertEquals(original, profiles.active.config)
                    assertEquals(listOf("vision-a", "vision-b"), profiles.modelsFor(config.copy(endpoint = chosen.endpoint)))
                    assertTrue(profiles.modelsFor(config.copy(endpoint = other.endpoint)).isEmpty())
                    chosen.status = 401
                    reveal("test_model_api").performClick()
                    awaitResult("API 鉴权失败")
                    chosen.status = 200
                    reveal("test_model_api").performClick()
                    awaitResult("连接成功")
                    reveal("model_api_test_status").assertTextContains(if (matched) "内网" else "Base URL", substring = true)
                    assertEquals(4, chosen.requests.size)
                    assertTrue(other.requests.isEmpty())
                    assertTrue(chosen.requests.none { it.body.contains(config.wifiSsid) || it.header.contains(config.wifiSsid) })
                    reveal("save_settings").performClick()
                    reveal("api_address_default").assertTextContains(chosen.endpoint, substring = true)
                    assertEquals(config, store.load())
                    assertEquals(chosen.endpoint, store.forRequest().endpoint)
                }
            } }
        }
    }

    @Test fun testsUnsavedDraftWithGeneratedImageAndBlocksDuplicateRequests() = withSettings { saved ->
        MockChatConnectionServer(holdResponse = true).use { server ->
            launchSettings().use { activity ->
                fillDraft(server)
                assertEquals(0, server.requests.size)
                reveal("test_model_api").performClick()
                rule.waitUntil(5_000) { server.requests.size == 1 }
                rule.onNodeWithTag("test_model_api").assertIsNotEnabled()
                for (tag in listOf("choose_wifi", "wifi_ssid_input", "lan_endpoint_input", "model_input", "decrease_api_concurrency", "increase_api_concurrency",
                    "increase_merge_count", "decrease_merge_count")) reveal(tag).assertIsNotEnabled()
                rule.onNodeWithTag("add_api_profile").assertDoesNotExist()
                reveal("api_editor_back").assertIsNotEnabled()
                activity.recreate()
                reveal("test_model_api").assertIsNotEnabled()
                reveal("api_editor_back").assertIsNotEnabled()
                assertEquals(1, server.requests.size)
                server.release.countDown()
                awaitResult("连接成功：draft-model")
                assertEquals(saved, store.load())
                assertEquals(1, server.requests.size)
                val request = server.requests.single()
                assertTrue(request.header.startsWith("POST /v1/chat/completions "))
                assertTrue(request.header.contains("Authorization: Bearer draft-test-key"))
                val payload = JSONObject(request.body)
                assertEquals("draft-model", payload.getString("model"))
                val content = payload.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
                val url = content.getJSONObject(1).getJSONObject("image_url").getString("url")
                assertTrue(url.startsWith("data:image/jpeg;base64,"))
                assertTestImage(url.substringAfter(','))
                val format = payload.getJSONObject("response_format").getJSONObject("json_schema")
                assertEquals("photo_annotation", format.getString("name"))
                assertTrue(format.getBoolean("strict"))
                assertFalse(format.getJSONObject("schema").getJSONObject("properties").has("subject_mentions"))
                reveal("model_input").performTextReplacement("edited-model")
                reveal("model_api_test_status").assertTextEquals("")
                assertEquals(saved, store.load())
            }
        }
    }

    @Test fun reportsAuthenticationAndSchemaFailuresThenCanRetry() = withSettings { saved ->
        MockChatConnectionServer().use { server ->
            launchSettings().use {
                fillDraft(server)
                server.status = 401
                reveal("test_model_api").performClick()
                awaitResult("API 鉴权失败")
                rule.onNodeWithTag("model_api_test_status").assertTextContains("测试失败", substring = true)
                assertEquals(0, rule.onAllNodes(hasText("secret-server-body", substring = true)).fetchSemanticsNodes().size)
                server.status = 200
                server.content = "{\"ok\":true}"
                reveal("test_model_api").performClick()
                awaitResult("模型返回的标注不符合要求")
                server.content = MockChatConnectionServer.validAnnotation
                reveal("test_model_api").performClick()
                awaitResult("连接成功：draft-model")
                assertEquals(3, server.requests.size)
                assertEquals(saved, store.load())
            }
        }
    }

    @Test fun requiresConsentAndRecommendationsOnlyFillTheDraft() = withSettings { saved ->
        MockChatConnectionServer().use { server ->
            launchSettings().use {
                fillDraft(server, consent = false)
                reveal("test_model_api").performClick()
                awaitResult("请允许将照片和搜索请求发送到此 API")
                assertEquals(0, server.requests.size)
                reveal("recommend_qwen3.6-35b-a3b").performClick()
                reveal("model_input").assertTextContains("qwen3.6-35b-a3b")
                reveal("endpoint_input").assertTextContains(server.endpoint)
                reveal("model_api_test_status").assertTextEquals("")
                assertEquals(saved, store.load())
                assertEquals(0, server.requests.size)
                rule.onNodeWithTag("visual_model_recommendations").assertDoesNotExist()
                rule.onNodeWithTag("open_identity_settings").assertDoesNotExist()
                rule.onNodeWithText("功能类别：多模态模型").performScrollTo().assertIsDisplayed()
                rule.onNodeWithText("用途：生成描述、标签、识别图片文字，规划自然语言搜索").performScrollTo().assertIsDisplayed()
            }
        }
    }

    @Test fun namedProfilesRequireExplicitSwitchAndKeepDraftAcrossRotation() = withSettings {
        MockChatConnectionServer().use { home ->
            MockChatConnectionServer().use { away ->
                val homeConfig = InferenceConfig(home.endpoint, "home-model", true, "home-test-key", concurrency = 2, protocol = ApiProtocol.CHAT)
                store.save(homeConfig)
                launchSettings().use { activity ->
                    reveal("add_api_profile").performClick()
                    val empty = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString(""))
                    reveal("endpoint_input").assert(empty)
                    reveal("api_key_input").assert(empty)
                    reveal("remote_consent").assertIsOff()
                    reveal("api_concurrency").assertTextEquals("8")
                    reveal("increase_api_concurrency").assertIsNotEnabled()
                    repeat(7) { reveal("decrease_api_concurrency").performClick() }
                    reveal("api_concurrency").assertTextEquals("1")
                    reveal("decrease_api_concurrency").assertIsNotEnabled()
                    repeat(3) { reveal("increase_api_concurrency").performClick() }
                    reveal("api_concurrency").assertTextEquals("4")
                    reveal("api_merge_count").assertTextEquals("1")
                    reveal("decrease_merge_count").assertIsNotEnabled()
                    repeat(7) { reveal("increase_merge_count").performClick() }
                    reveal("api_merge_count").assertTextEquals("8")
                    reveal("increase_merge_count").assertIsNotEnabled()
                    reveal("profile_name_input").performTextReplacement("外出")
                    reveal("endpoint_input").performTextReplacement(away.endpoint)
                    reveal("model_input").performTextReplacement("away-model")
                    reveal("api_key_input").performTextReplacement("away-test-key")
                    reveal("remote_consent").performClick()
                    activity.recreate()
                    reveal("api_concurrency").assertTextEquals("4")
                    reveal("api_merge_count").assertTextEquals("8")
                    rule.onRoot().saveRoadmapScreenshot("merge-settings.png")
                    reveal("profile_name_input").assertTextContains("外出")
                    rule.onRoot().saveRoadmapScreenshot("api-editor.png")
                    reveal("model_input").assertTextContains("away-model")
                    reveal("remote_consent").assertIsOn()
                    reveal("save_settings").performClick()
                    rule.onNodeWithTag("api_profile_editor").assertDoesNotExist()
                    val profile = store.loadProfiles().profiles.single { it.name == "外出" }
                    assertEquals("away-test-key", profile.config.apiKey)
                    assertEquals(4, profile.config.concurrency)
                    assertEquals(8, profile.config.mergeCount)
                    assertEquals(homeConfig, store.load())
                    assertEquals(0, home.requests.size + away.requests.size)
                    val homeSwitch = reveal("activate_profile_default")
                    val awaySwitch = reveal("activate_profile_${profile.id}")
                    val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
                    homeSwitch.assert(switchRole).assertIsOn().assertIsNotEnabled()
                    awaySwitch.assert(switchRole).assertIsOff().assertIsEnabled()
                        .assertContentDescriptionEquals("启用配置 外出").performClick()
                    homeSwitch.assertIsOff().assertIsEnabled()
                    awaySwitch.assertIsOn().assertIsNotEnabled()
                    assertEquals(0, home.requests.size + away.requests.size)
                    assertEquals(profile.config, store.load())
                    reveal("active_api_profile").assertTextEquals("当前使用：外出")
                    rule.onRoot().saveRoadmapScreenshot("api-profiles.png")
                    reveal("edit_profile_${profile.id}").performClick()
                    reveal("test_model_api").performClick()
                    awaitResult("连接成功：away-model")
                    assertEquals(0, home.requests.size)
                    assertEquals(1, away.requests.size)
                    assertTrue(away.requests.single().header.contains("Authorization: Bearer away-test-key"))
                    val payload = JSONObject(away.requests.single().body)
                    assertEquals("away-model", payload.getString("model"))
                    assertTrue(away.requests.single().header.startsWith("POST /v1/responses "))
                    assertEquals("photo_annotation", payload.getJSONObject("text").getJSONObject("format").getString("name"))
                    val parts = payload.getJSONArray("input").getJSONObject(0).getJSONArray("content")
                    assertEquals(2, parts.length())
                    assertEquals("input_image", parts.getJSONObject(1).getString("type"))
                    reveal("delete_api_profile").assertIsNotEnabled()
                    reveal("api_editor_back").performClick()
                    reveal("activate_profile_default").performClick()
                    reveal("edit_profile_default").performClick()
                    reveal("test_model_api").performClick()
                    awaitResult("连接成功：home-model")
                    assertEquals(1, home.requests.size)
                    assertTrue(home.requests.single().header.contains("Authorization: Bearer home-test-key"))
                    reveal("api_editor_back").performClick()
                    reveal("edit_profile_${profile.id}").performClick()
                    reveal("delete_api_profile").performClick()
                    rule.onNodeWithTag("confirm_delete_profile").performClick()
                    assertEquals(ApiProfiles.single(homeConfig), store.loadProfiles())
                }
                launchSettings().use {
                    reveal("active_api_profile").assertTextEquals("当前使用：默认配置")
                }
            }
        }
    }

    @Test fun returningWithUnsavedEditsNeedsExplicitDiscardAndNeverSavesOrSends() = withSettings { saved ->
        store.saveProfile("away", "外出", InferenceConfig("https://example.test/v1", "away", false, "away-key"))
        val original = settingsFile.readBytes()
        launchSettings().use { activity ->
            reveal("edit_profile_default").performClick()
            reveal("model_input").performTextReplacement("unsaved-model")
            activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            rule.onNodeWithTag("keep_profile_changes").performClick()
            reveal("model_input").assertTextContains("unsaved-model")
            assertEquals(saved, store.load())
            reveal("api_editor_back").performClick()
            rule.onNodeWithTag("discard_profile_changes").performClick()
            rule.onNodeWithTag("api_profile_editor").assertDoesNotExist()
            assertTrue(original.contentEquals(settingsFile.readBytes()))
            reveal("activate_profile_away").performClick()
            assertFalse(store.load().allowRemote)
            assertEquals("away", store.load().modelName)
            assertEquals(saved, store.loadProfiles().profiles.single { it.id == "default" }.config)
        }
        launchSettings().use { scenario ->
            awaitStartup(scenario)
            reveal("activate_profile_away").assertIsOn().assertIsNotEnabled()
            reveal("activate_profile_default").assertIsOff().assertIsEnabled()
            rule.onRoot().saveRoadmapScreenshot("api-activation-switches.png")
            reveal("activate_profile_default").performClick()
            assertEquals(saved, store.load())
            reveal("edit_profile_default").performClick()
            reveal("model_input").assertTextContains(saved.modelName)
        }
    }

    @Test fun listPlacesAddAtTopAndEditActivateAtRightWithoutExposingSecrets() = withSettings { saved ->
        repeat(14) { index -> store.saveProfile("list-$index", "外出配置 $index 很长的名字",
            InferenceConfig("https://long-host-$index.example.test/proxy/path/v1", "long-model-name-$index", false, "private-secret-$index")) }
        val before = settingsFile.readBytes()
        launchSettings().use {
            rule.onNodeWithTag("api_profile_editor").assertDoesNotExist()
            rule.onNodeWithTag("endpoint_input").assertDoesNotExist()
            val add = reveal("add_api_profile").fetchSemanticsNode().boundsInRoot
            val name = rule.onNodeWithTag("api_profile_name_default", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val edit = reveal("edit_profile_default").fetchSemanticsNode().boundsInRoot
            val activate = reveal("activate_profile_default").fetchSemanticsNode().boundsInRoot
            assertTrue(add.bottom < name.top)
            assertTrue(edit.left >= name.right && activate.left >= edit.right)
            reveal("activate_profile_default").assertIsNotEnabled().assertTextContains("已启用")
            rule.onAllNodes(hasText("private-secret", substring = true)).assertCountEquals(0)
            reveal("edit_profile_list-13").assertIsDisplayed()
            reveal("add_api_profile").assertIsDisplayed() // Fixed above the scrollable list.
            reveal("edit_profile_list-13").performClick()
            reveal("endpoint_input").assertTextContains("https://long-host-13.example.test/proxy/path/v1")
            assertEquals(saved, store.load())
            reveal("api_editor_back").performClick()
            assertTrue(before.contentEquals(settingsFile.readBytes()))
        }
    }

    @Test fun invalidAddStaysInEditorAndCancelPreservesSavedConfiguration() = withSettings { saved ->
        val file = settingsFile
        val before = file.readBytes()
        launchSettings().use {
            reveal("add_api_profile").performClick()
            rule.onNodeWithTag("api_settings_list").assertDoesNotExist()
            reveal("endpoint_input").performTextReplacement("not a URL")
            reveal("model_input").performTextReplacement("draft-model")
            reveal("remote_consent").performClick()
            reveal("save_settings").performClick()
            rule.onNodeWithTag("api_profile_editor").assertExists()
            reveal("api_settings_status").assertTextContains("保存失败", substring = true)
            assertEquals(saved, store.load())
            assertTrue(before.contentEquals(file.readBytes()))
            reveal("api_editor_back").performClick()
            rule.onNodeWithTag("discard_profile_changes").performClick()
            assertEquals(1, store.loadProfiles().profiles.size)
            assertTrue(before.contentEquals(file.readBytes()))
        }
    }

    @Test fun discoversPersistsSelectsAndTestsAnAnthropicProvider() = withSettings { original ->
        MockChatConnectionServer().use { server ->
            val draft = InferenceConfig(server.endpoint.removeSuffix("/v1"), "vision-b", true, "catalog-key",
                protocol = ApiProtocol.MESSAGES)
            launchSettings().use {
                reveal("add_api_profile").performClick()
                reveal("profile_name_input").performTextReplacement("Vision Provider")
                reveal("endpoint_input").performTextReplacement(draft.endpoint)
                reveal("api_key_input").performTextReplacement(draft.apiKey)
                reveal("protocol_anthropic-messages").performClick()
                val order = listOf("profile_name_input", "endpoint_input", "api_key_input",
                    "protocol_openai-responses", "fetch_models", "model_input", "test_model_api")
                val tops = order.map { rule.onNodeWithTag(it).getUnclippedBoundsInRoot().top }
                assertEquals(tops.sorted(), tops)
                val left = rule.onNodeWithTag("protocol_openai-responses").getUnclippedBoundsInRoot()
                val right = rule.onNodeWithTag("protocol_anthropic-messages").getUnclippedBoundsInRoot()
                assertEquals(left.top, right.top)
                assertTrue(left.left < right.left && left.right < right.right)
                reveal("fetch_models").performClick()
                rule.waitUntil(10_000) { rule.onAllNodesWithTag("model_list").fetchSemanticsNodes().isNotEmpty() }
                rule.onNode(isDialog()).saveRoadmapScreenshot("provider-models.png")
                val lookups = server.requests.toList()
                assertEquals(2, lookups.size)
                assertTrue(lookups.last().header.startsWith("GET /v1/models?after_id=vision-a "))
                val lookup = lookups.first()
                assertTrue(lookup.header.startsWith("GET /v1/models "))
                assertTrue(lookup.header.contains("x-api-key: catalog-key", ignoreCase = true))
                assertTrue(lookup.body.isEmpty())
                assertEquals(listOf("vision-a", "vision-b"), store.loadProfiles().modelsFor(draft))
                assertEquals(original, store.load())
                rule.onNodeWithTag("model_option_vision-b").performClick()
                reveal("remote_consent").performClick()
                reveal("save_settings").performClick()
            }
            launchSettings().use { activity ->
                val profile = store.loadProfiles().profiles.single { it.name == "Vision Provider" }
                assertEquals(draft, profile.config)
                reveal("edit_profile_${profile.id}").performClick()
                awaitStartup(activity)
                rule.onRoot().saveRoadmapScreenshot("provider-card.png")
                reveal("model_input").assertTextContains("vision-b")
                reveal("choose_model").performClick()
                rule.onNodeWithTag("model_option_vision-a").assertExists()
                rule.onNodeWithText("关闭").performClick()
                assertEquals(2, server.requests.size)
                server.status = 401
                reveal("fetch_models").performClick()
                rule.waitUntil(10_000) { rule.onAllNodes(hasText("API 鉴权失败", substring = true)).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(listOf("vision-a", "vision-b"), store.loadProfiles().modelsFor(draft))
                reveal("model_input").assertTextContains("vision-b")
                server.status = 200
                reveal("test_model_api").performClick()
                awaitResult("连接成功：vision-b")
                val request = server.requests.last()
                assertTrue(request.header.startsWith("POST /v1/messages "))
                assertTrue(request.header.contains("anthropic-version: 2023-06-01", ignoreCase = true))
                val body = JSONObject(request.body)
                val parts = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
                assertEquals(2, parts.length())
                val source = parts.getJSONObject(0).getJSONObject("source")
                assertEquals("image/jpeg", source.getString("media_type"))
                assertTestImage(source.getString("data"))
                reveal("protocol_openai-responses").performClick()
                rule.onNodeWithTag("choose_model").assertDoesNotExist()
                assertEquals(4, server.requests.size)
            }
        }
    }

    @Test fun addApiShowsARoundedOutlineOverTheParentColor() {
        val backdrop = Color(0xFFFFE5CC)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                host.setContent {
                    ApmTheme {
                        MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(background = backdrop)) {
                            ModelSettingsScreen(isActive = true, onBackToAgent = {})
                        }
                    }
                }
            }
            val add = reveal("add_api_profile").assertIsDisplayed().assertHasClickAction()
            val pixels = add.captureToImage().toPixelMap()
            val x = pixels.width / 4
            val middle = pixels.height / 2
            assertEquals("No fill inside the button", backdrop, pixels[x, middle])
            val top = (0 until middle).first { pixels[x, it] != backdrop }
            assertTrue("The left edge is outlined", (0..2).any { pixels[it, middle] != backdrop })
            assertEquals("Rounded top-left corner", backdrop, pixels[2, top + 2])
            assertEquals("Rounded top-right corner", backdrop, pixels[pixels.width - 3, top + 2])
            add.performClick()
            reveal("profile_name_input").assertIsDisplayed()
        }
    }

    @Test fun providerFormUsesWhiteSurfacesSquareActionsAndPlainNotes() {
        launchSettings().use { scenario ->
            awaitStartup(scenario)
            scenario.onActivity { activity ->
                val bars = androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                assertTrue(bars.isAppearanceLightStatusBars)
                assertTrue(bars.isAppearanceLightNavigationBars)
            }
            val add = reveal("add_api_profile")
            add.performClick()
            reveal("protocol_anthropic-messages").performClick().assertIsSelected()
            val form = rule.onNodeWithTag("api_profile_editor").captureToImage().toPixelMap()
            assertEquals(Color.White, form[2, form.height / 2])
            val dock = rule.onNodeWithTag("bottom_dock").captureToImage().toPixelMap()
            assertEquals(Color.White, dock[2, dock.height / 2])
            rule.onRoot().saveRoadmapScreenshot("api-new.png")

            val note = reveal("multimodal_model_card").performScrollTo()
            val notes = note.captureToImage().toPixelMap()
            assertEquals(Color.White, notes[notes.width - 2, notes.height / 2])
            rule.onRoot().saveRoadmapScreenshot("api-notes.png")
            reveal("api_editor_back").performClick()
            rule.onNodeWithTag("discard_profile_changes").performClick()
            reveal("edit_profile_default").performClick()
            reveal("profile_name_input").assertIsDisplayed()
            reveal("protocol_openai-responses").performClick().assertIsSelected()
        }
    }

    private fun assertTestImage(data: String) = withJpeg(data) { bitmap ->
        assertEquals(64, bitmap.width)
        assertEquals(64, bitmap.height)
    }

    private fun awaitStartup(scenario: ActivityScenario<MainActivity>) {
        rule.waitUntil(5_000) {
            var ready = false
            scenario.onActivity { ready = it.findViewById<android.view.View>(R.id.startup_loading) == null }
            ready
        }
    }

    private fun launchSettings(): ActivityScenario<MainActivity> {
        val intent = Intent(context, MainActivity::class.java).putDockDestination(DockDestination.AGENT, showAgentSettings = true)
        val scenario = ActivityScenario.launch<MainActivity>(intent)
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("add_api_profile").fetchSemanticsNodes().isNotEmpty() }
        return scenario
    }

    private fun fillDraft(server: MockChatConnectionServer, consent: Boolean = true) {
        reveal("edit_profile_default").performClick()
        reveal("endpoint_input").performTextReplacement(server.endpoint)
        reveal("model_input").performTextReplacement("draft-model")
        reveal("api_key_input").performTextReplacement("draft-test-key")
        if (consent) reveal("remote_consent").performClick()
    }

    private fun reveal(tag: String): SemanticsNodeInteraction {
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasTestTag("api_profile_editor") or hasTestTag("api_settings_list")).fetchSemanticsNodes().isNotEmpty()
        }
        val node = rule.onNodeWithTag(tag)
        if (runCatching { node.assertIsDisplayed() }.isSuccess) return node
        if (rule.onAllNodesWithTag("api_profile_editor").fetchSemanticsNodes().isNotEmpty()) node.performScrollTo()
        else rule.onNodeWithTag("api_settings_list").performScrollToNode(hasTestTag(tag))
        return node
    }

    private fun awaitResult(text: String) {
        reveal("model_api_test_status")
        rule.waitUntil(10_000) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("model_api_test_status").assertTextContains(text, substring = true)
    }

    private fun withSettings(block: (InferenceConfig) -> Unit) {
        val file = settingsFile
        val original = file.takeIf { it.exists() }?.readBytes()
        val saved = InferenceConfig("http://127.0.0.1:1/v1", "saved-model", false, "saved-key", protocol = ApiProtocol.CHAT)
        store.save(saved)
        try { block(saved) } finally {
            if (original != null) file.writeBytes(original) else file.delete()
        }
    }
}

private class MockChatConnectionServer(holdResponse: Boolean = false) :
    MockApiServer<HttpRequest>(waitSeconds = 45, joinMillis = 5_000, holdResponse = holdResponse) {
    @Volatile var content = validAnnotation

    override fun parse(request: HttpRequest) = request

    override fun reply(request: HttpRequest, number: Int): MockResponse {
        val header = request.header
        val response = when {
            status != 200 -> "secret-server-body"
            header.startsWith("GET /v1/models ") -> """{"data":[{"id":"vision-a"}],"has_more":true,"last_id":"vision-a"}"""
            header.startsWith("GET ") -> """{"data":[{"id":"vision-a"},{"id":"vision-b"},{"id":"vision-a"}]}"""
            header.startsWith("POST /v1/responses ") -> JSONObject().put("status", "completed")
                .put("output", JSONArray().put(JSONObject().put("type", "message").put("content",
                    JSONArray().put(JSONObject().put("type", "output_text").put("text", content))))).toString()
            header.startsWith("POST /v1/messages ") -> JSONObject().put("stop_reason", "end_turn")
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", content))).toString()
            else -> chatReply(content)
        }
        return MockResponse(status, response)
    }

    companion object {
        val validAnnotation = """{"caption":"蓝色方块","tags":["蓝色"],"visible_text":"",
            "facets":{"daylight":"不确定","sky":[],"objects":[],"people":[],"actions":[],"scenes":[],"weather":[]}}"""
    }
}
