@file:OptIn(ExperimentalMaterial3Api::class)

package com.h_ide4pda.unplugged

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The rows of "Drain by condition", in this order. */
private val CONDITIONS = listOf(false, true).flatMap { screen ->
    listOf(NET_WIFI, NET_MOBILE, NET_NONE).map { Condition(screen, it) }
}

/** "Where the charge went": our own timeline of the shown session. */
@Composable
fun DrainScreen(model: MainViewModel, onApp: (Int) -> Unit, onBack: () -> Unit) {
    var period by rememberSaveable { mutableStateOf(DrainPeriod.SESSION) }
    LaunchedEffect(period) { model.loadDrain(period) }
    val report = model.drain
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.drain_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            Page {
                item {
                    val labels = listOf(R.string.drain_session, R.string.drain_day, R.string.drain_week)
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        DrainPeriod.entries.forEachIndexed { i, option ->
                            SegmentedButton(
                                selected = period == option,
                                onClick = { period = option },
                                shape = SegmentedButtonDefaults.itemShape(i, labels.size),
                                icon = {},
                            ) { Text(stringResource(labels[i]), maxLines = 1) }
                        }
                    }
                }
                when {
                    report == null || report.period != period -> item { Text(stringResource(R.string.drain_loading)) }
                    Timeline.intervals(report.events).isEmpty() -> item { Block { Text(stringResource(R.string.drain_empty)) } }
                    else -> drain(report, model.data?.stats?.capacityMah ?: model.ratedMah.takeIf { it > 0 }?.toDouble())
                }
                model.data?.let { radioCard(it.apps, onApp) }
            }
        }
    }
}

/** Time, mAh and the total %; for a day or a week no total % (it can pass 100), only the rate. */
fun spendText(context: Context, s: Spend, period: DrainPeriod, capacityMah: Double?): String {
    val perHour = Calc.perHour(s.mah, s.percent, s.ms, capacityMah) ?: 0.0
    val rate = context.getString(R.string.drain_rate, Calc.rateText(perHour))
    if (!period.showsTotalPercent) {
        return context.getString(R.string.drain_spend_short, duration(context, s.ms), num(s.mah, 0)) + " · " + rate
    }
    val base = context.getString(R.string.drain_spend, duration(context, s.ms), num(s.mah, 0), if (s.percent < 0.05 && s.mah > 0) "<1" else pct(s.percent))
    return "$base · $rate"
}

@Composable
private fun netName(net: Int) = stringResource(
    when (net) {
        NET_WIFI -> R.string.drain_wifi
        NET_MOBILE -> R.string.drain_mobile
        else -> R.string.drain_no_net
    },
)

private fun LazyListScope.drain(r: DrainView, capacityMah: Double?) {
    item {
        Block(padding = 14.dp) {
            Title(R.string.drain_chart)
            LevelChart(r.events)
        }
    }
    item {
        val context = LocalContext.current
        Block {
            Title(R.string.drain_conditions)
            val rows = CONDITIONS.mapNotNull { k -> r.conditions[k]?.takeIf { it.ms >= Timeline.MIN_ROW_MS }?.let { k to it } }
            if (rows.isEmpty()) Text(stringResource(R.string.drain_cond_empty))
            rows.forEach { (k, s) ->
                Column {
                    Text(
                        "${stringResource(if (k.screenOn) R.string.cond_screen_on else R.string.cond_screen_off)} + ${netName(k.net)}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(spendText(context, s, r.period, capacityMah))
                }
            }
        }
    }
    item {
        val context = LocalContext.current
        Block {
            Title(R.string.drain_apps)
            Text(
                stringResource(R.string.drain_apps_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (r.apps.isEmpty()) Text(stringResource(R.string.drain_apps_empty))
            r.apps.forEach { a ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val icon = a.icon
                    if (icon != null) Image(icon, null, Modifier.size(32.dp))
                    else Icon(painterResource(R.drawable.ic_apps), null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(1f)) {
                        Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            spendText(context, a.spend, r.period, capacityMah),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** Level over the session, the screen and network strips and the clock times; colors of [ChartColors]. */
@Composable
private fun LevelChart(events: List<TimelineEvent>) {
    val context = LocalContext.current
    val colors = ChartColors.current()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = muted.copy(alpha = 0.2f)
    val track = muted.copy(alpha = 0.15f)
    val label = TextStyle(color = muted, fontSize = 11.sp)
    val measurer = rememberTextMeasurer()
    val start = events.first().t
    val span = (events.last().t - start).coerceAtLeast(60_000L)
    val margin = 46.dp
    val end = 6.dp

    fun DrawScope.x(t: Long): Float {
        val left = margin.toPx()
        return left + (t - start).toFloat() / span * (size.width - end.toPx() - left)
    }

    fun DrawScope.leftLabel(text: String, cy: Float) {
        val layout = measurer.measure(text, label)
        val y = (cy - layout.size.height / 2f).coerceIn(0f, (size.height - layout.size.height).coerceAtLeast(0f))
        drawText(layout, topLeft = Offset((margin.toPx() - 6.dp.toPx() - layout.size.width).coerceAtLeast(0f), y))
    }

    fun DrawScope.strip(color: (TimelineEvent) -> Color?) {
        Timeline.intervals(events).forEach { (a, b) ->
            drawRect(color(a) ?: track, Offset(x(a.t), 0f), Size(x(b.t) - x(a.t), size.height))
        }
    }

    Canvas(Modifier.fillMaxWidth().height(120.dp)) {
        fun y(level: Int) = size.height - level / 100f * size.height
        for (l in 0..100 step 25) {
            drawLine(grid, Offset(margin.toPx(), y(l)), Offset(size.width - end.toPx(), y(l)), 1.dp.toPx())
            if (l % 50 == 0) leftLabel("$l%", y(l))
        }
        // The line breaks while charging: there are no events then.
        val path = Path()
        var open = false
        events.forEach { e ->
            if (open) path.lineTo(x(e.t), y(e.level)) else path.moveTo(x(e.t), y(e.level))
            open = e.onBattery
        }
        drawPath(path, colors.power, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    val screenLabel = stringResource(R.string.drain_screen)
    val netLabel = stringResource(R.string.drain_net)
    Canvas(Modifier.fillMaxWidth().height(10.dp)) {
        leftLabel(screenLabel, size.height / 2)
        strip { if (it.screenOn) colors.screen else null }
    }
    Canvas(Modifier.fillMaxWidth().height(10.dp)) {
        leftLabel(netLabel, size.height / 2)
        strip {
            when (it.net) {
                NET_WIFI -> colors.wifi
                NET_MOBILE -> colors.mobile
                else -> null
            }
        }
    }
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        // The date only on the first label and when the day changes; a label that would touch the previous one is skipped.
        var right = Float.NEGATIVE_INFINITY
        var previous: Long? = null
        ChartScale.timeTicks(start, start + span, Timeline.axisStepMin(span, 5)).forEach { t ->
            val time = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(t))
            val text = if (Timeline.showDate(previous, t)) "${shortDate(t)}, $time" else time
            val layout = measurer.measure(text, label)
            val left = (x(t) - layout.size.width / 2f).coerceIn(margin.toPx(), (size.width - layout.size.width).coerceAtLeast(margin.toPx()))
            if (left >= right + 8.dp.toPx()) {
                drawText(layout, topLeft = Offset(left, 0f))
                right = left + layout.size.width
                previous = t
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            colors.screen to R.string.chart_screen_on,
            colors.wifi to R.string.drain_wifi,
            colors.mobile to R.string.drain_mobile,
        ).forEach { (color, text) ->
            Box(Modifier.width(16.dp).height(8.dp).background(color, RoundedCornerShape(4.dp)))
            Text(stringResource(text), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The apps that kept the mobile network on the longest; the time comes from the system statistics. */
private fun LazyListScope.radioCard(apps: List<AppRow>, onApp: (Int) -> Unit) {
    val top = Activity.topRadio(apps, { it.usage })
    if (top.isEmpty()) return
    item {
        val context = LocalContext.current
        Block {
            Title(R.string.drain_radio_top)
            top.forEach { row ->
                Row(
                    Modifier.fillMaxWidth().clickable { onApp(row.usage.uid) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val icon = row.icon
                    if (icon != null) Image(icon, null, Modifier.size(32.dp))
                    else Icon(painterResource(R.drawable.ic_apps), null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(1f)) {
                        Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            activityText(context, row.usage, AppSort.RADIO),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
