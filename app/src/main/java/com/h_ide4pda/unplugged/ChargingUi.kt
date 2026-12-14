package com.h_ide4pda.unplugged

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private const val HOT_C = 40.0

/** Replaces the summary while a cable is connected. Everything is drawn in theme colors. */
@Composable
fun ChargingScreen(model: MainViewModel, state: LazyListState, onStats: () -> Unit, onExpand: (Long) -> Unit) {
    val context = LocalContext.current
    // Live samples while the screen is open (the service samples too; duplicates are dropped by a 3 s gap).
    // Only while resumed: a plain effect keeps running with the screen off and defeats the 30 s interval.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                ChargeRecorder.sample(context)
                delay(5_000)
            }
        }
    }
    val log = ChargeStore.state.value.current
    Page(state) {
        if (log == null || log.samples.isEmpty()) {
            item { Block(primary = false) { Text(stringResource(R.string.charging_title)) } }
        } else {
            charging(model, log, onExpand)
        }
        item { StatsRow(onStats) }
    }
}

@Composable
private fun StatsRow(onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.stats_paused), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.stats_paused_sub),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun LazyListScope.charging(model: MainViewModel, log: ChargeLog, onExpand: (Long) -> Unit) {
    val samples = log.samples
    val last = samples.last()
    val limit = model.chargeLimit
    item {
        val context = LocalContext.current
        val capacity = capacityFor(context, model.data?.stats?.capacityMah)
        val watts = ChargeMath.smoothedW(samples)
        val ended = endText(context, log)
        val reached = ended != null || last.level >= limit
        val eta = if (reached) null else ChargeMath.eta(log, limit, capacity)
        CardTertiary {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${last.level}%", style = MaterialTheme.typography.displayLarge, modifier = Modifier.weight(1f))
                if (!reached) Text(
                    stringResource(R.string.val_w, num(watts)),
                    style = MaterialTheme.typography.displaySmall,
                )
            }
            Text(
                when {
                    reached -> ended ?: stringResource(R.string.charged_to, limit)
                    eta != null -> stringResource(R.string.charge_eta, eta.toInt().coerceAtLeast(1), limit)
                    else -> stringResource(R.string.charge_eta_unknown, limit)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            if (reached) idleText(context, samples)?.let { Text(it) }
            LimitBar(last.level, limit)
            Text(stringResource(R.string.connected_at, clock(context, log.connectedAt), log.startLevel))
            Glue.shownBreakMin(log.parts)?.let { Text(
                stringResource(R.string.break_min, it),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                softWrap = false,
            ) }
            Text(sourceText(Glue.sources(log.parts)))
        }
    }
    item {
        val capacity = capacityFor(LocalContext.current, model.data?.stats?.capacityMah)
        val speed = ChargeMath.speedPctPerMin(ChargeMath.window(Glue.currentSamples(log)), capacity)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(R.string.tile_current, stringResource(R.string.val_ma, num(if (log.limitAt != null) last.netMa else last.ma, 0)), Modifier.weight(1f).fillMaxHeight())
                Tile(R.string.tile_voltage, stringResource(R.string.val_v, num(last.volt, 2)), Modifier.weight(1f).fillMaxHeight())
            }
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(
                    R.string.tile_temp, stringResource(R.string.val_c, num(last.tempC)), Modifier.weight(1f).fillMaxHeight(),
                    hot = last.tempC > HOT_C,
                )
                Tile(
                    R.string.tile_speed,
                    speed?.let { stringResource(R.string.val_speed, num(it, 2)) } ?: "—",
                    Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    }
    item {
        val context = LocalContext.current
        val (gainPct, gainUah) = Glue.gain(log.parts)
        val (avg, peak) = ChargeMath.avgPeakW(samples)
        val estimate = ChargeMath.estimateCapacityMah(gainUah, gainPct)
        Block {
            Title(R.string.this_charge)
            Line(stringResource(R.string.elapsed), duration(context, last.t - log.connectedAt))
            Line(stringResource(R.string.gained), "+$gainPct% · +${num(gainUah / 1000.0, 0)} ${stringResource(R.string.unit_mah)}")
            Line(stringResource(R.string.avg_w), stringResource(R.string.val_w, num(avg)))
            Line(stringResource(R.string.peak_w), stringResource(R.string.val_w, num(peak)))
            Line(
                stringResource(R.string.cap_estimate),
                estimate?.let { stringResource(R.string.mah_value, num(it, 0)) } ?: stringResource(R.string.cap_need),
            )
        }
    }
    item {
        Block(padding = 14.dp) {
            CompactChart(log.chartData()) { onExpand(log.connectedAt) }
            Text(
                stringResource(R.string.chart_caption),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CardTertiary(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** Bar to 100% with a marker at the limit; filled up to the current level. */
@Composable
private fun LimitBar(level: Int, limit: Int) {
    val fill = MaterialTheme.colorScheme.tertiary
    val track = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.15f)
    val marker = MaterialTheme.colorScheme.onTertiaryContainer
    Canvas(Modifier.fillMaxWidth().height(14.dp)) {
        val h = size.height
        val bar = h * 0.6f
        val top = (h - bar) / 2
        val radius = androidx.compose.ui.geometry.CornerRadius(bar / 2)
        drawRoundRect(track, Offset(0f, top), Size(size.width, bar), radius)
        drawRoundRect(
            fill, Offset(0f, top),
            Size(size.width * level.coerceIn(0, 100) / 100f, bar), radius,
        )
        val x = size.width * limit.coerceIn(0, 100) / 100f
        drawLine(marker, Offset(x, 0f), Offset(x, h), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
    }
}

@Composable
private fun Tile(label: Int, value: String, modifier: Modifier, hot: Boolean = false) {
    Block(modifier, padding = 14.dp) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
        )
        Text(
            value,
            style = MaterialTheme.typography.titleLarge,
            color = if (hot) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
fun sourceText(sources: List<String>): String {
    // A single source keeps its full name; a chain uses the short ones.
    val chain = sources.size > 1
    return sources.map {
        stringResource(
            when (it) {
                "USB" -> if (chain) R.string.src_pc else R.string.src_usb
                "WIRELESS" -> R.string.src_wireless
                "DOCK" -> R.string.src_dock
                else -> R.string.src_ac
            },
        )
    }.joinToString(" → ")
}

/** The list on the Battery tab. */
fun LazyListScope.chargeHistory(history: List<ChargeRecord>, onOpen: (Long) -> Unit) {
    item { Title(R.string.charge_history) }
    if (history.isEmpty()) item { Text(stringResource(R.string.charge_history_empty)) }
    items(history, key = { it.startAt }) { r ->
        val context = LocalContext.current
        val source = sourceText(Glue.sources(r.segments))
        Block(Modifier.clickable { onOpen(r.startAt) }, padding = 14.dp) {
            Text(
                "${dateTime(r.startAt)} · ${r.startLevel}→${r.endLevel}% · ${duration(context, r.connectedMs)} · " +
                    "${stringResource(R.string.val_w, num(r.avgW, 0))} · $source",
            )
            EndLine(r)
        }
    }
}

/** "100% at 00:16 · finished 00:41 · top-up 25 min"; nothing when the limit was not reached. */
@Composable
private fun EndLine(r: ChargeRecord) {
    val context = LocalContext.current
    val at = r.limitAt ?: return
    val topping = ChargeEnd.toppingMin(at, r.fullAt)
    Text(
        listOfNotNull(
            stringResource(R.string.reached_at, r.reachedLevel ?: r.endLevel, clock(context, at)),
            r.fullAt?.let { stringResource(R.string.finished_at, clock(context, it)) },
            if (topping > 0) stringResource(R.string.topping_min, topping) else null,
        ).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
    )
}

fun dateTime(ms: Long): String {
    val locale = java.util.Locale.getDefault()
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMHm")
    return java.text.SimpleDateFormat(pattern, locale).format(java.util.Date(ms))
}

/** One finished charge: the totals and the same chart. */
fun LazyListScope.chargeDetail(r: ChargeRecord, onExpand: (Long) -> Unit) {
    item {
        val context = LocalContext.current
        Block {
            Title(R.string.charge_one)
            Text("${dateTime(r.startAt)} · ${r.startLevel}→${r.endLevel}% · ${sourceText(Glue.sources(r.segments))}")
            Glue.shownBreakMin(r.segments)?.let { Text(
                stringResource(R.string.break_min, it),
                style = MaterialTheme.typography.labelSmall,
            ) }
            EndLine(r)
            Line(stringResource(R.string.elapsed), duration(context, r.connectedMs))
            Line(stringResource(R.string.gained), "+${r.gainPercent}% · +${num(r.gainMah, 0)} ${stringResource(R.string.unit_mah)}")
            Line(stringResource(R.string.avg_w), stringResource(R.string.val_w, num(r.avgW)))
            Line(stringResource(R.string.peak_w), stringResource(R.string.val_w, num(r.peakW)))
            Line(stringResource(R.string.max_temp), stringResource(R.string.val_c, num(r.maxTempC)))
            Line(
                stringResource(R.string.cap_estimate),
                r.capacityMah?.let { stringResource(R.string.mah_value, num(it, 0)) } ?: stringResource(R.string.cap_need),
            )
        }
    }
    item {
        Block(padding = 14.dp) {
            CompactChart(r.chartData()) { onExpand(r.startAt) }
        }
    }
}
