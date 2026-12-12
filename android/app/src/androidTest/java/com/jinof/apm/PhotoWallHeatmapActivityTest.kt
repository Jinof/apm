package com.jinof.apm

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.YearMonth
import java.time.DayOfWeek
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class PhotoWallHeatmapActivityTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withAlbum(block: (ActivityScenario<MainActivity>) -> Unit) {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            try {
                waitForDisplayedTag("dock_page_swipe_album")
                block(scenario)
            } finally {
                composeRule.mainClock.autoAdvance = true
            }
        }
    }

    @Test
    fun dockTapAnimatesPagerInPlaceWithoutMovingDockOrOpeningActivity() = withAlbum {
        composeRule.onRoot().saveRoadmapScreenshot("startup-home.png")
        val pagerBounds = boundsOf("dock_horizontal_pager")
        val dockBefore = boundsOf("bottom_dock")

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("dock_heatmap").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(160)

        val albumDuring = boundsOf("dock_page_swipe_album")
        val heatmapDuring = boundsOf("dock_page_swipe_heatmap")
        val dockDuring = boundsOf("bottom_dock")
        assertTrue(
            "album should remain partially visible during the transition: $albumDuring",
            albumDuring.right > pagerBounds.left,
        )
        assertTrue(
            "album should be clipped while moving left: $albumDuring",
            albumDuring.width > 0f && albumDuring.width < pagerBounds.width,
        )
        assertTrue(
            "heatmap should enter the viewport during the transition: $heatmapDuring",
            heatmapDuring.left < pagerBounds.right,
        )
        assertTrue(
            "heatmap should be clipped while entering: $heatmapDuring",
            heatmapDuring.width > 0f && heatmapDuring.width < pagerBounds.width,
        )
        assertEquals(dockBefore.top, dockDuring.top, 1f)
        assertEquals(dockBefore.bottom, dockDuring.bottom, 1f)
        assertOnlyMainActivityResumed()

        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.mainClock.autoAdvance = true
        waitForSettledPage("dock_page_swipe_heatmap")
        composeRule.onNodeWithTag("dock_heatmap").assertIsSelected()
        assertOnlyMainActivityResumed()
    }

    @Test
    fun latestDockTapInterruptsInFlightAnimationWithoutQueuingStaleTarget() = withAlbum {
        waitForSettledPage("dock_page_swipe_album")
        val dockBefore = boundsOf("bottom_dock")

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("dock_agent").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(80)
        composeRule.onNodeWithTag("dock_heatmap").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(650)
        composeRule.waitForIdle()

        assertTrue(
            "latest Dock target should settle without waiting for Agent animation",
            isSettledPage("dock_page_swipe_heatmap"),
        )
        composeRule.onNodeWithTag("dock_heatmap").assertIsSelected()
        val dockAfter = boundsOf("bottom_dock")
        assertEquals(dockBefore.top, dockAfter.top, 1f)
        assertEquals(dockBefore.bottom, dockAfter.bottom, 1f)
        assertOnlyMainActivityResumed()
    }

    @Test
    fun pageSurfaceSwipeMovesSelectedDockAcrossTopLevelDestinations() = withAlbum {
        composeRule.onNodeWithTag("dock_album").assertIsSelected()

        composeRule.onNodeWithTag("dock_page_swipe_album").performTouchInput { swipeLeft() }
        waitForSettledPage("dock_page_swipe_heatmap")
        composeRule.onNodeWithTag("dock_heatmap").assertIsSelected()
        composeRule.onNodeWithTag("heatmap_back").assertDoesNotExist()
        assertOnlyMainActivityResumed()

        composeRule.onNodeWithTag("dock_page_swipe_heatmap").performTouchInput { swipeLeft() }
        waitForSettledPage("dock_page_swipe_agent")
        composeRule.onNodeWithTag("dock_agent").assertIsSelected()
        composeRule.onNodeWithTag("agent_back").assertDoesNotExist()
        assertOnlyMainActivityResumed()

        composeRule.onNodeWithTag("dock_page_swipe_agent").performTouchInput { swipeLeft() }
        waitForSettledPage("dock_page_swipe_agent")
        composeRule.onNodeWithTag("dock_settings").assertDoesNotExist()
        val title = boundsOf("agent_title")
        val settings = boundsOf("agent_settings")
        assertTrue(settings.left > title.right && settings.center.y in title.top..title.bottom)
        assertTrue(settings.center.x > boundsOf("dock_page_swipe_agent").width * 0.80f)
        composeRule.onRoot().saveRoadmapScreenshot("agent-settings-entry.png")
        composeRule.onNodeWithTag("agent_settings").assertTextContains("设置").performClick()
        waitForDisplayedTag("add_api_profile")
        composeRule.onNodeWithTag("dock_agent").assertIsSelected()
        assertOnlyMainActivityResumed()
        composeRule.onRoot().saveRoadmapScreenshot("agent-settings-list.png")
        composeRule.onNodeWithTag("settings_back_to_agent").performClick()
        waitForDisplayedTag("agent_title")

        composeRule.onNodeWithTag("dock_page_swipe_agent").performTouchInput { swipeRight() }
        waitForSettledPage("dock_page_swipe_heatmap")
        composeRule.onNodeWithTag("dock_heatmap").assertIsSelected()

        composeRule.onNodeWithTag("dock_page_swipe_heatmap").performTouchInput { swipeRight() }
        waitForSettledPage("dock_page_swipe_album")
        composeRule.onNodeWithTag("dock_album").assertIsSelected()
        assertOnlyMainActivityResumed()
    }

    @Test
    fun settingsDraftSurvivesAnimatedPagerRoundTrip() = withAlbum { scenario ->
        openPage("agent")
        composeRule.onNodeWithTag("agent_settings").performClick()
        composeRule.onNodeWithTag("edit_profile_default").performClick()
        composeRule.onNodeWithTag("model_input").performScrollTo().performTextReplacement("pager-draft-model")

        composeRule.onNodeWithTag("dock_page_swipe_agent").performTouchInput { swipeRight() }
        waitForSettledPage("dock_page_swipe_heatmap")
        composeRule.onNodeWithTag("dock_page_swipe_heatmap").performTouchInput { swipeLeft() }
        waitForSettledPage("dock_page_swipe_agent")
        composeRule.onNodeWithTag("model_input").assertTextContains("pager-draft-model")
        composeRule.onNodeWithTag("dock_agent").assertIsSelected()
        assertOnlyMainActivityResumed()

        // The retained editor cannot intercept Back from the heatmap.
        openPage("heatmap")
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForSettledPage("dock_page_swipe_album")
        composeRule.onNodeWithTag("discard_profile_changes").assertDoesNotExist()
        openPage("agent")
        composeRule.onNodeWithTag("model_input").assertTextContains("pager-draft-model")
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.onNodeWithTag("discard_profile_changes").performClick()
        composeRule.onNodeWithTag("add_api_profile").assertIsDisplayed()
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForDisplayedTag("agent_title")
        composeRule.onNodeWithTag("dock_agent").assertIsSelected()
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForSettledPage("dock_page_swipe_album")
    }

    @Test
    fun legacySettingsDestinationOpensInsideAgent() {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra("apm_dock_destination", "SETTINGS")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            waitForDisplayedTag("add_api_profile")
            composeRule.onNodeWithTag("dock_agent").assertIsSelected()
            composeRule.onNodeWithTag("dock_settings").assertDoesNotExist()
            scenario.recreate()
            waitForDisplayedTag("settings_back_to_agent")
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitForDisplayedTag("agent_title")
            assertOnlyMainActivityResumed()
            scenario.onActivity { it.startActivity(Intent(it, SettingsActivity::class.java)) }
            waitForDisplayedTag("settings_back_to_agent")
            composeRule.onNodeWithTag("dock_agent").assertIsSelected()
            assertOnlyMainActivityResumed()
        }
    }

    @Test
    fun showsSevenColumnAnnualHeatmapsWithExactSelection() {
        assumeTrue(
            "This test creates temporary emulator images only when explicitly requested.",
            InstrumentationRegistry.getArguments().getString(ARGUMENT) == "true",
        )
        val today = LocalDate.now()
        val first = today.minusYears(1).plusDays(1)
        val gridStart = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val month = YearMonth.from(today).minusMonths(2)
        val week = month.atDay(7).with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        val busiest = week.plusDays(2)
        val selectedDate = week.plusDays(3)
        val dayLabel = selectedDate.format(heatmapDayFormat)
        val weekLabel = "${week.format(heatmapDayFormat)}–${week.plusDays(6).dayOfMonth}日"
        val monthLabel = "${month.year}年${month.monthValue}月"
        val slot = ChronoUnit.DAYS.between(gridStart, selectedDate).toInt()
        PhotoWallFixtures(context).use { fixtures ->
            val photos = listOf(0L, 0L, 0L, 0L, 1L, 1L, 2L).mapIndexed { index, offset ->
                val date = busiest.plusDays(offset).atTime(9 + index, 0).atZone(ZoneId.systemDefault())
                fixtures.png(Color.rgb(40 + index * 20, 90 + index * 10, 150 - index * 8), date.toInstant().toEpochMilli())
            }
            ApmDatabase(context).use { database ->
                database.upsertAccessiblePhotos(photos)
                val annotation = PhotoAnnotation("已保存的测试标注", listOf("色块"), "",
                    PhotoFacets("不确定"))
                database.insertAnnotation(photos.last().photoId, annotation, "fixture-model", "fixture-prompt")
            }
            withAlbum { scenario ->
                composeRule.onNodeWithTag("startup_story_dialog").assertDoesNotExist()
                composeRule.onNodeWithTag("photo_wall_heatmap").assertDoesNotExist()
                composeRule.onNodeWithTag("select_annotation_photos").assertDoesNotExist()
                composeRule.onNodeWithTag("search_input").assertDoesNotExist()
                composeRule.onNodeWithTag("album_capture_span").assertIsDisplayed()
                composeRule.onNode(hasTestTag("photo_annotation_dot") and
                    hasAnyAncestor(hasTestTag("photo_wall_thumbnail_${photos.last().photoId}")), useUnmergedTree = true).assertIsDisplayed()
                composeRule.onRoot().saveRoadmapScreenshot("album-overview.png")
                val tiles = photos.sortedByDescending { it.dateTakenMillis }.map {
                    boundsOf("photo_wall_thumbnail_${it.photoId}")
                }
                assertTrue(tiles.take(5).all { abs(it.top - tiles.first().top) < 1f })
                assertTrue(tiles.take(5).zipWithNext().all { (a, b) -> b.left >= a.right })
                assertTrue(tiles[5].top >= tiles[0].bottom && abs(tiles[5].left - tiles[0].left) < 1f)
                val wall = boundsOf("photo_wall_gesture_surface")
                val search = boundsOf("open_album_search")
                assertEquals(wall.center.y, search.center.y, 1f)
                assertTrue(search.right > wall.right - search.width / 2)
                composeRule.onNodeWithTag("open_album_search").performClick()
                composeRule.onNodeWithTag("search_input").assertIsDisplayed()
                composeRule.onNodeWithTag("close_album_search").performClick()
                openPage("agent")
                composeRule.onNodeWithTag("agent_title").assertTextEquals("Agent")
                assertVerticallyOrdered("select_annotation_photos", "annotate_selected")
                assertVerticallyOrdered("annotate_selected", "annotate_all")
                composeRule.onRoot().saveRoadmapScreenshot("agent-annotation-actions.png")
                openPage("album")
                composeRule.onNodeWithTag("bottom_dock").assertExists()
                composeRule.onNodeWithTag("bottom_dock")
                    .assertContentDescriptionEquals("固定底部 Dock：相册、热力图、Agent，左右滑动切换页面")
                composeRule.onNodeWithTag("dock_album")
                    .assertContentDescriptionEquals("相册首页")
                composeRule.onNodeWithTag("dock_heatmap").assertExists()
                composeRule.onNodeWithTag("dock_agent").assertExists()
                listOf("dock_settings", "dock_identity", "check_similar", "open_identity", "open_agent",
                    "open_settings", "open_heatmap_page").forEach { composeRule.onNodeWithTag(it).assertDoesNotExist() }
                assertDockOrder("dock_album", "dock_heatmap", "dock_agent")
                composeRule.onNodeWithTag("photo_wall_gesture_surface")
                    .assertContentDescriptionEquals("照片墙，从左边缘向右滑动打开年度照片热力图")
                    .performTouchInput {
                        swipeRight(startX = 2f, endX = 90f)
                    }
                waitForSettledPage("dock_page_swipe_heatmap")
                composeRule.onNodeWithTag("heatmap_back").assertDoesNotExist()
                scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
                waitForSettledPage("dock_page_swipe_album")
                composeRule.onNodeWithTag("dock_page_swipe_album").performTouchInput { swipeLeft() }
                waitForSettledPage("dock_page_swipe_heatmap")
                scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
                waitForSettledPage("dock_page_swipe_album")
                composeRule.onNodeWithTag("dock_page_swipe_album").performTouchInput { swipeRight() }
                composeRule.onNodeWithTag("bottom_dock").assertExists()
                openPage("heatmap")
                composeRule.onNodeWithTag("heatmap_time_controls").assertExists()
                composeRule.onNodeWithTag("heatmap_side_controls").assertDoesNotExist()
                assertNoVisiblePageScrollInsidePager()
                assertHeatmapFillsContent()
                assertInHeatmapViewport("heatmap_time_controls")
                assertInHeatmapViewport("heatmap_previous_year")
                assertInHeatmapViewport("heatmap_granularity_month")
                composeRule.onNodeWithTag("photo_wall_controls").assertIsNotDisplayed()
                composeRule.onNodeWithTag("photo_wall_thumbnail_${photos.first().photoId}").assertIsNotDisplayed()

                (0..PhotoWallOrganizer.MAX_HEAT_LEVEL).forEach { level ->
                    composeRule.onNodeWithTag("heatmap_guide_level_$level").assertExists()
                }
                InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
                composeRule.onNodeWithTag("heatmap_next_year").assertIsNotEnabled()
                composeRule.onNodeWithTag("heatmap_previous_year").performClick()
                composeRule.onNodeWithTag("heatmap_year_label").assertTextEquals("1年前")
                assertMatrix(today.minusYears(2).plusDays(1)..today.minusYears(1), PhotoHeatmapGranularity.DAY)
                composeRule.onNodeWithTag("heatmap_next_year").performClick()
                composeRule.onNodeWithTag("heatmap_year_label").assertTextEquals("最近一年")
                val daySlots = assertMatrix(first..today, PhotoHeatmapGranularity.DAY)
                // The full suite can leave other dated fixtures in this same year. Derive the
                // expected levels independently from the accessible photo wall, not the heatmap.
                val captureDates = ApmDatabase(context).use { db ->
                    db.galleryPhotos().mapNotNull { photo ->
                        photo.dateTakenMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }
                    }.filter { it in first..today }
                }
                val byDay = captureDates.groupingBy { it }.eachCount()
                val byWeek = captureDates.groupingBy { it.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)) }.eachCount()
                val byMonth = captureDates.groupingBy { YearMonth.from(it) }.eachCount()
                val daySummary = "$dayLabel · ${byDay.getValue(selectedDate)} 张照片"
                val weekSummary = "$weekLabel · ${byWeek.getValue(week)} 张照片"
                val monthSummary = "$monthLabel · ${byMonth.getValue(month)} 张照片"
                val lastSlot = ChronoUnit.DAYS.between(gridStart, today).toInt()
                val lastDescription = composeRule.onNodeWithTag("heatmap_cell_$lastSlot").fetchSemanticsNode()
                    .config[SemanticsProperties.ContentDescription].single()
                assertTrue(lastDescription.startsWith(today.format(heatmapDayFormat)) && lastDescription.endsWith("，今天"))
                val emptyFooter = boundsOf("heatmap_selection_footer")
                val dayGrid = boundsOf("heatmap_matrix")
                val guide = boundsOf("heatmap_guide")
                val dayCell = boundsOf("heatmap_cell_$slot")
                assertEquals(boundsOf("photo_heatmap_content").bottom, emptyFooter.bottom, 1f)
                assertTrue(emptyFooter.top >= dayGrid.bottom && emptyFooter.bottom <= boundsOf("bottom_dock").top)
                composeRule.onNodeWithTag("view_selected_photos").assertDoesNotExist()
                captureScreenshot("heatmap-rolling-idle.png")
                composeRule.onNodeWithTag("heatmap_cell_${slot - 1}")
                    .assertContentDescriptionEquals(expectedCell(busiest.format(heatmapDayFormat), busiest, byDay))
                selectMatrixCell(slot, expectedCell(dayLabel, selectedDate, byDay), touch = true)
                composeRule.onNodeWithTag("view_selected_photos").assertTextEquals("查看照片")
                assertTrue(emptyFooter.contains(boundsOf("view_selected_photos").center))
                assertEquals(emptyFooter, boundsOf("heatmap_selection_footer"))
                assertEquals(dayGrid, boundsOf("heatmap_matrix"))
                assertEquals(dayCell, boundsOf("heatmap_cell_$slot"))
                captureScreenshot("heatmap-rolling-selected.png")
                composeRule.onNodeWithTag("clear_photo_range").performClick()
                composeRule.onNodeWithTag("view_selected_photos").assertDoesNotExist()
                assertEquals(emptyFooter, boundsOf("heatmap_selection_footer"))
                assertEquals(dayGrid, boundsOf("heatmap_matrix"))
                selectMatrixCell(slot, expectedCell(dayLabel, selectedDate, byDay), touch = true)
                composeRule.onNodeWithTag("heatmap_matrix").performTouchInput { swipeLeft() }
                waitForSettledPage("dock_page_swipe_agent")
                openPage("heatmap")
                scrollUntilVisible("selected_photo_range_summary")
                displayedNodeWithTag("selected_photo_range_summary")
                    .assertTextEquals("已选 $daySummary")
                composeRule.onNodeWithTag("view_selected_photos").performClick()
                waitForSettledPage("dock_page_swipe_album")
                composeRule.onNodeWithTag("photo_wall_heatmap").assertIsNotDisplayed()
                composeRule.onNodeWithTag("bottom_dock").assertExists()
                displayedNodeWithTag("selected_photo_range_summary")
                    .assertTextEquals("只看 $daySummary")

                fun checkPeriod(
                    mode: PhotoHeatmapGranularity,
                    target: LocalDate,
                    range: ClosedRange<LocalDate>,
                    expected: String,
                    summary: String,
                    touch: Boolean,
                ) {
                    val unit = mode.name.lowercase()
                    openPage("heatmap")
                    composeRule.onNodeWithTag("heatmap_granularity_$unit").assertExists()
                        .performSemanticsAction(SemanticsActions.OnClick) { it() }
                    assertEquals("$mode should use the same canvas as day mode", dayGrid, boundsOf("heatmap_matrix"))
                    assertEquals(guide, boundsOf("heatmap_guide"))
                    assertEquals(emptyFooter, boundsOf("heatmap_selection_footer"))
                    assertMatrix(first..today, mode, daySlots, byDay)
                    val targetSlot = ChronoUnit.DAYS.between(gridStart, target).toInt()
                    val name = if (mode == PhotoHeatmapGranularity.WEEK) "周" else "月"
                    selectMatrixCell(targetSlot, "${target.format(heatmapDayFormat)}，所在$name $expected", touch)
                    assertSelectedDates(gridStart, range)
                    captureScreenshot("photo-wall-seven-column-$unit.png")
                    displayedNodeWithTag("selected_photo_range_summary").assertTextEquals("已选 $summary")
                    composeRule.onNodeWithTag("view_selected_photos").performClick()
                    waitForSettledPage("dock_page_swipe_album")
                    if (mode == PhotoHeatmapGranularity.MONTH) scrollUntilVisible("selected_photo_range_summary", back = true)
                    displayedNodeWithTag("selected_photo_range_summary").assertTextEquals("只看 $summary")
                }
                checkPeriod(PhotoHeatmapGranularity.WEEK, week.plusDays(1), week..week.plusDays(6),
                    expectedCell(weekLabel, week, byWeek), weekSummary, touch = false)
                checkPeriod(PhotoHeatmapGranularity.MONTH, month.atDay(2), month.atDay(1)..month.atEndOfMonth(),
                    expectedCell(monthLabel, month, byMonth), monthSummary, touch = true)
            }
        }
    }

    private fun openPage(page: String) {
        composeRule.onNodeWithTag("dock_$page").performClick()
        waitForSettledPage("dock_page_swipe_$page")
    }

    private fun scrollUntilVisible(tag: String, back: Boolean = false) {
        repeat(20) {
            composeRule.waitForIdle()
            if (isLaidOut(tag)) {
                return
            }
            val scrollNodes = composeRule.onAllNodes(hasScrollAction()).fetchSemanticsNodes()
            if (scrollNodes.isNotEmpty()) {
                composeRule.onAllNodes(hasScrollAction())[0].performTouchInput { if (back) swipeDown() else swipeUp() }
            }
            Thread.sleep(250)
        }
        displayedNodeWithTag(tag).assertExists()
    }

    private fun waitForDisplayedTag(tag: String) {
        composeRule.waitUntil(8_000) { isLaidOut(tag) }
    }

    private fun waitForSettledPage(tag: String) {
        composeRule.waitUntil(8_000) {
            isSettledPage(tag)
        }
    }

    private fun isSettledPage(tag: String): Boolean = runCatching {
        val pager = boundsOf("dock_horizontal_pager")
        composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().any { node ->
            val bounds = node.boundsInRoot
            abs(bounds.left - pager.left) <= 1f &&
                abs(bounds.right - pager.right) <= 1f &&
                bounds.height > 0f
        }
    }.getOrDefault(false)

    private fun assertOnlyMainActivityResumed() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val resumed = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .map { it::class.java }
            assertEquals(listOf(MainActivity::class.java), resumed)
        }
    }

    private fun isLaidOut(tag: String): Boolean = runCatching {
        displayedNodeWithTag(tag).assertIsDisplayed()
        true
    }.getOrDefault(false)

    private fun displayedNodeWithTag(tag: String): SemanticsNodeInteraction {
        val nodes = composeRule.onAllNodesWithTag(tag)
        val count = nodes.fetchSemanticsNodes().size
        val index = (0 until count).firstOrNull { candidate ->
            runCatching {
                nodes[candidate].assertIsDisplayed()
                true
            }.getOrDefault(false)
        } ?: error("No displayed node found for tag $tag")
        return nodes[index]
    }

    private fun assertVerticallyOrdered(earlierTag: String, laterTag: String) {
        val earlierTop = boundsOf(earlierTag).top
        val laterTop = boundsOf(laterTag).top
        assertTrue("Expected $laterTag below $earlierTag, but $laterTop <= $earlierTop", laterTop > earlierTop)
    }

    private fun <K> expectedCell(label: String, key: K, counts: Map<K, Int>): String {
        val count = counts.getValue(key)
        val max = counts.values.max()
        val level = (count * 4 + max - 1) / max
        return "$label，${count}张照片，热度${level}级"
    }

    private fun boundsOf(tag: String): Rect = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun assertMatrix(
        window: ClosedRange<LocalDate>,
        mode: PhotoHeatmapGranularity,
        daySlots: Map<Int, Rect>? = null,
        dailyCounts: Map<LocalDate, Int> = emptyMap(),
    ): Map<Int, Rect> {
        val first = window.start
        val last = window.endInclusive
        val days = ChronoUnit.DAYS.between(first, last).toInt() + 1
        val leading = first.dayOfWeek.value % 7
        val weeks = (leading + days + 6) / 7
        val dates = (0 until days).associate { leading + it to first.plusDays(it.toLong()) }
        fun periodStart(date: LocalDate) = when (mode) {
            PhotoHeatmapGranularity.DAY -> date
            PhotoHeatmapGranularity.WEEK -> maxOf(first, date.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)))
            PhotoHeatmapGranularity.MONTH -> maxOf(first, date.withDayOfMonth(1))
        }
        val totals = dailyCounts.entries.groupBy { periodStart(it.key) }.mapValues { (_, entries) -> entries.sumOf { it.value } }
        val maximum = totals.values.maxOrNull() ?: 0
        val matcher = SemanticsMatcher("date cells") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("heatmap_cell_") == true }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(matcher).fetchSemanticsNodes().size == dates.size
        }
        val nodes = composeRule.onAllNodes(matcher).fetchSemanticsNodes().associateBy {
            it.config[SemanticsProperties.TestTag].substringAfterLast('_').toInt()
        }
        assertEquals(dates.keys, nodes.keys)
        val matrix = composeRule.onNodeWithTag("heatmap_matrix").fetchSemanticsNode()
        val collection = matrix.config[SemanticsProperties.CollectionInfo]
        assertEquals(7, collection.columnCount)
        assertEquals(weeks, collection.rowCount)
        val lastSlot = dates.keys.max()
        val currentWindow = last == LocalDate.now()
        val bounds = mutableMapOf<Int, Rect>()
        val levels = IntArray(collection.rowCount * 7)
        for ((slot, date) in dates) {
            val node = nodes.getValue(slot)
            val description = node.config[SemanticsProperties.ContentDescription].single()
            assertTrue(description, description.startsWith(date.format(heatmapDayFormat) + "，"))
            levels[slot] = description.substringAfter("热度").substringBefore("级").toInt()
            if (mode != PhotoHeatmapGranularity.DAY) {
                val count = totals[periodStart(date)] ?: 0
                assertTrue(description, description.contains("，${count}张照片，"))
                assertEquals("Heat level on $date", if (count == 0) 0 else (count * 4 + maximum - 1) / maximum, levels[slot])
                assertEquals(count > 0, SemanticsActions.OnClick in node.config)
            }
            assertEquals(slot == lastSlot && currentWindow, description.contains("，今天"))
            val item = node.config[SemanticsProperties.CollectionItemInfo]
            assertEquals(slot / 7, item.rowIndex)
            assertEquals(slot % 7, item.columnIndex)
            if (description.contains("，0张照片")) assertTrue(SemanticsActions.OnClick !in node.config)
            val rect = node.boundsInRoot
            assertTrue(rect.width > 0 && rect.height > 0 && matrix.boundsInRoot.contains(rect.center))
            if (slot % 7 != 0) bounds[slot - 1]?.let {
                assertEquals(it.right, rect.left, 1f)
                assertEquals(it.top, rect.top, 1f)
            }
            bounds[slot - 7]?.let {
                assertEquals(it.left, rect.left, 1f)
                assertEquals(it.bottom, rect.top, 1f)
            }
            bounds[slot] = rect
        }
        assertPaintedRows(bounds, levels, daySlots ?: bounds)
        return bounds
    }

    private fun assertPaintedRows(dated: Map<Int, Rect>, levels: IntArray, daySlots: Map<Int, Rect>) {
        val root = composeRule.onRoot()
        val origin = root.fetchSemanticsNode().boundsInRoot.topLeft
        val image = root.captureToImage().toPixelMap()
        fun pixel(point: Offset) = image[(point.x - origin.x).toInt(), (point.y - origin.y).toInt()]
        val palette = (0..4).map { pixel(boundsOf("heatmap_guide_level_$it").center) }
        assertEquals("White chart background", Color.WHITE, pixel(boundsOf("heatmap_selection_footer").center).toArgb())
        val empty = palette.first()
        assertTrue("Empty tiles must be light gray", empty.red == empty.green && empty.green == empty.blue && empty.red > 0.85f)
        assertTrue("Non-empty periods must be green", palette.drop(1).all {
            it.green > it.red + 0.1f && it.green > it.blue + 0.1f
        })
        assertTrue("Each higher heat level is visibly darker", palette.zipWithNext().all { (low, high) ->
            low.luminance() - high.luminance() > 0.08f
        })
        val matrix = composeRule.onNodeWithTag("heatmap_matrix")
        val matrixOrigin = matrix.fetchSemanticsNode().boundsInRoot.topLeft
        val columns = List(7) { col -> daySlots.entries.first { it.key % 7 == col }.value }
        val rows = List(levels.size / 7) { row -> daySlots.entries.first { it.key / 7 == row }.value }
        val sampleColumns = listOf(0.2f, 0.5f, 0.8f)
        val padding = mutableListOf<Offset>()
        for (slot in levels.indices) {
            val row = rows[slot / 7]
            val col = columns[slot % 7]
            val rect = Rect(col.left, row.top, col.right, row.bottom)
            val actual = dated[slot]
            if (actual != null) assertEquals("Date slot $slot moved on switching granularity", rect, actual)
            val expected = palette[levels[slot]]
            val isPadding = actual == null
            val top = (rect.top + rect.height * 0.25f - origin.y).toInt()
            val bottom = (rect.top + rect.height * 0.75f - origin.y).toInt()
            for (fraction in sampleColumns) {
                val x = (rect.left + fraction * rect.width - origin.x).toInt()
                // The today outline may cover part of a real cell. Padding is solid.
                val painted = if (isPadding) (top..bottom).all { image[x, it] == expected }
                    else (top..bottom).any { image[x, it] == expected }
                assertTrue("Incomplete painted tile at row ${slot / 7}, column ${slot % 7}", painted)
            }
            assertTrue("Missing column gutter at slot $slot", pixel(Offset(rect.left, rect.center.y)) !in palette)
            assertTrue("Missing row gutter at slot $slot", pixel(Offset(rect.center.x, rect.top)) !in palette)
            if (isPadding) padding += rect.center - matrixOrigin
        }
        matrix.performTouchInput { padding.forEach { click(it) } }
        composeRule.onNodeWithTag("view_selected_photos").assertDoesNotExist()
    }

    private fun assertSelectedDates(gridStart: LocalDate, expected: ClosedRange<LocalDate>) {
        val matcher = SemanticsMatcher("selected calendar dates") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("heatmap_cell_") == true &&
                it.config.getOrNull(SemanticsProperties.Selected) == true
        }
        val selected = composeRule.onAllNodes(matcher).fetchSemanticsNodes().map {
            gridStart.plusDays(it.config[SemanticsProperties.TestTag].substringAfterLast('_').toLong())
        }.toSet()
        val expectedDates = generateSequence(expected.start) { it.plusDays(1) }.takeWhile { it <= expected.endInclusive }
        assertEquals(expectedDates.toSet(), selected)
    }

    private fun selectMatrixCell(slot: Int, description: String, touch: Boolean) {
        val gridBefore = boundsOf("heatmap_matrix")
        val footerBefore = boundsOf("heatmap_selection_footer")
        val cell = composeRule.onNodeWithTag("heatmap_cell_$slot").assertContentDescriptionEquals(description)
        if (touch) {
            val matrix = composeRule.onNodeWithTag("heatmap_matrix")
            val point = cell.fetchSemanticsNode().boundsInRoot.center - matrix.fetchSemanticsNode().boundsInRoot.topLeft
            matrix.performTouchInput { click(point) }
        } else {
            cell.performSemanticsAction(SemanticsActions.OnClick) { it() }
        }
        cell.assertContentDescriptionEquals("$description，已选择").assertIsSelected()
        assertEquals(gridBefore, boundsOf("heatmap_matrix"))
        assertEquals(footerBefore, boundsOf("heatmap_selection_footer"))
        assertTrue(footerBefore.contains(boundsOf("view_selected_photos").center))
    }

    private fun assertDockOrder(vararg tags: String) {
        val leftEdges = tags.map { tag ->
            boundsOf(tag).left
        }
        assertTrue("Bottom Dock order changed: $leftEdges", leftEdges.zipWithNext().all { (left, right) -> left < right })
    }

    private fun assertInHeatmapViewport(tag: String) {
        val pageBounds = boundsOf("photo_heatmap_page")
        val nodeBounds = boundsOf(tag)
        assertTrue("$tag has no laid-out bounds", nodeBounds.width > 0f && nodeBounds.height > 0f)
        assertTrue("$tag is above the one-screen viewport", nodeBounds.top >= pageBounds.top)
        assertTrue("$tag is below the one-screen viewport", nodeBounds.bottom <= pageBounds.bottom)
    }

    private fun assertHeatmapFillsContent() {
        val contentBounds = boundsOf("photo_heatmap_content")
        val heatmapBounds = boundsOf("photo_wall_heatmap")
        val matrixBounds = boundsOf("heatmap_matrix")
        assertTrue("borderless heatmap should use the content width", heatmapBounds.width >= contentBounds.width * 0.98f)
        assertTrue("seven-column grid should use the full heatmap width", matrixBounds.width >= contentBounds.width * 0.98f)
        assertTrue(
            "seven-column grid should consume most available heatmap height",
            matrixBounds.height >= contentBounds.height * 0.80f,
        )
    }

    private fun assertNoVisiblePageScrollInsidePager() {
        val pagerNode = composeRule.onNodeWithTag("dock_horizontal_pager").fetchSemanticsNode()
        val pagerBounds = pagerNode.boundsInRoot
        val unexpected = composeRule.onAllNodes(hasScrollAction())
            .fetchSemanticsNodes()
            .filter { node ->
                val bounds = node.boundsInRoot
                bounds.left < pagerBounds.right &&
                    bounds.right > pagerBounds.left &&
                    bounds.top < pagerBounds.bottom &&
                    bounds.bottom > pagerBounds.top
            }
            .filter { node -> node.id != pagerNode.id }
        val details = unexpected.map { node ->
            "id=${node.id} bounds=${node.boundsInRoot} config=${node.config}"
        }
        assertTrue("heatmap page should not expose a visible page-local scroll container: $details", unexpected.isEmpty())
    }

    private fun captureScreenshot(fileName: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val outputDir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val outputFile = File(outputDir, fileName)
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { output ->
            val screenshot = instrumentation.uiAutomation.takeScreenshot()
            try {
                check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                screenshot.recycle()
            }
        }
    }

    private companion object {
        const val ARGUMENT = "verifyPhotoWallHeatmap"
    }
}
