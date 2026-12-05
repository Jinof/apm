package com.jinof.apm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class PhotoWallModelsTest {
    private val zoneId = ZoneId.of("Asia/Shanghai")

    @Test
    fun albumSpanCountsInclusiveLocalDatesAcrossDaylightSavingAndIgnoresUnknownDates() {
        val zone = ZoneId.of("America/Los_Angeles")
        val earliest = card("early", Instant.parse("2026-03-08T07:59:00Z").toEpochMilli())
        val latest = card("late", Instant.parse("2026-03-09T07:01:00Z").toEpochMilli())
        val unknown = card("unknown", null)
        val photos = listOf(latest, unknown, earliest)
        assertEquals("从 2026-03-07 - 2026-03-09 共 3 天", PhotoWallOrganizer.captureSpanLabel(photos, zone))
        assertEquals("从 2026-03-08 - 2026-03-09 共 2 天", PhotoWallOrganizer.captureSpanLabel(photos, ZoneId.of("UTC")))
        assertEquals("从 2026-03-09 - 2026-03-09 共 1 天", PhotoWallOrganizer.captureSpanLabel(listOf(unknown, latest), zone))
        assertEquals("拍摄时间未记录", PhotoWallOrganizer.captureSpanLabel(listOf(unknown), zone))
        assertEquals("暂无拍摄日期", PhotoWallOrganizer.captureSpanLabel(emptyList(), zone))
    }

    @Test
    fun scrubRangeIncludesHeaderOffsetsPartialLastRowsAndBothEnds() {
        // Five 20px tiles plus four 2px gaps. Thirteen photos occupy three rows.
        val range = PhotoWallScrollRange(13, headerHeight = 30, viewportWidth = 108, viewportHeight = 40, gap = 2)
        assertEquals(WallScrollTarget(0), range.target(-0.1f))
        assertEquals(WallScrollTarget(0, 28), range.target(0.5f))
        assertEquals(WallScrollTarget(1, 10), range.target(0.75f))
        assertEquals(WallScrollTarget(13), range.target(1f))
        assertEquals(0.75f, range.fraction(1, 10, true, true), 0.0001f)
        assertEquals(1f, range.fraction(6, 2, true, false), 0f)
        assertEquals(0f, range.fraction(0, 0, false, false), 0f)
        assertEquals(WallScrollTarget(0), PhotoWallScrollRange(0, 30, 108, 40, 2).target(1f))
        val large = PhotoWallScrollRange(10_003, 123, 1081, 2017, 5)
        for (percent in 1..99) {
            val fraction = percent / 100f
            val target = large.target(fraction)
            assertEquals(fraction, large.fraction(target.item, target.offset, true, true), 0.00001f)
        }
    }

    @Test
    fun groupsOnlyByRealLocalCaptureDayAndLeavesUnknownLast() {
        val beforeMidnight = card(
            "b",
            ZonedDateTime.of(2026, 8, 15, 23, 59, 0, 0, zoneId).toInstant().toEpochMilli(),
        )
        val afterMidnight = card(
            "a",
            ZonedDateTime.of(2026, 8, 16, 0, 1, 0, 0, zoneId).toInstant().toEpochMilli(),
        )
        val unknown = card("c", null).copy(annotatedAt = "2099-01-01T00:00:00Z")

        val groups = PhotoWallOrganizer.groupByDay(
            listOf(unknown, beforeMidnight, afterMidnight, afterMidnight.copy(uri = "duplicate")),
            zoneId,
        )

        assertEquals(
            listOf(LocalDate.of(2026, 8, 16), LocalDate.of(2026, 8, 15), null),
            groups.map(PhotoDayGroup::date),
        )
        assertEquals(listOf("a", "b", "c"), groups.flatMap { it.photos }.map { it.photoId })
        assertNull(groups.last().date)
        assertEquals(listOf("c"), groups.last().photos.map { it.photoId })
    }

    @Test
    fun ordersNewestPhotosThenStablePhotoIdWithinEachDay() {
        val date = LocalDate.of(2026, 8, 16)
        fun millis(hour: Int) = date.atTime(hour, 0).atZone(zoneId).toInstant().toEpochMilli()

        val groups = PhotoWallOrganizer.groupByDay(
            listOf(card("z", millis(9)), card("b", millis(10)), card("a", millis(10))),
            zoneId,
        )

        assertEquals(listOf("a", "b", "z"), groups.single().photos.map { it.photoId })
    }

    @Test
    fun buildsSundayFirstAnnualDayGridWithEveryDateAndGitHubLevels() {
        val photos = buildList {
            add(card("one", captured(2026, 1, 1, 9)))
            repeat(2) { add(card("two-$it", captured(2026, 8, 2, 9 + it))) }
            repeat(4) { add(card("four-$it", captured(2026, 12, 31, 9 + it))) }
            repeat(5) { add(card("before-$it", captured(2025, 12, 31, 9 + it))) }
            repeat(5) { add(card("after-$it", captured(2027, 1, 1, 9 + it))) }
            add(card("unknown", null))
        }

        val heatmap = PhotoWallOrganizer.heatmap(2026, photos, zoneId)

        assertEquals(371, heatmap.dayCells.size)
        assertEquals(365, heatmap.dayCells.count(PhotoHeatmapDayCell::inRange))
        assertEquals(LocalDate.of(2025, 12, 28), heatmap.dayCells.first().date)
        assertEquals(LocalDate.of(2027, 1, 2), heatmap.dayCells.last().date)
        assertEquals(53, heatmap.weekCount)
        assertEquals(12, heatmap.monthCells.size)
        assertEquals(12, heatmap.monthLabels.size)
        assertEquals(53, heatmap.monthLabels.sumOf(PhotoHeatmapMonthLabel::spanWeeks))
        assertEquals(7, heatmap.totalCount)
        assertEquals(4, heatmap.maxDayCount)
        val days = heatmap.dayCells.associateBy(PhotoHeatmapDayCell::date)
        assertEquals(1, days.getValue(LocalDate.of(2026, 1, 1)).count)
        assertEquals(2, days.getValue(LocalDate.of(2026, 8, 2)).count)
        assertEquals(4, days.getValue(LocalDate.of(2026, 12, 31)).count)
        assertEquals(1, days.getValue(LocalDate.of(2026, 1, 1)).level)
        assertEquals(2, days.getValue(LocalDate.of(2026, 8, 2)).level)
        assertEquals(4, days.getValue(LocalDate.of(2026, 12, 31)).level)
        assertEquals(0, heatmap.dayCells.first().count)
        assertEquals(0, heatmap.dayCells.first().level)
        assertEquals(1, heatmap.monthLabels.first().month.monthValue)
        assertEquals(0, heatmap.monthLabels.first().startWeekIndex)
        assertEquals(12, heatmap.monthLabels.last().month.monthValue)
    }

    @Test
    fun aggregatesSundayWeeksExactlyAndClipsBoundaryWeeksToTheYear() {
        val photos = buildList {
            repeat(2) { add(card("jan1-$it", captured(2026, 1, 1, 9 + it))) }
            add(card("jan3", captured(2026, 1, 3, 9)))
            add(card("jan4", captured(2026, 1, 4, 9)))
            repeat(4) { add(card("dec31-$it", captured(2026, 12, 31, 9 + it))) }
            repeat(5) { add(card("outside-before-$it", captured(2025, 12, 31, 9 + it))) }
            repeat(5) { add(card("outside-after-$it", captured(2027, 1, 1, 9 + it))) }
        }

        val heatmap = PhotoWallOrganizer.heatmap(2026, photos, zoneId)

        assertEquals(53, heatmap.weekCells.size)
        assertEquals(LocalDate.of(2026, 1, 1), heatmap.weekCells.first().startDate)
        assertEquals(LocalDate.of(2026, 1, 3), heatmap.weekCells.first().endDate)
        assertEquals(3, heatmap.weekCells.first().count)
        assertEquals(3, heatmap.weekCells.first().level)
        assertEquals(LocalDate.of(2026, 1, 4), heatmap.weekCells[1].startDate)
        assertEquals(1, heatmap.weekCells[1].count)
        assertEquals(LocalDate.of(2026, 12, 27), heatmap.weekCells.last().startDate)
        assertEquals(LocalDate.of(2026, 12, 31), heatmap.weekCells.last().endDate)
        assertEquals(4, heatmap.weekCells.last().count)
        assertEquals(4, heatmap.weekCells.last().level)
        assertEquals(8, heatmap.totalCount)
        val leapYear = PhotoWallOrganizer.heatmap(2028, emptyList(), zoneId)
        assertEquals(54, leapYear.weekCount)
        assertEquals(366, leapYear.dayCells.count(PhotoHeatmapDayCell::inRange))
    }

    @Test
    fun aggregatesAllTwelveMonthsWithModeRelativeLevels() {
        val photos = buildList {
            add(card("jan", captured(2026, 1, 5, 9)))
            repeat(3) { add(card("aug-$it", captured(2026, 8, 15, 9 + it))) }
            repeat(4) { add(card("dec-$it", captured(2026, 12, 20, 9 + it))) }
            add(card("outside", captured(2025, 12, 31, 9)))
        }

        val heatmap = PhotoWallOrganizer.heatmap(2026, photos, zoneId)

        assertEquals(12, heatmap.monthCells.size)
        assertEquals(1, heatmap.monthCells[0].count)
        assertEquals(1, heatmap.monthCells[0].level)
        assertEquals(0, heatmap.monthCells[1].count)
        assertEquals(0, heatmap.monthCells[1].level)
        assertEquals(3, heatmap.monthCells[7].count)
        assertEquals(3, heatmap.monthCells[7].level)
        assertEquals(4, heatmap.monthCells[11].count)
        assertEquals(4, heatmap.monthCells[11].level)
        assertEquals(4, heatmap.maxMonthCount)
        assertEquals(8, heatmap.totalCount)
        assertEquals(4, PhotoWallOrganizer.MAX_HEAT_LEVEL)
    }

    @Test
    fun heatmapSelectionContainsOnlyItsInclusiveRange() {
        val selection = PhotoHeatmapSelection(
            granularity = PhotoHeatmapGranularity.WEEK,
            startDate = LocalDate.of(2026, 8, 9),
            endDate = LocalDate.of(2026, 8, 15),
            count = 3,
        )

        assertTrue(selection.contains(LocalDate.of(2026, 8, 9)))
        assertTrue(selection.contains(LocalDate.of(2026, 8, 15)))
        assertTrue(!selection.contains(LocalDate.of(2026, 8, 8)))
        assertTrue(!selection.contains(LocalDate.of(2026, 8, 16)))
        assertTrue(!selection.contains(null))
    }

    @Test
    fun rollingYearEndsOnTodayAndClipsCountsAtBothAnniversaries() {
        // A Wednesday leaves three painted padding slots after the final valid date.
        val today = LocalDate.of(2026, 12, 2)
        val first = LocalDate.of(2025, 12, 3)
        val window = heatmapWindow(today)
        assertEquals(first..today, window)
        val model = PhotoWallOrganizer.heatmap(window, mapOf(
            first.minusDays(1) to 100, first to 2, LocalDate.of(2026, 1, 1) to 1,
            today to 3, today.plusDays(1) to 200,
        ))
        assertEquals(365, model.dayCells.count { it.inRange })
        assertEquals(first, model.dayCells.first { it.inRange }.date)
        assertEquals(today, model.dayCells.last { it.inRange }.date)
        assertEquals(today, model.dayCells.takeLast(7)[3].date)
        assertTrue(model.dayCells.takeLast(3).all { !it.inRange && it.count == 0 })
        assertEquals(6, model.totalCount)
        assertEquals(3, model.maxDayCount)
        assertEquals(6, model.weekCells.sumOf { it.count })
        assertEquals(6, model.monthCells.sumOf { it.count })
        assertEquals(13, model.monthCells.size)
        assertEquals(first, model.weekCells.first().startDate)
        assertEquals(today, model.weekCells.last().endDate)
        assertEquals(first, model.monthCells.first().startDate)
        assertEquals(today, model.monthCells.last().endDate)
        assertEquals(2, model.monthCells.first().count)
        assertEquals(3, model.monthCells.last().count)
        assertNull(model.selection(PhotoHeatmapGranularity.DAY, today.plusDays(1)))
        assertEquals(model.weekCount, model.monthLabels.sumOf { it.spanWeeks })
    }

    @Test
    fun adjacentRollingWindowsMeetAcrossLeapDayAndTheNewYear() {
        for (today in listOf(LocalDate.of(2028, 2, 29), LocalDate.of(2029, 2, 28), LocalDate.of(2027, 1, 1))) {
            var nextStart = today.plusDays(1)
            for (yearsBack in 0..5) {
                val endYear = today.year - yearsBack
                val window = heatmapWindow(today, endYear)
                assertEquals(nextStart.minusDays(1), window.endInclusive)
                assertEquals(endYear, heatmapEndYear(today, window.start))
                assertEquals(endYear, heatmapEndYear(today, window.endInclusive))
                val empty = PhotoWallOrganizer.heatmap(window, emptyMap())
                assertEquals(window.endInclusive, empty.dayCells.takeLast(7).last { it.inRange }.date)
                assertEquals(0, empty.totalCount)
                nextStart = window.start
            }
        }
        assertEquals(LocalDate.of(2027, 3, 1), heatmapWindow(LocalDate.of(2028, 2, 29)).start)
        assertEquals(LocalDate.of(2028, 2, 29), heatmapWindow(LocalDate.of(2029, 2, 28)).start)
    }

    @Test
    fun dateSlotsShareTheirClippedWeekOrMonthIncludingDaysWithoutPhotos() {
        val last = LocalDate.of(2026, 12, 2)
        val first = LocalDate.of(2025, 12, 3)
        val counts = mapOf(first.minusDays(1) to 100, first to 2, LocalDate.of(2025, 12, 31) to 2,
            LocalDate.of(2026, 1, 1) to 3, last to 7, last.plusDays(1) to 200)
        val model = PhotoWallOrganizer.heatmap(heatmapWindow(last), counts)
        assertEquals("2025-12", model.monthLabels.first().label)
        assertEquals("2026-12", model.monthLabels.last().label)
        val week = PhotoHeatmapGranularity.WEEK
        val month = PhotoHeatmapGranularity.MONTH
        val sunday = LocalDate.of(2025, 12, 28)
        val weekRange = PhotoHeatmapSelection(week, sunday, sunday.plusDays(6), 5)
        for (offset in 0L..6L) {
            val date = sunday.plusDays(offset)
            val slot = (date.toEpochDay() - model.gridStart.toEpochDay()).toInt()
            assertEquals(3, model.periodAt(slot, week)?.level)
            assertEquals(weekRange, model.selection(week, date))
        }
        assertNull(model.selection(PhotoHeatmapGranularity.DAY, sunday))
        assertEquals(PhotoHeatmapSelection(month, first, LocalDate.of(2025, 12, 31), 4),
            model.selection(month, first.plusDays(1)))
        assertEquals(PhotoHeatmapSelection(month, last.minusDays(1), last, 7),
            model.selection(month, last.minusDays(1)))
        assertNull(model.selection(month, LocalDate.of(2026, 2, 1)))
        for (mode in PhotoHeatmapGranularity.entries) {
            assertNull(model.periodAt(0, mode))
            assertNull(model.periodAt(model.dayCells.lastIndex, mode))
        }
        assertEquals(14, model.totalCount)
    }

    private fun captured(year: Int, month: Int, day: Int, hour: Int): Long =
        ZonedDateTime.of(year, month, day, hour, 0, 0, 0, zoneId).toInstant().toEpochMilli()

    private fun card(id: String, dateTakenMillis: Long?) = GalleryPhotoCard(
        photoId = id,
        uri = "content://apm.test/$id",
        displayName = "$id.jpg",
        dateTakenMillis = dateTakenMillis,
        annotation = null,
        modelName = null,
        promptVersion = null,
        annotatedAt = null,
    )
}
