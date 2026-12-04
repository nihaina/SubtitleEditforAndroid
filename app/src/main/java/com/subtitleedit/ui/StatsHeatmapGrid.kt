package com.subtitleedit.ui

import com.subtitleedit.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal val STATS_HEATMAP_CELL_SIZE = 13.dp
internal val STATS_HEATMAP_CELL_GAP = 3.dp
private val HeatmapCellShape = RoundedCornerShape(3.dp)

private data class HeatmapCellPosition(val column: Int, val row: Int)

// Modifiers describe immutable styles, so cells can share them while keeping separate draw,
// pointer and semantics nodes (and hence independent ripples and clicks).
private class HeatmapCellStyles(colors: ColorScheme) {
    private val fills = List(5) { level ->
        Modifier.clip(HeatmapCellShape).background(heatmapColor(colors, level))
    }
    private val empty = fills[0].border(0.5.dp, colors.outlineVariant.copy(alpha = 0.5f), HeatmapCellShape)
    private val selected = fills.mapIndexed { index, fill ->
        fill.border(1.5.dp, if (index == fills.lastIndex) colors.onPrimary else colors.primary, HeatmapCellShape)
    }

    fun forDay(level: Int, isSelected: Boolean): Modifier {
        val index = if (level in fills.indices) level else fills.lastIndex
        return if (isSelected) selected[index] else if (index == 0) empty else fills[index]
    }
}

/** One layout positions visible days directly; every day keeps its clickable semantics node. */
@Composable
internal fun StatsHeatmapGrid(
    columns: List<List<StatsHeatmapDay?>>,
    visibleColumns: IntRange,
    selectedDate: String,
    currentDate: String? = null,
    hasData: Boolean = true,
    onDayClick: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val styles = remember(colors) { HeatmapCellStyles(colors) }
    val locale = LocalLocale.current.platformLocale
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale) }
    val cells = remember(columns, visibleColumns) {
        buildList {
            for (column in visibleColumns) {
                columns[column].forEachIndexed { row, day ->
                    if (day != null) add(HeatmapCellPosition(column, row))
                }
            }
        }
    }
    val measurePolicy = remember(cells, columns.size) {
        MeasurePolicy { measurables, constraints ->
            val cellSize = STATS_HEATMAP_CELL_SIZE.roundToPx()
            val stride = cellSize + STATS_HEATMAP_CELL_GAP.roundToPx()
            val height = constraints.constrainHeight((STATS_HEATMAP_CELL_SIZE * 7 + STATS_HEATMAP_CELL_GAP * 6).roundToPx())
            val width = constraints.constrainWidth((columns.size * stride - STATS_HEATMAP_CELL_GAP.roundToPx()).coerceAtLeast(0))
            val placeables = measurables.mapIndexed { index, measurable ->
                // Match the original fixed-height week Column when fractional density rounding
                // leaves less than a full cell for its final day.
                val remainingHeight = (height - cells[index].row * stride).coerceIn(0, cellSize)
                measurable.measure(Constraints.fixed(cellSize, remainingHeight))
            }
            layout(width, height) {
                placeables.forEachIndexed { index, placeable ->
                    val cell = cells[index]
                    placeable.placeRelative(cell.column * stride, cell.row * stride)
                }
            }
        }
    }
    Layout(content = {
        for (column in visibleColumns) {
            // Week identity stays stable as the viewport moves; its seven row slots retain
            // the original calendar positions without a keyed group for every single day.
            key(column) {
                columns[column].forEach { day ->
                    if (day != null) {
                        val isSelected = day.date == selectedDate
                        StatsHeatmapCell(day, styles.forDay(day.level, isSelected), isSelected, day.date == currentDate,
                            hasData, dateFormat, onDayClick)
                    }
                }
            }
        }
    }, measurePolicy = measurePolicy)
}

@Composable
private fun StatsHeatmapCell(
    day: StatsHeatmapDay,
    appearance: Modifier,
    isSelected: Boolean,
    isToday: Boolean,
    hasData: Boolean,
    dateFormat: DateTimeFormatter,
    onDayClick: (String) -> Unit,
) {
    val dateLabel = remember(day.date, dateFormat) { LocalDate.parse(day.date).format(dateFormat) }
    val duration = if (hasData) statsDayDurationText(day.durationMs) else stringResource(R.string.loading)
    val label = stringResource(if (isToday) R.string.stats_heatmap_today_cell else R.string.stats_heatmap_day_cell, dateLabel, duration)
    val colors = MaterialTheme.colorScheme
    val todayColor = if (day.level >= 4) colors.onPrimary else colors.tertiary
    // The grid already supplies exact pixel constraints, including clipped final rows.
    Box(
        Modifier.testTag("stats-heatmap-day:${day.date}")
            .semantics { contentDescription = label; selected = isSelected }
            .then(appearance)
            .then(if (isToday) Modifier.drawWithContent {
                drawContent()
                val inset = 4.dp.toPx()
                drawCircle(todayColor, radius = 1.5.dp.toPx(), center = Offset(size.width - inset, size.height - inset))
            } else Modifier)
            .clickable { onDayClick(day.date) }
    )
}

@Composable
internal fun statsDayDurationText(durationMs: Long): String {
    val minutes = durationMs / 60_000L
    return when {
        minutes >= 60 -> stringResource(R.string.stats_day_hours_minutes, minutes / 60, minutes % 60)
        minutes > 0 -> stringResource(R.string.stats_day_minutes, minutes)
        durationMs >= 1_000L -> stringResource(R.string.stats_day_seconds, durationMs / 1_000L)
        durationMs > 0L -> stringResource(R.string.stats_day_under_second)
        else -> stringResource(R.string.stats_day_no_activity)
    }
}

@Composable
internal fun heatmapColor(level: Int): Color = heatmapColor(MaterialTheme.colorScheme, level)

private fun heatmapColor(colors: ColorScheme, level: Int): Color = when (level) {
    0 -> colors.surfaceContainerHighest
    1 -> colors.primary.copy(alpha = 0.28f)
    2 -> colors.primary.copy(alpha = 0.50f)
    3 -> colors.primary.copy(alpha = 0.74f)
    else -> colors.primary
}
