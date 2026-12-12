package com.jinof.apm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val EXTRA_HEATMAP_GRANULARITY = "photo_heatmap_granularity"
private const val EXTRA_HEATMAP_START_DATE = "photo_heatmap_start_date"
private const val EXTRA_HEATMAP_END_DATE = "photo_heatmap_end_date"
private const val EXTRA_HEATMAP_COUNT = "photo_heatmap_count"

internal fun Intent.putPhotoHeatmapSelection(selection: PhotoHeatmapSelection): Intent = apply {
    putExtra(EXTRA_HEATMAP_GRANULARITY, selection.granularity.name)
    putExtra(EXTRA_HEATMAP_START_DATE, selection.startDate.toString())
    putExtra(EXTRA_HEATMAP_END_DATE, selection.endDate.toString())
    putExtra(EXTRA_HEATMAP_COUNT, selection.count)
}

internal fun Intent.photoHeatmapSelection(): PhotoHeatmapSelection? = runCatching {
    PhotoHeatmapSelection(
        PhotoHeatmapGranularity.valueOf(getStringExtra(EXTRA_HEATMAP_GRANULARITY) ?: return@runCatching null),
        LocalDate.parse(getStringExtra(EXTRA_HEATMAP_START_DATE) ?: return@runCatching null),
        LocalDate.parse(getStringExtra(EXTRA_HEATMAP_END_DATE) ?: return@runCatching null),
        getIntExtra(EXTRA_HEATMAP_COUNT, 0),
    )
}.getOrNull()

internal fun Context.observeHeatmapCalendar(onChange: () -> Unit): BroadcastReceiver {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onChange()
    }
    androidx.core.content.ContextCompat.registerReceiver(
        this, receiver, IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        },
        androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    return receiver
}

class PhotoHeatmapActivity : ComponentActivity() {
    private var revision by mutableIntStateOf(0)
    private lateinit var calendarReceiver: BroadcastReceiver

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableApmEdgeToEdge()
        calendarReceiver = observeHeatmapCalendar { revision++ }
        setContent {
            val result by produceState<Result<PreparedHeatmap>?>(null, revision) {
                value = withContext(Dispatchers.IO) {
                    runCatching { ApmDatabase(applicationContext).use { it.preparedHeatmap() } }
                }
            }
            ApmTheme {
                val error = if (result?.isFailure == true) "读取热力图失败" else null
                PhotoHeatmapPage(result?.getOrNull(), error) { selection ->
                    startActivity(Intent(this, MainActivity::class.java)
                        .putPhotoHeatmapSelection(selection)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    finish()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        revision++
    }

    override fun onDestroy() {
        unregisterReceiver(calendarReceiver)
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhotoHeatmapPage(
    data: PreparedHeatmap?,
    loadError: String? = null,
    onViewPhotos: (PhotoHeatmapSelection) -> Unit,
) {
    var chosenEndYear by rememberSaveable { mutableStateOf<Int?>(null) }
    val window = data?.let { prepared ->
        val currentYear = prepared.today.year
        heatmapWindow(prepared.today, (chosenEndYear ?: currentYear).coerceAtMost(currentYear))
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("照片热力图", style = MaterialTheme.typography.titleLarge)
                        Text(
                            window?.let { "${it.start} 至 ${it.endInclusive}" } ?: "年度照片密度",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (data == null || window == null) {
            Box(
                modifier = Modifier.fillMaxSize().testTag("heatmap_loading"),
                contentAlignment = Alignment.Center,
            ) {
                if (loadError == null) CircularProgressIndicator() else Text(loadError)
            }
        } else {
            val currentYear = data.today.year
            val endYear = window.endInclusive.year
            var granularity by rememberSaveable { mutableStateOf(PhotoHeatmapGranularity.DAY) }
            var selectedDay by rememberSaveable(endYear, granularity) { mutableStateOf<Long?>(null) }
            val heatmap = data.byEndYear[endYear] ?: key(window) {
                // Years outside the catalog only need an empty calendar template.
                val empty by produceState<PhotoHeatmapYear?>(null) {
                    value = withContext(Dispatchers.Default) { PhotoWallOrganizer.heatmap(window, emptyMap()) }
                }
                empty
            }
            val selectedRange = remember(heatmap, granularity, selectedDay) {
                selectedDay?.let { heatmap?.selection(granularity, LocalDate.ofEpochDay(it)) }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding).padding(horizontal = 6.dp, vertical = 4.dp)
                    .testTag("photo_heatmap_page"),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                PhotoHeatmapTimeControls(
                    yearsBack = currentYear - endYear,
                    granularity = granularity,
                    onGranularity = {
                        granularity = it
                        selectedDay = null
                    },
                    onYearChange = { delta -> chosenEndYear = (endYear + delta).takeUnless { it == currentYear } },
                )
                if (heatmap != null) Column(
                    Modifier.weight(1f).fillMaxWidth().testTag("photo_heatmap_content"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    AnnualPhotoCountHeatmap(Modifier.weight(1f).fillMaxWidth(), heatmap, granularity, data.today, selectedRange) {
                        selectedDay = it.startDate.toEpochDay()
                    }
                    HeatmapFooter(selectedRange, { selectedDay = null }, onViewPhotos)
                }
            }
        }
    }
}

@Composable
private fun PhotoHeatmapTimeControls(
    yearsBack: Int,
    granularity: PhotoHeatmapGranularity,
    onGranularity: (PhotoHeatmapGranularity) -> Unit,
    onYearChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .testTag("heatmap_time_controls"),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { onYearChange(-1) },
            modifier = Modifier.size(36.dp).testTag("heatmap_previous_year"),
        ) {
            Icon(ImageVector.vectorResource(R.drawable.ic_chevron_left), contentDescription = "上一年")
        }
        Text(
            if (yearsBack == 0) "最近一年" else "${yearsBack}年前",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.testTag("heatmap_year_label"),
        )
        IconButton(
            onClick = { onYearChange(1) },
            enabled = yearsBack > 0,
            modifier = Modifier.size(36.dp).testTag("heatmap_next_year"),
        ) {
            Icon(ImageVector.vectorResource(R.drawable.ic_chevron_right), contentDescription = "下一年")
        }
        Spacer(Modifier.weight(1f))
        PhotoHeatmapGranularity.entries.forEach { option ->
            FilterChip(
                selected = granularity == option,
                onClick = { onGranularity(option) },
                label = { Text(option.label) },
                modifier = Modifier
                    .height(32.dp)
                    .testTag("heatmap_granularity_${option.name.lowercase()}"),
            )
        }
    }
}

@Composable
private fun HeatmapFooter(
    selectedRange: PhotoHeatmapSelection?,
    onClearRange: () -> Unit,
    onViewPhotos: (PhotoHeatmapSelection) -> Unit,
) {
    val footerStyle = MaterialTheme.typography.labelSmall
    val footerHeight = maxOf(48.dp, with(LocalDensity.current) { footerStyle.lineHeight.toDp() * 2 + 8.dp })
    Row(
        modifier = Modifier.fillMaxWidth().height(footerHeight).testTag("heatmap_selection_footer"),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectedRange != null) {
            Text(
                "已选 ${heatmapSelectionLabel(selectedRange)} · ${selectedRange.count} 张照片",
                style = footerStyle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .weight(1f)
                    .testTag("selected_photo_range_summary"),
            )
            TextButton(
                onClick = onClearRange,
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.testTag("clear_photo_range"),
            ) {
                Text("清除选择")
            }
            FilledTonalButton(
                onClick = { onViewPhotos(selectedRange) },
                contentPadding = PaddingValues(horizontal = 10.dp),
                modifier = Modifier.testTag("view_selected_photos"),
            ) {
                Text("查看照片")
            }
        }
    }
}

@Composable
private fun AnnualPhotoCountHeatmap(
    modifier: Modifier = Modifier,
    heatmap: PhotoHeatmapYear,
    granularity: PhotoHeatmapGranularity,
    today: LocalDate,
    selectedRange: PhotoHeatmapSelection?,
    onSelectRange: (PhotoHeatmapSelection) -> Unit,
) {
    Column(
        modifier = modifier.fillMaxSize().testTag("photo_wall_heatmap"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "共 ${heatmap.totalCount} 张",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "单${granularity.label}最多 ${heatmap.maxCount(granularity)} 张",
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val label = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
        val ink = MaterialTheme.colorScheme.onSurface.toArgb()
        val palette = remember(label, ink) {
            HeatmapMatrixPalette(
                levels = heatmapColors.map { it.toArgb() },
                label = label,
                today = ink,
                selection = Color(0xFF0969DA).toArgb(),
            )
        }
        HeatmapMatrix(
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("heatmap_matrix"),
            model = heatmap,
            mode = granularity,
            selectedDate = selectedRange?.startDate,
            today = today,
            palette = palette,
            onSelect = onSelectRange,
        )
        GitHubHeatmapGuide()
    }
}

@Composable
private fun GitHubHeatmapGuide() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, end = 20.dp, bottom = 4.dp)
            .testTag("heatmap_guide"),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("少", style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.width(5.dp))
        (0..PhotoWallOrganizer.MAX_HEAT_LEVEL).forEach { level ->
            Surface(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .size(11.dp)
                    .semantics {
                        contentDescription = if (level == 0) "热度0级，无照片" else "热度${level}级"
                    }
                    .testTag("heatmap_guide_level_$level"),
                color = heatmapColors[level],
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shape = RoundedCornerShape(2.dp),
            ) {}
        }
        Spacer(Modifier.width(5.dp))
        Text("多", style = MaterialTheme.typography.labelSmall)
    }
}

private val heatmapColors = listOf(
    Color(0xFFF0F0F0), Color(0xFF9BE9A8), Color(0xFF40C463), Color(0xFF30A14E), Color(0xFF216E39),
)

private val heatmapMonthFormat = DateTimeFormatter.ofPattern("yyyy年M月", Locale.CHINA)
private val heatmapMonthDayFormat = DateTimeFormatter.ofPattern("M月d日", Locale.CHINA)

internal fun heatmapSelectionLabel(selection: PhotoHeatmapSelection): String = when (selection.granularity) {
    PhotoHeatmapGranularity.DAY ->
        selection.startDate.format(heatmapDayFormat)
    PhotoHeatmapGranularity.WEEK -> heatmapRangeLabel(selection.startDate, selection.endDate)
    PhotoHeatmapGranularity.MONTH -> if (selection.startDate.dayOfMonth == 1 && selection.endDate.dayOfMonth == selection.endDate.lengthOfMonth()) {
        selection.startDate.format(heatmapMonthFormat)
    } else heatmapRangeLabel(selection.startDate, selection.endDate)
}

private fun heatmapRangeLabel(startDate: LocalDate, endDate: LocalDate): String = when {
    startDate == endDate -> startDate.format(heatmapDayFormat)
    startDate.year == endDate.year && startDate.month == endDate.month ->
        "${startDate.format(heatmapDayFormat)}–${endDate.dayOfMonth}日"
    startDate.year == endDate.year ->
        "${startDate.format(heatmapDayFormat)}–${endDate.format(heatmapMonthDayFormat)}"
    else ->
        "${startDate.format(heatmapDayFormat)}–${endDate.format(heatmapDayFormat)}"
}
