package com.jinof.apm

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AlbumSearchLayoutTest {
    @get:Rule val rule = createComposeRule()

    private val longTag = "城市公园里的步行路线".repeat(5)
    private val facets = PhotoFacets("天亮", emptyList(), emptyList(), emptyList(),
        emptyList(), listOf("公园"), listOf("晴天"))
    private val first = photo(1, listOf("公园", longTag, "湖边", "步道", "树木", "倒影"))
    private val second = photo(2, listOf("公园", longTag))

    @Test fun resultRowsShowOneThumbnailAndOnlyWrappingTagsAndCategories() {
        val results = listOf(first, second)
        showSearch(GalleryUiState(galleryPhotos = results.map(::galleryPhoto), search = SearchAvailability.derive(2, emptyList())),
            AlbumSearchState(query = "公园", result = KeywordSearchResults(results)))
        val row = rule.onNodeWithTag("search_result_p1").fetchSemanticsNode().boundsInRoot
        val next = rule.onNodeWithTag("search_result_p2").fetchSemanticsNode().boundsInRoot
        assertTrue(next.top >= row.bottom)
        assertEquals(row.left, next.left, 1f)
        val image = rule.onNodeWithTag("result_thumbnail_p1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val tags = first.annotation.tags.joinToString("、")
        val tagNode = rule.onNodeWithText(tags, useUnmergedTree = true)
        assertTrue(tagNode.fetchSemanticsNode().boundsInRoot.left >= image.right)
        assertWrappedInFull(tagNode, tags)
        val category = "天色 · 天亮\n场景 · 公园\n天气 · 晴天"
        val categoryNode = rule.onNode(hasText(category) and hasAnyAncestor(hasTestTag("search_result_p1")), true)
        assertTrue(categoryNode.fetchSemanticsNode().boundsInRoot.left >= image.right)
        for (other in listOf(first.caption, first.displayName, first.annotation.visibleText, first.modelName, "历史身份")) {
            rule.onNodeWithText(other, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test fun allTagsOpensBesideSubmitWrapsLongLabelsAndCanReachTheLastTag() {
        val rest = (3..66).map { photo(it, listOf("公园", "编号${it.toString().padStart(2, '0')}")) }
        val photos = (listOf(first, second) + rest).map(::galleryPhoto)
        var selected = ""
        showSearch(GalleryUiState(galleryPhotos = photos, search = SearchAvailability.fromGallery(photos)),
            AlbumSearchState(query = "原查询", result = KeywordSearchResults(listOf(first))), onTag = { selected = it })
        val button = rule.onNodeWithTag("all_tags_button")
        val submit = rule.onNodeWithContentDescription("提交搜索", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val browse = button.fetchSemanticsNode().boundsInRoot
        assertTrue(browse.right <= submit.left && browse.top < submit.center.y && browse.bottom > submit.center.y)
        button.performClick()
        val ranked = rule.onNodeWithTag("ranked_tags")
        val park = rule.onNode(hasText("公园") and hasText("66 张") and hasAnyAncestor(hasTestTag("ranked_tags")))
        val long = rule.onNode(hasText(longTag) and hasText("2 张") and hasAnyAncestor(hasTestTag("ranked_tags")))
        val firstBounds = park.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val secondBounds = long.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(firstBounds.top < secondBounds.top || firstBounds.top == secondBounds.top && firstBounds.left < secondBounds.left)
        val label = rule.onNode(hasText(longTag) and hasAnyAncestor(hasTestTag("ranked_tags")), useUnmergedTree = true)
        assertWrappedInFull(label, longTag)

        ranked.performScrollToKey("编号66")
        rule.onNode(hasText("编号66") and hasAnyAncestor(hasTestTag("ranked_tags"))).assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        rule.onNodeWithTag("all_tags_dialog").assertDoesNotExist()
        rule.onNodeWithTag("search_input").assertTextContains("原查询")
        rule.onNodeWithTag("search_result_p1").assertIsDisplayed()

        button.performClick()
        park.performClick()
        rule.onNodeWithTag("all_tags_dialog").assertDoesNotExist()
        rule.runOnIdle { assertEquals("公园", selected) }
    }

    @Test fun emptyAlbumHasAnEmptyTagDialog() {
        showSearch(GalleryUiState())
        val toggle = rule.onNodeWithTag("album_agent_search_switch")
        for (agent in listOf(false, true)) {
            if (agent) toggle.performClick().assertIsOn()
            rule.onNodeWithTag("search_input").assertIsNotEnabled()
            rule.onNodeWithText("完成一次标注后即可搜索", useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithTag("search_suggestions").assertDoesNotExist()
        }
        rule.onNodeWithTag("all_tags_button").performClick()
        rule.onNodeWithText("暂无标签").assertIsDisplayed()
        rule.onNodeWithText("关闭").performClick()
        rule.onNodeWithTag("search_input").assertIsNotEnabled()
    }

    @Test fun agentResultsUseThePhotoRowAndOpenTheSelectedPhoto() {
        val result = AgentSearchResult(AgentSearchPlan("查找公园", listOf("公园"), "any"),
            listOf(SearchSkillInvocation("公园", 2)), listOf(first, second))
        var opened: Pair<String, String>? = null
        val photos = result.photos.map(::galleryPhoto)
        showSearch(GalleryUiState(galleryPhotos = photos, search = SearchAvailability.fromGallery(photos)),
            AlbumSearchState(query = "周末去哪儿散步", agentEnabled = true, result = result),
            onPhoto = { id, uri -> opened = id to uri }, direction = LayoutDirection.Rtl)
        val title = rule.onNodeWithTag("album_search_title").fetchSemanticsNode().boundsInRoot
        val toggle = rule.onNodeWithTag("album_agent_search_switch").assertIsOn().fetchSemanticsNode().boundsInRoot
        assertTrue(toggle.left >= title.right && toggle.center.y in title.top..title.bottom)
        rule.onNodeWithTag("album_agent_plan").assertTextEquals("查找公园")
        rule.onNodeWithTag("album_search").performScrollToKey(second.photoId)
        rule.onNodeWithTag("result_thumbnail_p2", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("search_result_p2").performClick()
        rule.runOnIdle { assertEquals(second.photoId to second.uri, opened) }
    }

    @Test fun switchingEnginesKeepsTheQueryFieldAndTagControls() {
        val labels = listOf("公园", "湖边", "步道")
        val submitted = mutableListOf<String>()
        showSearch(GalleryUiState(galleryPhotos = listOf(first, second).map(::galleryPhoto),
            search = SearchAvailability.derive(2, labels)), onTag = { submitted += it })
        val field = rule.onNodeWithTag("search_input")
        val directory = rule.onNodeWithTag("all_tags_button")
        val toggle = rule.onNodeWithTag("album_agent_search_switch")
        val placeholder = rule.onNodeWithText("搜索描述、物体、动作或场景", useUnmergedTree = true)
        val chips = labels.map { label -> rule.onNode(hasText(label) and hasAnyAncestor(hasTestTag("search_suggestions"))) }
        val controls = listOf(field, directory, rule.onNodeWithContentDescription("提交搜索", useUnmergedTree = true)) + chips
        fun bounds() = controls.map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }

        placeholder.assertIsDisplayed()
        val baseline = bounds()
        toggle.performClick().assertIsOn()
        placeholder.assertIsDisplayed()
        assertEquals(baseline, bounds())
        rule.onNodeWithText("提交后使用当前 API 规划搜索").assertDoesNotExist()
        field.performTextReplacement("周末散步")
        toggle.performClick().assertIsOff()
        field.assertTextContains("周末散步")
        rule.onNodeWithTag("album_search").saveRoadmapScreenshot("search-form-keyword.png")
        toggle.performClick().assertIsOn()
        field.assertTextContains("周末散步")
        rule.onNodeWithTag("album_search").saveRoadmapScreenshot("search-form-agent.png")
        rule.runOnIdle { assertTrue(submitted.isEmpty()) }
        chips[1].performClick()
        directory.performClick()
        rule.onNode(hasText("公园") and hasAnyAncestor(hasTestTag("ranked_tags"))).performClick()
        rule.runOnIdle { assertEquals(listOf("湖边", "公园"), submitted) }
    }

    @Test fun agentPageContainsAnnotationAndSettings() {
        var settingsOpened = false
        var direction by mutableStateOf(LayoutDirection.Rtl)
        rule.setContent {
            ApmTheme {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    AgentScreen(GalleryUiState(), {}, {}, {}, onSettings = { settingsOpened = true })
                }
            }
        }
        val title = rule.onNodeWithTag("agent_title").fetchSemanticsNode().boundsInRoot
        val settings = rule.onNodeWithTag("agent_settings")
        val action = settings.fetchSemanticsNode().boundsInRoot
        assertTrue(action.left > title.right && action.center.y in title.top..title.bottom)
        settings.performClick()
        rule.runOnIdle { assertTrue(settingsOpened) }
        rule.onNodeWithTag("annotate_selected").assertIsNotEnabled()
        val labels = mapOf("select_annotation_photos" to "选择照片", "annotate_selected" to "标注所选 (0)", "annotate_all" to "开始全量标注")
        for (layoutDirection in listOf(LayoutDirection.Rtl, LayoutDirection.Ltr)) {
            rule.runOnIdle { direction = layoutDirection }
            val first = rule.onNodeWithTag("select_annotation_photos").getUnclippedBoundsInRoot()
            for ((tag, label) in labels) {
                val button = rule.onNodeWithTag(tag).assertIsDisplayed().assertHasClickAction().getUnclippedBoundsInRoot()
                val icon = rule.onNode(hasTestTag("annotation_action_icon") and hasAnyAncestor(hasTestTag(tag)),
                    useUnmergedTree = true).getUnclippedBoundsInRoot()
                val text = rule.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
                assertEquals(first.left, button.left)
                assertEquals(first.right, button.right)
                assertEquals("Left icon inset for $tag", 16f, (icon.left - button.left).value, 0.5f)
                assertEquals("Icon to text gap for $tag", 8f, (text.left - icon.right).value, 0.5f)
            }
        }
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        rule.onNodeWithTag("album_agent_search_switch").assertDoesNotExist()
    }

    private fun assertWrappedInFull(node: SemanticsNodeInteraction, text: String) {
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { getLayout ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(getLayout(layouts))
            val layout = layouts.single()
            assertTrue(layout.lineCount > 1)
            assertFalse(layout.hasVisualOverflow)
            assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
        }
    }

    private fun showSearch(
        state: GalleryUiState,
        initial: AlbumSearchState = AlbumSearchState(),
        onTag: (String) -> Unit = {},
        onPhoto: (String, String) -> Unit = { _, _ -> },
        direction: LayoutDirection = LayoutDirection.Ltr,
    ) {
        rule.setContent {
            var search by remember { mutableStateOf(initial) }
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                ApmTheme {
                    GalleryScreen(state, search, { search = search.copy(open = it) }, { search = search.copy(agentEnabled = it) },
                        { search = search.copy(query = it) }, onTag, {}, null, {}, onPhoto)
                }
            }
        }
        rule.onNodeWithTag("open_album_search").performClick()
    }

    private fun photo(index: Int, tags: List<String>): PhotoCard {
        val annotation = PhotoAnnotation("完整描述$index", tags, "识别文字$index", facets,
            recognizedSubjects = listOf(RecognizedSubject("历史身份", "人物")))
        return PhotoCard("p$index", "content://apm.test/$index", "照片$index.jpg", annotation.caption,
            annotation, "测试模型", "测试版本", "2026-11-21", null)
    }

    private fun galleryPhoto(photo: PhotoCard) = GalleryPhotoCard(photo.photoId, photo.uri, photo.displayName,
        photo.dateTakenMillis, photo.annotation, photo.modelName, photo.promptVersion, photo.annotatedAt)
}
