package com.h_ide4pda.unplugged

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What the chart shows, for a running charge or one from the history. */
data class ChartData(
    val startT: Long,
    val points: List<ChartPoint>,
    /** Set for a running charge: "now" is shown instead of the average. */
    val nowW: Double?,
    val avgW: Double,
    val peakW: Double,
    val maxC: Double,
    val startLevel: Int,
    val endLevel: Int,
    val sources: List<String>,
) {
    val endT get() = points.lastOrNull()?.t ?: startT
    val span get() = (endT - startT).coerceAtLeast(60_000L)
}

fun ChargeLog.chartData(): ChartData {
    val points = samples.mapIndexed { i, s ->
        ChartPoint(
            s.t, ChargeMath.smoothedW(samples, i), s.tempC, s.level, if (s.screenOn) 1.0 else 0.0,
            i > 0 && Glue.breakBetween(parts, samples[i - 1].t, s.t),
        )
    }
    val (avg, peak) = ChargeMath.avgPeakW(samples)
    return ChartData(
        connectedAt, points, points.lastOrNull()?.watts ?: 0.0, avg, peak,
        samples.maxOfOrNull { it.tempC } ?: 0.0, startLevel, samples.lastOrNull()?.level ?: startLevel,
        Glue.sources(parts),
    )
}

fun ChargeRecord.chartData() = ChartData(
    startAt, points, null, avgW, peakW, maxTempC, startLevel, endLevel, Glue.sources(segments),
)

private class Geometry(val margin: Dp, val end: Dp)

private val COMPACT = Geometry(40.dp, 6.dp)
private val EXPANDED = Geometry(46.dp, 6.dp)

/** The chart inside a card: two graphs, the screen strip, the clock times. */
@Composable
fun ColumnScope.CompactChart(data: ChartData, onExpand: () -> Unit) {
    var selected by rememberSaveable(data.startT) { mutableStateOf<Long?>(null) }
    val index = selected?.let { ChartScale.nearest(data.points.map { p -> p.t }, it) } ?: -1
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.chart_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        FilledTonalIconButton(onClick = onExpand, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_expand), stringResource(R.string.chart_expand), Modifier.size(20.dp))
        }
    }
    if (data.points.isEmpty()) return
    Graphs(data, COMPACT, false, index, { selected = it }, { selected = null })
    val colors = ChartColors.current()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.width(16.dp).height(8.dp).background(colors.screen, RoundedCornerShape(4.dp)))
        Text(stringResource(R.string.chart_screen_on), style = MaterialTheme.typography.bodySmall)
    }
    Text(
        stringResource(R.string.chart_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Full screen in landscape; the previous orientation and the system bars come back on leaving. */
@Composable
fun ExpandedChart(data: ChartData, onClose: () -> Unit) {
    val context = LocalContext.current
    DisposableEffect(Unit) {
        val activity = context as Activity
        val before = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val bars = activity.window.insetsController
        bars?.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsets.Type.systemBars())
        onDispose {
            bars?.show(WindowInsets.Type.systemBars())
            activity.requestedOrientation = before
        }
    }
    BackHandler(onBack = onClose)
    var selected by rememberSaveable(data.startT) { mutableStateOf<Long?>(null) }
    val index = selected?.let { ChartScale.nearest(data.points.map { p -> p.t }, it) } ?: -1
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.displayCutoutPadding().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalIconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_collapse), stringResource(R.string.chart_collapse), Modifier.size(20.dp))
                }
                Text(
                    stringResource(
                        R.string.chart_full_title, dateTime(data.startT), clock(context, data.endT),
                        data.startLevel, data.endLevel, sourceText(data.sources),
                    ),
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (index >= 0) Plaque(Modifier) {
                    val p = data.points[index]
                    Text(
                        stringResource(
                            R.string.chart_plaque_line,
                            clock(context, p.t), num(p.watts, 0), num(p.tempC), p.level, screenWord(p),
                        ),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    )
                }
            }
            if (data.points.isNotEmpty()) Graphs(data, EXPANDED, true, index, { selected = it })
        }
    }
}

@Composable
private fun Plaque(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), content = content)
    }
}

@Composable
private fun screenWord(p: ChartPoint) =
    stringResource(if (p.screen >= 0.5) R.string.chart_screen_yes else R.string.chart_screen_no)

@Composable
private fun SeriesHeader(color: Color, title: Int, value: String, touched: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.width(16.dp).height(3.dp).background(color))
        // The values under the finger take the whole row, title included; the height stays the same.
        if (touched != null) Text(
            touched, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        ) else {
            Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Text(
                value, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
        }
    }
}

/** Both graphs, the strip and the times; one touch area, so the marker runs through all of them. */
@Composable
private fun ColumnScope.Graphs(
    data: ChartData, g: Geometry, expanded: Boolean, index: Int, onSelect: (Long) -> Unit,
    onRelease: () -> Unit = {},
) {
    val colors = ChartColors.current()
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = muted.copy(alpha = 0.2f)
    val surface = MaterialTheme.colorScheme.surface
    val label = TextStyle(color = muted, fontSize = 11.sp)
    val measurer = rememberTextMeasurer()
    val context = LocalContext.current
    val latest by rememberUpdatedState(data)
    val release by rememberUpdatedState(onRelease)
    val points = data.points
    val marker = points.getOrNull(index)
    val top = ChartScale.powerTop(maxOf(data.peakW, points.maxOf { it.watts }))
    val (low, high) = ChartScale.tempRange(points.minOf { it.tempC }, maxOf(data.maxC, points.maxOf { it.tempC }))
    val runs = points.indices.fold(mutableListOf<MutableList<ChartPoint>>()) { acc, i ->
        if (acc.isEmpty() || points[i].breakBefore) acc.add(mutableListOf())
        acc.last().add(points[i])
        acc
    }

    fun DrawScope.x(t: Long): Float {
        val left = g.margin.toPx()
        return left + (t - data.startT).toFloat() / data.span * (size.width - g.end.toPx() - left)
    }

    fun DrawScope.labelPad() = measurer.measure("0", label).size.height / 2f

    fun DrawScope.axisText(measurer: TextMeasurer, value: String, right: Float, cy: Float) {
        val layout = measurer.measure(value, label)
        val y = (cy - layout.size.height / 2f).coerceIn(0f, (size.height - layout.size.height).coerceAtLeast(0f))
        drawText(layout, topLeft = Offset((right - layout.size.width).coerceAtLeast(0f), y))
    }

    fun DrawScope.series(color: Color, fill: Color?, base: Float, y: (ChartPoint) -> Float) {
        runs.forEach { run ->
            val path = Path()
            run.forEachIndexed { i, p ->
                if (i == 0) path.moveTo(x(p.t), y(p)) else path.lineTo(x(p.t), y(p))
            }
            if (fill != null) {
                val area = Path().apply {
                    addPath(path)
                    lineTo(x(run.last().t), base)
                    lineTo(x(run.first().t), base)
                    close()
                }
                drawPath(area, fill)
            }
            drawPath(path, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (marker != null) {
            val mx = x(marker.t)
            drawLine(onSurface, Offset(mx, 0f), Offset(mx, size.height), 1.dp.toPx())
            drawCircle(surface, 5.dp.toPx(), Offset(mx, y(marker)))
            drawCircle(color, 3.5.dp.toPx(), Offset(mx, y(marker)))
        }
    }

    val touch = Modifier.pointerInput(Unit) {
        fun select(px: Float) {
            val left = g.margin.toPx()
            val share = ((px - left) / (size.width - g.end.toPx() - left)).coerceIn(0f, 1f)
            onSelect(latest.startT + (share * latest.span).toLong())
        }
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            select(down.position.x)
            // Only a sideways move is taken over: vertical ones still scroll the page.
            val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
            if (drag != null) {
                select(drag.position.x)
                horizontalDrag(drag.id) {
                    select(it.position.x)
                    it.consume()
                }
            }
            // The finger is up, or the page took the gesture to scroll.
            release()
        }
    }

    Column(
        (if (expanded) Modifier.weight(1f) else Modifier).fillMaxWidth().then(touch),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SeriesHeader(
            colors.power, R.string.legend_power,
            data.nowW?.let { stringResource(R.string.chart_now_peak, num(it, 0), num(data.peakW, 0)) }
                .takeIf { !expanded } ?: stringResource(R.string.chart_avg_peak, num(data.avgW, 0), num(data.peakW, 0)),
            marker?.takeIf { !expanded }?.let {
                stringResource(
                    R.string.chart_plaque_line,
                    clock(context, it.t), num(it.watts, 0), num(it.tempC), it.level, screenWord(it),
                )
            },
        )
        Canvas((if (expanded) Modifier.weight(5f) else Modifier.height(120.dp)).fillMaxWidth()) {
            fun y(w: Double) = ChartScale.y(w, 0.0, top.toDouble(), size.height, labelPad())
            val step = ChartScale.powerLabelStep(top, expanded)
            for (w in 0..top step 10) {
                drawLine(grid, Offset(g.margin.toPx(), y(w.toDouble())), Offset(size.width - g.end.toPx(), y(w.toDouble())), 1.dp.toPx())
                if (w in ChartScale.labels(0, top, step)) axisText(measurer, "$w W", g.margin.toPx() - 6.dp.toPx(), y(w.toDouble()))
            }
            series(colors.power, colors.powerFill, y(0.0)) { y(it.watts) }
        }
        SeriesHeader(
            colors.temperature, R.string.legend_temp,
            if (expanded) stringResource(R.string.chart_temp_from_max, num(points.first().tempC), num(data.maxC))
            else stringResource(R.string.chart_temp_max, num(data.maxC)),
        )
        Canvas((if (expanded) Modifier.weight(3f) else Modifier.height(72.dp)).fillMaxWidth()) {
            fun y(c: Double) = ChartScale.y(c, low.toDouble(), high.toDouble(), size.height, labelPad())
            val step = ChartScale.tempLabelStep(low, high)
            for (c in low..high step 2) {
                drawLine(grid, Offset(g.margin.toPx(), y(c.toDouble())), Offset(size.width - g.end.toPx(), y(c.toDouble())), 1.dp.toPx())
                if (c in ChartScale.labels(low, high, step)) axisText(measurer, "$c°", g.margin.toPx() - 6.dp.toPx(), y(c.toDouble()))
            }
            series(colors.temperature, null, y(low.toDouble())) { y(it.tempC) }
        }
        val screenLabel = stringResource(R.string.chart_screen)
        Canvas(Modifier.fillMaxWidth().height(if (expanded) 12.dp else 10.dp)) {
            axisText(measurer, screenLabel, g.margin.toPx() - 6.dp.toPx(), size.height / 2)
            val radius = CornerRadius(size.height / 2)
            fun bar(from: Long, to: Long, color: Color) =
                drawRoundRect(color, Offset(x(from), 0f), Size(x(to) - x(from), size.height), radius)
            runs.forEach { run ->
                bar(run.first().t, run.last().t, muted.copy(alpha = 0.15f))
                // Neighbouring points with the screen on make one bar.
                var from: Long? = null
                var share = 0.0
                var count = 0
                run.forEachIndexed { i, p ->
                    val on = p.screen > 0 && i < run.lastIndex
                    if (on) {
                        if (from == null) from = p.t
                        share += p.screen
                        count++
                    } else {
                        from?.let { bar(it, p.t, colors.screen.copy(alpha = (share / count).toFloat().coerceIn(0.35f, 1f))) }
                        from = null
                        share = 0.0
                        count = 0
                    }
                }
            }
            if (marker != null) drawLine(onSurface, Offset(x(marker.t), 0f), Offset(x(marker.t), size.height), 1.dp.toPx())
        }
        val timeTitle = stringResource(R.string.chart_time)
        val levelTitle = stringResource(R.string.chart_level)
        Canvas(Modifier.fillMaxWidth().height(if (expanded) 32.dp else 16.dp)) {
            val line = 15.dp.toPx()
            if (expanded) {
                axisText(measurer, timeTitle, g.margin.toPx() - 6.dp.toPx(), line / 2)
                axisText(measurer, levelTitle, g.margin.toPx() - 6.dp.toPx(), line * 1.5f)
            }
            fun centered(value: String, cx: Float, y: Float, style: TextStyle) {
                val layout = measurer.measure(value, style)
                val left = (cx - layout.size.width / 2f).coerceIn(g.margin.toPx(), size.width - layout.size.width)
                drawText(layout, topLeft = Offset(left, y))
            }
            val fits = ((size.width - g.margin.toPx()) / 56.dp.toPx()).toInt().coerceAtLeast(2)
            val step = ChartScale.timeStepMin(data.span, if (expanded) fits else minOf(fits, 5))
            ChartScale.timeTicks(data.startT, data.startT + data.span, step).forEach { t ->
                centered(clock(context, t), x(t), 0f, label)
                if (expanded) {
                    val p = points[ChartScale.nearest(points.map { it.t }, t)]
                    centered("${p.level}%", x(t), line, label.copy(color = onSurface))
                }
            }
        }
    }
}
