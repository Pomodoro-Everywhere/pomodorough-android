package me.egigoka.pomodorough.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs
import me.egigoka.pomodorough.R
import me.egigoka.pomodorough.domain.elapsedMinutes
import me.egigoka.pomodorough.data.AppState
import me.egigoka.pomodorough.data.HistoryItem
import me.egigoka.pomodorough.data.LandscapeCoordMax
import me.egigoka.pomodorough.data.LandscapePeak
import me.egigoka.pomodorough.data.LandscapePoint
import me.egigoka.pomodorough.data.LandscapeRange
import me.egigoka.pomodorough.data.LandscapeResult
import me.egigoka.pomodorough.data.LandscapeSpan
import me.egigoka.pomodorough.data.buildLandscapeSpans

internal const val MountainsScreenTag = "mountainsScreen"
internal const val MountainsRidgeTag = "mountainsRidge"
internal const val MountainsDetailCardTag = "mountainsDetailCard"
internal const val MountainsListRowTagPrefix = "mountainsListRow_"

/**
 * DESIGN §11 & LANDSCAPE.md: straight-line filled ridge polygons (`far` then `near`)
 * scaled directly from Core integer coordinates (0..10,000), with no smoothing or added shapes.
 */
@Composable
internal fun LandscapeRidgeCanvas(
    landscape: LandscapeResult?,
    selectedPeakIndex: Int?,
    showNowLine: Boolean,
    modifier: Modifier = Modifier,
    now: Instant = Instant.now(),
    onSelectPeak: ((Int) -> Unit)? = null,
) {
    val farColor = if (LocalPomodoroughDarkTheme.current) DialSpec.shortBreak.peaks else DialSpec.focus.peaks.copy(alpha = 0.45f)
    val nearColor = if (LocalPomodoroughDarkTheme.current) DialSpec.shortBreak.valley else DialSpec.focus.valley.copy(alpha = 0.85f)
    val nowColor = DialSpec.focus.ring
    val tapModifier = if (onSelectPeak != null && landscape != null && landscape.peaks.isNotEmpty()) {
        Modifier.pointerInput(landscape.peaks, onSelectPeak) {
            detectTapGestures { offset ->
                nearestPeakIndex(landscape.peaks, offset.x, size.width.toFloat())?.let(onSelectPeak)
            }
        }
    } else Modifier
    Canvas(modifier.then(tapModifier)) {
        if (landscape == null || (landscape.far.isEmpty() && landscape.near.isEmpty())) {
            drawFlatHorizon(nearColor)
            return@Canvas
        }
        drawRidgePolygon(landscape.far, farColor)
        drawRidgePolygon(landscape.near, nearColor)
        if (showNowLine) {
            nowLineFraction(landscape.windowStart, landscape.windowEnd, now)?.let { frac ->
                val x = frac * size.width
                drawLine(nowColor, Offset(x, size.height * 0.1f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
            }
        }
        selectedPeakIndex?.let { landscape.peaks.getOrNull(it) }?.let { peak ->
            val cx = peak.x.toFloat() / LandscapeCoordMax * size.width
            val cy = size.height - (peak.y.toFloat() / LandscapeCoordMax * size.height)
            drawCircle(Midnight, radius = 6.dp.toPx(), center = Offset(cx, cy))
            drawCircle(Butter, radius = 4.dp.toPx(), center = Offset(cx, cy))
        }
    }
}

private fun DrawScope.drawFlatHorizon(color: Color) {
    val y = size.height * 0.88f
    drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = 2.dp.toPx())
}

private fun DrawScope.drawRidgePolygon(points: List<LandscapePoint>, color: Color) {
    if (points.size < 2) return
    val w = size.width
    val h = size.height
    val path = Path().apply {
        val firstX = points.first().x.toFloat() / LandscapeCoordMax * w
        val firstY = h - (points.first().y.toFloat() / LandscapeCoordMax * h)
        moveTo(firstX, h)
        lineTo(firstX, firstY)
        for (i in 1 until points.size) {
            val px = points[i].x.toFloat() / LandscapeCoordMax * w
            val py = h - (points[i].y.toFloat() / LandscapeCoordMax * h)
            lineTo(px, py)
        }
        val lastX = points.last().x.toFloat() / LandscapeCoordMax * w
        lineTo(lastX, h)
        close()
    }
    drawPath(path, color)
}

internal fun nearestPeakIndex(peaks: List<LandscapePeak>, tapX: Float, width: Float): Int? {
    if (peaks.isEmpty() || width <= 0f) return null
    val tapCoord = (tapX / width) * LandscapeCoordMax
    return peaks.indices.minByOrNull { abs(peaks[it].x - tapCoord) }
}

internal fun nowLineFraction(windowStart: String, windowEnd: String, now: Instant): Float? {
    // expected-silent: omit now line if window bounds cannot be parsed.
    val startMs = runCatching { Instant.parse(windowStart).toEpochMilli() }.getOrNull() ?: return null
    val endMs = runCatching { Instant.parse(windowEnd).toEpochMilli() }.getOrNull() ?: return null
    val nowMs = now.toEpochMilli()
    if (endMs <= startMs || nowMs < startMs || nowMs > endMs) return null
    return ((nowMs - startMs).toDouble() / (endMs - startMs).toDouble()).toFloat()
}

private data class MountainsViewModelData(
    val range: LandscapeRange,
    val anchorDate: LocalDate,
    val dayKey: LocalDayKey,
    val spans: List<LandscapeSpan>,
    val landscape: LandscapeResult?,
    val historyById: Map<String, HistoryItem>,
    val titlesById: Map<String, String>,
    val periodLabel: String,
)

@Composable
internal fun MountainsScreen(
    state: AppState,
    computeLandscape: (List<LandscapeSpan>, List<HistoryItem>) -> LandscapeResult?,
    padding: PaddingValues,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    initialRange: LandscapeRange = LandscapeRange.Day,
    initialDate: LocalDate? = null,
) {
    val dayKey = rememberLocalDayKey()
    var range by rememberSaveable { mutableStateOf(initialRange) }
    var anchorIso by rememberSaveable { mutableStateOf((initialDate ?: dayKey.day).toString()) }
    var selectedPeak by remember(range, anchorIso) { mutableStateOf<Int?>(null) }
    // expected-silent: fall back to current local day if saved anchor date is malformed.
    val anchorDate = remember(anchorIso) { runCatching { LocalDate.parse(anchorIso) }.getOrDefault(dayKey.day) }
    val spans = remember(range, anchorDate, dayKey.zone) { buildLandscapeSpans(range, anchorDate, dayKey.zone) }
    val landscape = remember(spans, state.history) { computeLandscape(spans, state.history) }
    val data = MountainsViewModelData(
        range = range, anchorDate = anchorDate, dayKey = dayKey, spans = spans, landscape = landscape,
        historyById = remember(state.history) { state.history.associateBy { it.id } },
        titlesById = remember(state.knownTasks) { state.knownTasks.associateBy({ it.id }, { it.title }) },
        periodLabel = formatPeriodLabel(range, spans, anchorDate),
    )
    val drillDown: (LandscapeSpan) -> Unit = { span ->
        drillDownRange(range)?.let { next ->
            range = next
            anchorIso = span.startDate.toString()
            selectedPeak = null
        }
    }
    MountainsScreenBody(
        data = data, selectedPeak = selectedPeak, padding = padding,
        onSelectRange = { range = it; selectedPeak = null },
        onShiftPeriod = { delta -> anchorIso = shiftAnchorDate(range, anchorDate, delta).toString() },
        onSelectPeak = { selectedPeak = it }, onDrillDown = drillDown,
        onBack = onBack, onOpenSettings = onOpenSettings,
    )
}

@Composable
private fun MountainsScreenBody(
    data: MountainsViewModelData,
    selectedPeak: Int?,
    padding: PaddingValues,
    onSelectRange: (LandscapeRange) -> Unit,
    onShiftPeriod: (Long) -> Unit,
    onSelectPeak: (Int) -> Unit,
    onDrillDown: (LandscapeSpan) -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().padding(padding),
        contentAlignment = Alignment.TopCenter,
    ) {
        val ridgeHeight = minOf(maxHeight * 0.30f, maxWidth * 0.56f)
        LazyColumn(
            modifier = Modifier.widthIn(max = SecondaryTabMaxWidth).fillMaxSize().testTag(MountainsScreenTag),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "mountains_bar") {
                SubRouteTopBar(stringResource(R.string.mountains), onBack, trailing = { SettingsIconButton(onOpenSettings) })
            }
            item(key = "range_picker") { MountainsRangePicker(data.range, onSelectRange) }
            item(key = "period_nav") {
                MountainsPeriodBar(data.periodLabel, { onShiftPeriod(-1) }, { onShiftPeriod(1) })
            }
            item(key = "ridge_card") {
                MountainsRidgeCard(
                    landscape = data.landscape, periodLabel = data.periodLabel, selectedPeak = selectedPeak,
                    showNowLine = data.range == LandscapeRange.Day && data.anchorDate == data.dayKey.day,
                    ridgeHeight = ridgeHeight, onSelectPeak = onSelectPeak,
                )
            }
            mountainsDetailAndList(data, selectedPeak, onSelectPeak, onDrillDown)
        }
    }
}

private fun LazyListScope.mountainsDetailAndList(
    data: MountainsViewModelData,
    selectedPeak: Int?,
    onSelectPeak: (Int) -> Unit,
    onDrillDown: (LandscapeSpan) -> Unit,
) {
    selectedPeak?.let { idx ->
        data.landscape?.peaks?.getOrNull(idx)?.let { peak ->
            item(key = "selected_peak_detail") {
                MountainsPeakDetailCard(
                    peak, data.range, data.spans, data.historyById, data.titlesById, data.dayKey.zone, onDrillDown,
                )
            }
        }
    }
    val peaks = data.landscape?.peaks.orEmpty()
    item(key = "list_heading") {
        Text(
            stringResource(R.string.mountains_sessions_heading),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() },
        )
    }
    if (peaks.isEmpty()) {
        item(key = "flat_land") {
            Text(
                stringResource(R.string.mountains_flat_land),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        return
    }
    itemsIndexed(peaks, key = { idx, _ -> "peak_row_$idx" }) { idx, peak ->
        MountainsPeakListRow(
            idx, peak, data.range, data.spans, data.historyById, data.titlesById, data.dayKey.zone,
            selected = selectedPeak == idx, onClick = { onSelectPeak(idx) }, onDrillDown = onDrillDown,
        )
    }
}

@Composable
private fun MountainsRangePicker(selected: LandscapeRange, onSelect: (LandscapeRange) -> Unit) {
    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        LandscapeRange.entries.forEach { entry ->
            FilterChip(
                selected = entry == selected,
                onClick = { onSelect(entry) },
                label = { Text(stringResource(rangeLabelRes(entry))) },
                colors = chipColors,
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
private fun MountainsPeriodBar(label: String, onPrevious: () -> Unit, onNext: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = stringResource(R.string.mountains_previous_period))
        }
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        IconButton(onClick = onNext, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = stringResource(R.string.mountains_next_period))
        }
    }
}

@Composable
private fun MountainsRidgeCard(
    landscape: LandscapeResult?,
    periodLabel: String,
    selectedPeak: Int?,
    showNowLine: Boolean,
    ridgeHeight: androidx.compose.ui.unit.Dp,
    onSelectPeak: (Int) -> Unit,
) {
    val description = stringResource(R.string.mountains_ridge_description, periodLabel)
    val peaks = landscape?.peaks.orEmpty()
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .focusable()
            .onPreviewKeyEvent { event -> handlePeakArrowKey(event, peaks.size, selectedPeak, onSelectPeak) }
            .semantics { contentDescription = description }
            .testTag(MountainsRidgeTag),
    ) {
        LandscapeRidgeCanvas(
            landscape = landscape,
            selectedPeakIndex = selectedPeak,
            showNowLine = showNowLine,
            onSelectPeak = onSelectPeak,
            modifier = Modifier.fillMaxWidth().height(ridgeHeight),
        )
    }
}

private fun handlePeakArrowKey(
    event: androidx.compose.ui.input.key.KeyEvent,
    count: Int,
    selected: Int?,
    onSelect: (Int) -> Unit,
): Boolean {
    if (count == 0 || event.type != KeyEventType.KeyDown) return false
    return when (event.key) {
        Key.DirectionLeft -> {
            val next = if (selected == null) count - 1 else (selected - 1).coerceAtLeast(0)
            onSelect(next)
            true
        }
        Key.DirectionRight -> {
            val next = if (selected == null) 0 else (selected + 1).coerceAtMost(count - 1)
            onSelect(next)
            true
        }
        else -> false
    }
}

@Composable
private fun MountainsPeakDetailCard(
    peak: LandscapePeak,
    range: LandscapeRange,
    spans: List<LandscapeSpan>,
    historyById: Map<String, HistoryItem>,
    titlesById: Map<String, String>,
    zone: ZoneId,
    onDrillDown: (LandscapeSpan) -> Unit,
) {
    val summary = peakDisplaySummary(peak, range, spans, historyById, titlesById, zone)
    val drillSpan = (peak as? LandscapePeak.Span)?.let { spans.getOrNull(it.span) }
    val canDrill = drillSpan != null && drillDownRange(range) != null
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag(MountainsDetailCardTag),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(summary.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(summary.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (canDrill) {
                TextButton(
                    onClick = { onDrillDown(drillSpan) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.mountains_open_span, summary.title)) }
            }
        }
    }
}

@Composable
private fun MountainsPeakListRow(
    index: Int,
    peak: LandscapePeak,
    range: LandscapeRange,
    spans: List<LandscapeSpan>,
    historyById: Map<String, HistoryItem>,
    titlesById: Map<String, String>,
    zone: ZoneId,
    selected: Boolean,
    onClick: () -> Unit,
    onDrillDown: (LandscapeSpan) -> Unit,
) {
    val summary = peakDisplaySummary(peak, range, spans, historyById, titlesById, zone)
    val drillSpan = (peak as? LandscapePeak.Span)?.let { spans.getOrNull(it.span) }
    val bg = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLowest
    Surface(
        color = bg,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 3.dp)
            .testTag(MountainsListRowTagPrefix + index)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(summary.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(summary.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (drillSpan != null && drillDownRange(range) != null) {
                TextButton(onClick = { onDrillDown(drillSpan) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.mountains_open_span, summary.title))
                }
            }
        }
    }
}

private data class PeakDisplaySummary(val title: String, val subtitle: String)

@Composable
private fun peakDisplaySummary(
    peak: LandscapePeak,
    range: LandscapeRange,
    spans: List<LandscapeSpan>,
    historyById: Map<String, HistoryItem>,
    titlesById: Map<String, String>,
    zone: ZoneId,
): PeakDisplaySummary = when (peak) {
    is LandscapePeak.Session -> {
        val row = historyById[peak.historyId]
        val title = row?.taskId?.let(titlesById::get) ?: stringResource(R.string.focus)
        // LANDSCAPE.md & DESIGN §7: never show an estimated start as a fact.
        val timeIso = if (peak.startedAt != null && row?.startEstimated != true) peak.startedAt else peak.endedAt
        val clock = formatShortClock(timeIso, zone)
        val duration = formatMinutes(elapsedMinutes(peak.elapsedMs))
        PeakDisplaySummary(title, if (clock.isNotEmpty()) "$clock · $duration" else duration)
    }
    is LandscapePeak.Span -> {
        val span = spans.getOrNull(peak.span)
        val title = span?.let { formatSpanLabel(range, it) }.orEmpty()
        val duration = formatMinutes(elapsedMinutes(peak.elapsedMs))
        PeakDisplaySummary(title, stringResource(R.string.mountains_span_summary, peak.sessions, duration))
    }
}

private fun rangeLabelRes(range: LandscapeRange): Int = when (range) {
    LandscapeRange.Day -> R.string.mountains_range_day
    LandscapeRange.Week -> R.string.mountains_range_week
    LandscapeRange.Month -> R.string.mountains_range_month
    LandscapeRange.Quarter -> R.string.mountains_range_quarter
    LandscapeRange.Year -> R.string.mountains_range_year
}

internal fun drillDownRange(range: LandscapeRange): LandscapeRange? = when (range) {
    LandscapeRange.Day -> null
    LandscapeRange.Week, LandscapeRange.Month -> LandscapeRange.Day
    LandscapeRange.Quarter -> LandscapeRange.Week
    LandscapeRange.Year -> LandscapeRange.Month
}

internal fun shiftAnchorDate(range: LandscapeRange, anchor: LocalDate, delta: Long): LocalDate = when (range) {
    LandscapeRange.Day -> anchor.plusDays(delta)
    LandscapeRange.Week -> anchor.plusWeeks(delta)
    LandscapeRange.Month -> anchor.plusMonths(delta)
    LandscapeRange.Quarter -> anchor.plusWeeks(delta * 13)
    LandscapeRange.Year -> anchor.plusYears(delta)
}

private fun formatPeriodLabel(range: LandscapeRange, spans: List<LandscapeSpan>, anchor: LocalDate): String {
    val locale = Locale.getDefault()
    return when (range) {
        LandscapeRange.Day -> DateTimeFormatter.ofPattern("EEEE, MMM d", locale).format(anchor)
        LandscapeRange.Week -> {
            val first = spans.firstOrNull()?.startDate ?: anchor
            val last = spans.lastOrNull()?.startDate ?: anchor
            val fmt = DateTimeFormatter.ofPattern("MMM d", locale)
            "${fmt.format(first)} – ${fmt.format(last)}"
        }
        LandscapeRange.Month -> DateTimeFormatter.ofPattern("MMMM yyyy", locale).format(anchor)
        LandscapeRange.Quarter -> {
            val first = spans.firstOrNull()?.startDate ?: anchor
            val last = spans.lastOrNull()?.endDateExclusive?.minusDays(1) ?: anchor
            val fmt = DateTimeFormatter.ofPattern("MMM d", locale)
            "${fmt.format(first)} – ${fmt.format(last)}"
        }
        LandscapeRange.Year -> anchor.year.toString()
    }
}

private fun formatSpanLabel(range: LandscapeRange, span: LandscapeSpan): String {
    val locale = Locale.getDefault()
    return when (range) {
        LandscapeRange.Day -> DateTimeFormatter.ofPattern("MMM d", locale).format(span.startDate)
        LandscapeRange.Week, LandscapeRange.Month -> DateTimeFormatter.ofPattern("EEE, MMM d", locale).format(span.startDate)
        LandscapeRange.Quarter -> DateTimeFormatter.ofPattern("MMM d", locale).format(span.startDate)
        LandscapeRange.Year -> DateTimeFormatter.ofPattern("MMMM", locale).format(span.startDate)
    }
}

private fun formatShortClock(iso: String, zone: ZoneId): String =
    // expected-silent: fallback to blank time if ISO timestamp is malformed.
    runCatching {
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
            .withLocale(Locale.getDefault())
            .format(Instant.parse(iso).atZone(zone))
    }.getOrDefault("")
