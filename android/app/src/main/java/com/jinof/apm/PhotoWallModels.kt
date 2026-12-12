package com.jinof.apm

import java.time.Instant
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToLong

internal const val ALBUM_COLUMNS = 5

internal data class WallScrollTarget(val item: Int, val offset: Int = 0)

/** The header occupies grid item zero. Each following row has up to five square photos. */
internal class PhotoWallScrollRange(
    private val photoCount: Int,
    private val headerHeight: Int,
    viewportWidth: Int,
    viewportHeight: Int,
    private val gap: Int,
) {
    private val rows = (photoCount.toLong() + ALBUM_COLUMNS - 1) / ALBUM_COLUMNS
    private val availableWidth = viewportWidth - gap * (ALBUM_COLUMNS - 1)
    private val tileHeight = ((availableWidth + ALBUM_COLUMNS - 1) / ALBUM_COLUMNS).coerceAtLeast(1)
    private val stride = tileHeight + gap
    private val maxOffset = (headerHeight + rows * stride - viewportHeight).coerceAtLeast(0L)

    fun fraction(item: Int, offset: Int, canScrollBack: Boolean, canScrollForward: Boolean): Float {
        if (!canScrollBack || photoCount == 0) return 0f
        if (!canScrollForward) return 1f
        if (maxOffset == 0L) return 0f
        val rowTop = if (item == 0) 0L else headerHeight + gap + (item - 1L) / ALBUM_COLUMNS * stride
        return ((rowTop + offset).toDouble() / maxOffset).coerceIn(0.0, 1.0).toFloat()
    }

    fun target(fraction: Float): WallScrollTarget {
        if (fraction <= 0f || photoCount == 0) return WallScrollTarget(0)
        if (fraction >= 1f) return WallScrollTarget(photoCount)
        val y = (maxOffset * fraction.toDouble()).roundToLong()
        val inPhotos = y - headerHeight - gap
        if (inPhotos < 0) return WallScrollTarget(0, y.toInt())
        return WallScrollTarget((1 + inPhotos / stride * ALBUM_COLUMNS).toInt(), (inPhotos % stride).toInt())
    }
}

enum class PhotoHeatmapGranularity(val label: String) {
    DAY("日"),
    WEEK("周"),
    MONTH("月"),
}

data class PhotoDayGroup(
    val date: LocalDate?,
    val photos: List<GalleryPhotoCard>,
)

internal const val HEATMAP_COLUMNS = 7

internal val heatmapDayFormat = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)

data class PhotoHeatmapCell(
    val startDate: LocalDate,
    val endDate: LocalDate,
    val count: Int,
    val level: Int,
    val inRange: Boolean = true,
) {
    fun asSelection(granularity: PhotoHeatmapGranularity) =
        PhotoHeatmapSelection(granularity, startDate, endDate, count)
}

private fun LocalDate.monthIndex(first: LocalDate) = (year - first.year) * 12 + monthValue - first.monthValue

data class PhotoHeatmapMonthLabel(
    val month: YearMonth,
    val label: String,
    val startWeekIndex: Int,
    val spanWeeks: Int,
)

/** Both endpoints come from the original anchor so adjacent windows also meet around leap days. */
internal fun heatmapWindow(today: LocalDate, endYear: Int = today.year): ClosedRange<LocalDate> =
    today.withYear(endYear - 1).plusDays(1)..today.withYear(endYear)

internal fun heatmapEndYear(today: LocalDate, date: LocalDate): Int =
    if (date <= today.withYear(date.year)) date.year else date.year + 1

data class PhotoHeatmapYear(
    val window: ClosedRange<LocalDate>,
    val gridStart: LocalDate,
    val dayCells: List<PhotoHeatmapCell>,
    val weekCells: List<PhotoHeatmapCell>,
    val monthCells: List<PhotoHeatmapCell>,
    val monthLabels: List<PhotoHeatmapMonthLabel>,
    val totalCount: Int,
    val maxDayCount: Int,
    val maxWeekCount: Int,
    val maxMonthCount: Int,
) {
    val weekCount: Int get() = weekCells.size

    fun cells(granularity: PhotoHeatmapGranularity): List<PhotoHeatmapCell> = when (granularity) {
        PhotoHeatmapGranularity.DAY -> dayCells
        PhotoHeatmapGranularity.WEEK -> weekCells
        PhotoHeatmapGranularity.MONTH -> monthCells
    }

    /** The slot always represents the same date; only its source of counts changes. */
    internal fun periodAt(slot: Int, granularity: PhotoHeatmapGranularity): PhotoHeatmapCell? {
        val day = dayCells.getOrNull(slot) ?: return null
        if (!day.inRange) return null
        return when (granularity) {
            PhotoHeatmapGranularity.DAY -> day
            PhotoHeatmapGranularity.WEEK -> weekCells[slot / HEATMAP_COLUMNS]
            PhotoHeatmapGranularity.MONTH -> monthCells[day.startDate.monthIndex(window.start)]
        }
    }

    fun selection(granularity: PhotoHeatmapGranularity, date: LocalDate): PhotoHeatmapSelection? {
        if (date !in window) return null
        val slot = (date.toEpochDay() - gridStart.toEpochDay()).toInt()
        return periodAt(slot, granularity)?.takeIf { it.count > 0 }?.asSelection(granularity)
    }

    fun maxCount(granularity: PhotoHeatmapGranularity): Int = when (granularity) {
        PhotoHeatmapGranularity.DAY -> maxDayCount
        PhotoHeatmapGranularity.WEEK -> maxWeekCount
        PhotoHeatmapGranularity.MONTH -> maxMonthCount
    }
}

data class PhotoHeatmapSelection(
    val granularity: PhotoHeatmapGranularity,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val count: Int,
) {
    fun contains(date: LocalDate?) = date != null && date >= startDate && date <= endDate
}

object PhotoWallOrganizer {
    internal val captureOrder = compareByDescending<GalleryPhotoCard> { it.dateTakenMillis != null }
        .thenByDescending { it.dateTakenMillis ?: Long.MIN_VALUE }
        .thenBy(GalleryPhotoCard::photoId)

    internal fun captureSpanLabel(photos: List<GalleryPhotoCard>, zone: ZoneId): String {
        if (photos.isEmpty()) return "暂无拍摄日期"
        var oldest = Long.MAX_VALUE
        var newest = Long.MIN_VALUE
        for (photo in photos) {
            val timestamp = photo.dateTakenMillis ?: continue
            oldest = minOf(oldest, timestamp)
            newest = maxOf(newest, timestamp)
        }
        if (oldest > newest) return "拍摄时间未记录"
        val first = Instant.ofEpochMilli(oldest).atZone(zone).toLocalDate()
        val last = Instant.ofEpochMilli(newest).atZone(zone).toLocalDate()
        return "从 $first - $last 共 ${ChronoUnit.DAYS.between(first, last) + 1} 天"
    }

    fun groupByDay(photos: List<GalleryPhotoCard>, zoneId: ZoneId): List<PhotoDayGroup> =
        photos.distinctBy(GalleryPhotoCard::photoId).sortedWith(captureOrder)
            .groupBy { photo -> photo.dateTakenMillis?.let { Instant.ofEpochMilli(it).atZone(zoneId).toLocalDate() } }
            .map { (date, group) -> PhotoDayGroup(date, group) }

    fun heatmap(year: Int, photos: List<GalleryPhotoCard>, zoneId: ZoneId): PhotoHeatmapYear {
        val counts = groupByDay(photos, zoneId).mapNotNull { group -> group.date?.let { it to group.photos.size } }
        return heatmap(heatmapWindow(LocalDate.of(year, 12, 31)), counts.toMap())
    }

    internal fun heatmap(window: ClosedRange<LocalDate>, counts: Map<LocalDate, Int>): PhotoHeatmapYear {
        val first = window.start
        val last = window.endInclusive
        val gridStart = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val base = gridStart.toEpochDay()
        fun slot(day: LocalDate) = (day.toEpochDay() - base).toInt()
        val weeks = IntArray(slot(last) / HEATMAP_COLUMNS + 1)
        val months = IntArray(last.monthIndex(first) + 1)
        val days = IntArray(weeks.size * HEATMAP_COLUMNS)
        for ((date, count) in counts) {
            if (date !in window) continue
            val index = slot(date)
            days[index] = count
            weeks[index / HEATMAP_COLUMNS] += count
            months[date.monthIndex(first)] += count
        }

        val maxDay = days.max()
        val maxWeek = weeks.max()
        val maxMonth = months.max()
        val dayCells = days.mapIndexed { index, count ->
            val date = gridStart.plusDays(index.toLong())
            PhotoHeatmapCell(date, date, count, level(count, maxDay), date in window)
        }
        val weekCells = weeks.mapIndexed { index, count ->
            val start = index * HEATMAP_COLUMNS
            val end = start + HEATMAP_COLUMNS - 1
            PhotoHeatmapCell(maxOf(dayCells[start].startDate, first), minOf(dayCells[end].endDate, last),
                count, level(count, maxWeek))
        }
        val firstMonth = YearMonth.from(first)
        val monthCells = months.mapIndexed { index, count ->
            val month = firstMonth.plusMonths(index.toLong())
            PhotoHeatmapCell(maxOf(month.atDay(1), first), minOf(month.atEndOfMonth(), last),
                count, level(count, maxMonth))
        }
        val labels = monthCells.mapIndexed { index, cell ->
            val month = YearMonth.from(cell.startDate)
            val label = if (months.size > 12 && month.month == first.month) month.toString() else "${month.monthValue}月"
            val start = slot(cell.startDate) / HEATMAP_COLUMNS
            val next = monthCells.getOrNull(index + 1)?.let { slot(it.startDate) / HEATMAP_COLUMNS } ?: weeks.size
            PhotoHeatmapMonthLabel(month, label, start, next - start)
        }
        return PhotoHeatmapYear(window, gridStart, dayCells, weekCells, monthCells, labels,
            months.sum(), maxDay, maxWeek, maxMonth)
    }

    private fun level(count: Int, maximum: Int) =
        if (count == 0) 0 else ((count.toLong() * MAX_HEAT_LEVEL + maximum - 1) / maximum).toInt()

    const val MAX_HEAT_LEVEL = 4
}
