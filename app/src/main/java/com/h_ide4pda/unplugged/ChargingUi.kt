package com.h_ide4pda.unplugged

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private const val HOT_C = 40.0

/** Replaces the summary while a cable is connected. Everything is drawn in theme colors. */
@Composable
fun ChargingScreen(model: MainViewModel, state: LazyListState, onStats: () -> Unit) {
    val context = LocalContext.current
    // Live samples while the screen is open (the service samples too; duplicates are dropped by a 3 s gap).
    LaunchedEffect(Unit) {
        while (true) {
            ChargeRecorder.sample(context)
            delay(5_000)
        }
    }
    val log = ChargeStore.state.value.current
    Page(state) {
        if (log == null || log.samples.isEmpty()) {
            item { Block(primary = false) { Text(stringResource(R.string.charging_title)) } }
        } else {
            charging(model, log, onStats)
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

private fun LazyListScope.charging(model: MainViewModel, log: ChargeLog, onStats: () -> Unit) {
    val samples = log.samples
    val last = samples.last()
    val limit = model.chargeLimit
    item {
        val context = LocalContext.current
        val capacity = capacityFor(context, model.data?.stats?.capacityMah)
        val watts = ChargeMath.powerW(last.ma, last.volt)
        val reached = last.level >= limit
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
                    reached -> stringResource(R.string.charged_to, limit)
                    eta != null -> stringResource(R.string.charge_eta, eta.toInt().coerceAtLeast(1), limit)
                    else -> stringResource(R.string.charge_eta_unknown, limit)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            LimitBar(last.level, limit)
            Text(
                stringResource(R.string.connected_at, clock(context, log.connectedAt), log.startLevel),
            )
            Text(
                stringResource(
                    when (log.source) {
                        "USB" -> R.string.src_usb
                        "WIRELESS" -> R.string.src_wireless
                        "DOCK" -> R.string.src_dock
                        else -> R.string.src_ac
                    },
                ),
            )
        }
    }
    item {
        val capacity = capacityFor(LocalContext.current, model.data?.stats?.capacityMah)
        val speed = ChargeMath.speedPctPerMin(ChargeMath.window(samples), capacity)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(R.string.tile_current, stringResource(R.string.val_ma, num(last.ma, 0)), Modifier.weight(1f).fillMaxHeight())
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
        val gainPct = last.level - log.startLevel
        val gainUah = if (log.startCounterUah > 0 && last.counterUah > 0) last.counterUah - log.startCounterUah else 0L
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
        val capacity = capacityFor(LocalContext.current, model.data?.stats?.capacityMah)
        Block {
            Title(R.string.chart_title)
            PowerChart(log, limit, ChargeMath.eta(log, limit, capacity))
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
        drawRoundRect(track, Offset(0f, top), androidx.compose.ui.geometry.Size(size.width, bar), radius)
        drawRoundRect(
            fill, Offset(0f, top),
            androidx.compose.ui.geometry.Size(size.width * level.coerceIn(0, 100) / 100f, bar), radius,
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
            maxLines = 1,
        )
        Text(
            value,
            style = MaterialTheme.typography.titleLarge,
            color = if (hot) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/**
 * Power over time (primary), temperature on a second scale (tertiary), and a dashed
 * continuation at the current power until the forecast reaches the limit.
 */
@Composable
private fun PowerChart(log: ChargeLog, limit: Int, etaMin: Double?) {
    val samples = log.samples
    val power = MaterialTheme.colorScheme.primary
    val temp = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val forecast = MaterialTheme.colorScheme.outline
    val startT = samples.first().t
    val endT = samples.last().t
    val futureMs = if (etaMin != null && samples.last().level < limit) (etaMin * 60_000).toLong() else 0L
    val span = (endT - startT + futureMs).coerceAtLeast(60_000L).toFloat()
    val watts = samples.map { ChargeMath.powerW(it.ma, it.volt).toFloat() }
    val maxW = (watts.maxOrNull() ?: 1f).coerceAtLeast(1f) * 1.15f
    val temps = samples.map { it.tempC.toFloat() }
    val minT = (temps.minOrNull() ?: 20f) - 2f
    val maxT = (temps.maxOrNull() ?: 40f).coerceAtLeast(minT + 5f) + 2f
    Canvas(Modifier.fillMaxWidth().height(160.dp)) {
        val w = size.width
        val h = size.height
        fun x(t: Long) = (t - startT) / span * w
        for (i in 0..3) {
            val y = h * i / 3f
            drawLine(grid, Offset(0f, y), Offset(w, y), strokeWidth = 1.dp.toPx())
        }
        fun line(points: List<Offset>, color: Color, dashed: Boolean = false) {
            if (points.size < 2) return
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(points.first().x, points.first().y)
                points.drop(1).forEach { lineTo(it.x, it.y) }
            }
            drawPath(
                path, color,
                style = Stroke(
                    width = 2.dp.toPx(), cap = StrokeCap.Round,
                    pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 10f)) else null,
                ),
            )
        }
        line(samples.mapIndexed { i, s -> Offset(x(s.t), h - watts[i] / maxW * h) }, power)
        line(samples.mapIndexed { i, s -> Offset(x(s.t), h - (temps[i] - minT) / (maxT - minT) * h) }, temp)
        if (futureMs > 0) {
            val y = h - watts.last() / maxW * h
            line(listOf(Offset(x(endT), y), Offset(w, y)), forecast, dashed = true)
        }
    }
}
