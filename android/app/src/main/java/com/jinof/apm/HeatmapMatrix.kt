package com.jinof.apm

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlin.math.roundToInt

internal class HeatmapMatrixPalette(val levels: List<Int>, val label: Int, val today: Int, val selection: Int)

@Composable
internal fun HeatmapMatrix(
    modifier: Modifier,
    model: PhotoHeatmapYear,
    mode: PhotoHeatmapGranularity,
    selectedDate: LocalDate?,
    today: LocalDate,
    palette: HeatmapMatrixPalette,
    onSelect: (PhotoHeatmapSelection) -> Unit,
) {
    val density = LocalDensity.current
    val grid = remember(model.weekCount, density) {
        MatrixGrid(model.weekCount, density.density, with(density) { 12.sp.toPx() })
    }
    val select by rememberUpdatedState(onSelect)
    val hasCellNodes = needsCellNavigation()
    var focused by remember(model.window, mode) { mutableStateOf<LocalDate?>(null) }

    Layout(
        modifier = modifier
            .drawBehind { grid.draw(drawContext.canvas.nativeCanvas, model, mode, palette, selectedDate, today, focused) }
            .pointerInput(grid, model, mode) {
                detectTapGestures { position ->
                    val slot = grid.slotAt(position.x, position.y) ?: return@detectTapGestures
                    val period = model.periodAt(slot, mode) ?: return@detectTapGestures
                    if (period.count > 0) select(period.asSelection(mode))
                }
            }
            .semantics { collectionInfo = CollectionInfo(grid.rows, HEATMAP_COLUMNS) },
        content = {
            // Ordinary touch only needs the grid above. A screen reader or keyboard also needs
            // individually addressable dates. Group their lightweight nodes by calendar row.
            if (hasCellNodes) AccessibleMatrixRows(
                grid, model, mode, selectedDate, today, select,
                onFocus = { date, hasFocus ->
                    if (hasFocus) focused = date else if (focused == date) focused = null
                },
            )
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        grid.resize(width, height)
        val bands = measurables.mapIndexed { row, measurable ->
            measurable.measure(Constraints.fixed(width - grid.x[0], grid.y[row + 1] - grid.y[row]))
        }
        layout(width, height) {
            bands.forEachIndexed { row, band -> band.place(grid.x[0], grid.y[row]) }
        }
    }
}

@Composable
private fun AccessibleMatrixRows(
    grid: MatrixGrid,
    model: PhotoHeatmapYear,
    mode: PhotoHeatmapGranularity,
    selectedDate: LocalDate?,
    today: LocalDate,
    select: (PhotoHeatmapSelection) -> Unit,
    onFocus: (LocalDate, Boolean) -> Unit,
) {
    val platform = LocalViewConfiguration.current
    // This dense grid handles touches as one surface. Expanded accessibility bounds would
    // overlap neighboring rows and hide dates from touch exploration.
    val exactCells = remember(platform) {
        object : ViewConfiguration by platform { override val minimumTouchTargetSize = DpSize.Zero }
    }
    val periodLabels = remember(model, mode) {
        if (mode == PhotoHeatmapGranularity.DAY) emptyMap()
        else model.cells(mode).associate { it.startDate to heatmapSelectionLabel(it.asSelection(mode)) }
    }
    CompositionLocalProvider(LocalViewConfiguration provides exactCells) {
        for (row in 0 until grid.rows) {
            Layout(
                modifier = Modifier.semantics { isTraversalGroup = true },
                content = {
                    for (col in 0 until HEATMAP_COLUMNS) {
                        val slot = row * HEATMAP_COLUMNS + col
                        val period = model.periodAt(slot, mode)
                        if (period == null) Spacer(Modifier) else {
                            val day = model.dayCells[slot]
                            val isSelected = selectedDate == period.startDate
                            val description = remember(day, period, mode, isSelected, today) {
                                buildString {
                                    if (mode == PhotoHeatmapGranularity.DAY) append(day.description) else {
                                        append(day.dateLabel)
                                        append(if (mode == PhotoHeatmapGranularity.WEEK) "，所在周 " else "，所在月 ")
                                        append(periodLabels.getValue(period.startDate))
                                        append("，${period.count}张照片，热度${period.level}级")
                                    }
                                    if (day.date == today) append("，今天")
                                    if (isSelected) append("，已选择")
                                }
                            }
                            val action = if (period.count == 0) Modifier else Modifier
                                .onFocusChanged { onFocus(day.date, it.isFocused) }
                                .clickable { select(period.asSelection(mode)) }
                            Spacer(Modifier.testTag("heatmap_cell_$slot").semantics {
                                contentDescription = description
                                selected = isSelected
                                collectionItemInfo = CollectionItemInfo(row, 1, col, 1)
                            }.then(action))
                        }
                    }
                },
            ) { measurables, constraints ->
                val tiles = measurables.mapIndexed { col, measurable ->
                    measurable.measure(Constraints.fixed(grid.x[col + 1] - grid.x[col], constraints.maxHeight))
                }
                layout(constraints.maxWidth, constraints.maxHeight) {
                    tiles.forEachIndexed { col, tile -> tile.place(grid.x[col] - grid.x[0], 0) }
                }
            }
        }
    }
}

@Composable
private fun needsCellNavigation(): Boolean {
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    var enabled by remember(manager) { mutableStateOf(manager.isEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.AccessibilityStateChangeListener { enabled = it }
        manager.addAccessibilityStateChangeListener(listener)
        enabled = manager.isEnabled
        onDispose { manager.removeAccessibilityStateChangeListener(listener) }
    }
    return enabled || LocalInputModeManager.current.inputMode == InputMode.Keyboard
}

private class MatrixGrid(
    val rows: Int,
    private val density: Float,
    private val labelSize: Float,
) {
    val x = IntArray(HEATMAP_COLUMNS + 1)
    val y = IntArray(rows + 1)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val tile = Rect()

    fun resize(width: Int, height: Int) {
        if (x.last() == width && y.last() == height) return
        val left = minOf((labelSize * 2.6f).roundToInt(), width / 6)
        val top = minOf((labelSize * 1.7f).roundToInt(), height / 6)
        for (i in x.indices) x[i] = left + (width - left) * i / HEATMAP_COLUMNS
        for (i in y.indices) y[i] = top + (height - top) * i / rows
    }

    fun slotAt(px: Float, py: Float): Int? {
        if (px < x.first() || py < y.first() || px >= x.last() || py >= y.last()) return null
        return y.indexOfLast { it <= py } * HEATMAP_COLUMNS + x.indexOfLast { it <= px }
    }

    fun draw(
        canvas: Canvas,
        model: PhotoHeatmapYear,
        mode: PhotoHeatmapGranularity,
        palette: HeatmapMatrixPalette,
        selectedDate: LocalDate?,
        today: LocalDate,
        focused: LocalDate?,
    ) {
        text.color = palette.label
        val axisTextSize = minOf(labelSize, x.first() / 2.6f, y.first() / 1.5f)
        text.textSize = axisTextSize
        WEEKDAYS.forEachIndexed { col, name -> drawText(canvas, name, (x[col] + x[col + 1]) / 2f, y.first() / 2f) }
        for (month in model.monthLabels) {
            if (month.spanWeeks == 0) continue
            val row = month.startWeekIndex
            text.textSize = axisTextSize
            val labelWidth = text.measureText(month.label)
            val available = (x.first() - 2 * density).coerceAtLeast(0f)
            if (labelWidth > available) text.textSize *= available / labelWidth
            drawText(canvas, month.label, x.first() / 2f, (y[row] + y[row + 1]) / 2f)
        }
        for (slot in 0 until rows * HEATMAP_COLUMNS) {
            val cell = model.periodAt(slot, mode)
            val row = slot / HEATMAP_COLUMNS
            val col = slot % HEATMAP_COLUMNS
            tile.set(x[col], y[row], x[col + 1], y[row + 1])
            if (tile.isEmpty) continue
            val gap = minOf(density, tile.height() / 8f, tile.width() / 8f)
            val radius = minOf(2f * density, tile.height() / 4f)
            val left = tile.left + gap
            val top = tile.top + gap
            val right = tile.right - gap
            val bottom = tile.bottom - gap
            fill.color = palette.levels[cell?.level ?: 0]
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, fill)
            if (cell == null) continue
            val date = model.dayCells[slot].date
            val highlighted = cell.startDate == selectedDate || date == focused
            if (highlighted || date == today) {
                line.color = if (highlighted) palette.selection else palette.today
                line.strokeWidth = minOf((if (highlighted) 2f else 1f) * density, (bottom - top) / 3f, (right - left) / 3f)
                val inset = line.strokeWidth / 2f
                canvas.drawRoundRect(left + inset, top + inset, right - inset, bottom - inset, radius, radius, line)
            }
        }
    }

    private fun drawText(canvas: Canvas, value: String, cx: Float, cy: Float) =
        canvas.drawText(value, cx, cy - (text.ascent() + text.descent()) / 2f, text)

    private companion object {
        val WEEKDAYS = listOf("日", "一", "二", "三", "四", "五", "六")
    }
}
