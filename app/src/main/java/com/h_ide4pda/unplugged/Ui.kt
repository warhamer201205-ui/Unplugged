@file:OptIn(ExperimentalMaterial3Api::class)

package com.h_ide4pda.unplugged

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch

private enum class Tab(val title: Int, val icon: Int) {
    SUMMARY(R.string.nav_summary, R.drawable.ic_summary),
    APPS(R.string.nav_apps, R.drawable.ic_apps),
    BATTERY(R.string.nav_battery, R.drawable.ic_battery),
}

private enum class Part(val title: Int) { TOTAL(R.string.total), ON(R.string.tab_on), OFF(R.string.tab_off) }

private fun AppUsage.value(part: Part) = when (part) {
    Part.TOTAL -> totalMah
    Part.ON -> onMah
    Part.OFF -> offMah
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText("Unplugged", text))
}

@Composable
fun AppRoot(model: MainViewModel) {
    var tab by rememberSaveable { mutableStateOf(Tab.SUMMARY) }
    var detail by rememberSaveable { mutableStateOf<Int?>(null) }
    var charge by rememberSaveable { mutableStateOf<Long?>(null) }
    var expanded by rememberSaveable { mutableStateOf<Long?>(null) }
    val chargeList = remember(charge) { LazyListState() }
    val historyContext = LocalContext.current
    LaunchedEffect(Unit) { ChargeHistoryStore.get(historyContext) }
    val openCharge = ChargeHistoryStore.state.value.firstOrNull { it.startAt == charge }
    var showAccess by rememberSaveable { mutableStateOf(!model.access) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showDrain by rememberSaveable { mutableStateOf(false) }
    var part by rememberSaveable { mutableStateOf(Part.TOTAL) }
    var sort by rememberSaveable { mutableStateOf(AppSort.USAGE) }
    var showStats by rememberSaveable { mutableStateOf(false) }
    val charging = model.battery.charging
    LaunchedEffect(charging) { if (!charging) showStats = false }
    val chargingScreen = charging && tab == Tab.SUMMARY && !showStats
    val appContext = LocalContext.current
    DisposableEffect(Unit) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) = model.pollBattery()
        }
        appContext.registerReceiver(receiver, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        onDispose { appContext.unregisterReceiver(receiver) }
    }
    val summaryList = rememberLazyListState()
    val appsList = rememberLazyListState()
    val batteryList = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LifecycleResumeEffect(Unit) {
        model.refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(model.access) { if (!model.access) showAccess = true }
    // Also refresh when the screen changes.
    LaunchedEffect(tab) { model.refresh() }

    // The full screen chart follows its charge: running, just unplugged, or from the history.
    expanded?.let { id ->
        val stored = ChargeStore.state.value
        val chart = stored.current?.takeIf { it.connectedAt == id }?.chartData()
            ?: ChargeHistoryStore.state.value.firstOrNull { it.startAt == id }?.chartData()
            ?: stored.paused?.takeIf { it.connectedAt == id }?.chartData()
        if (chart != null) {
            ExpandedChart(chart) { expanded = null }
            return
        }
        expanded = null
    }

    if (showAccess || !model.access) {
        BackHandler(enabled = model.access) { showAccess = false }
        Scaffold { padding ->
            AccessScreen(model, Modifier.padding(padding)) {
                showAccess = false
                model.refresh()
            }
        }
        return
    }

    if (showSettings) {
        BackHandler { showSettings = false }
        SettingsScreen(model, onBack = { showSettings = false }, onAccess = {
            showSettings = false
            showAccess = true
        })
        return
    }

    if (showDrain) {
        BackHandler { showDrain = false }
        DrainScreen(model, onApp = { showDrain = false; tab = Tab.APPS; detail = it }) { showDrain = false }
        return
    }

    val unallocatedName = stringResource(R.string.unallocated)
    val attributed = remember(model.data, model.unit) {
        model.data?.let { Calc.attribute(it.stats, model.unit) }
    }
    val attributedRows = remember(model.data, attributed) {
        val data = model.data ?: return@remember emptyList()
        val map = attributed?.apps?.associateBy { it.uid }.orEmpty()
        data.apps.map { row -> map[row.usage.uid]?.let { row.copy(usage = it) } ?: row }
    }
    fun unallocatedRow(stats: Stats) =
        AppRow(attributed?.unallocated ?: Calc.unallocated(stats, model.unit), unallocatedName, null, null)
    val selected = model.data?.let { data ->
        if (detail == UNALLOCATED_UID) unallocatedRow(data.stats)
        else attributedRows.firstOrNull { it.usage.uid == detail }
    }
    val inCharge = tab == Tab.BATTERY && openCharge != null
    BackHandler(enabled = selected != null || tab != Tab.SUMMARY || (charging && showStats)) {
        if (selected != null) detail = null else if (inCharge) charge = null else if (tab != Tab.SUMMARY) tab = Tab.SUMMARY else showStats = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(selected?.name ?: stringResource(if (chargingScreen) R.string.charging_title else tab.title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    if (selected != null || inCharge) IconButton(onClick = { if (selected != null) detail = null else charge = null }) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                },
                actions = {
                    if (selected == null && tab == Tab.SUMMARY) {
                        IconButton(onClick = { showSettings = true }) {
                            Icon(Icons.Outlined.Settings, stringResource(R.string.settings_title))
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach {
                    NavigationBarItem(
                        selected = tab == it,
                        onClick = {
                            if (tab != it) {
                                tab = it
                                detail = null
                                charge = null
                            } else if (selected != null) {
                                detail = null
                            } else if (it == Tab.BATTERY && charge != null) {
                                charge = null
                            } else if (it == Tab.SUMMARY && charging && showStats) {
                                showStats = false
                            } else {
                                val list = when (it) {
                                    Tab.SUMMARY -> summaryList
                                    Tab.APPS -> appsList
                                    Tab.BATTERY -> batteryList
                                }
                                scope.launch { list.animateScrollToItem(0) }
                            }
                        },
                        icon = { Icon(painterResource(it.icon), null) },
                        label = { Text(stringResource(it.title)) },
                    )
                }
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = model.loading,
            onRefresh = model::refresh,
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            val data = model.data
            when {
                selected != null && data != null && selected.usage.uid == SYSTEM_UID ->
                    Page { systemDetail(data.stats, selected.usage) }
                selected != null && data != null -> Page { detail(model, data.stats, selected) }
                inCharge -> Page(chargeList) { chargeDetail(openCharge!!) { expanded = it } }
                tab == Tab.BATTERY -> Page(batteryList) {
                    errorCard(model)
                    battery(model)
                    chargeHistory(ChargeHistoryStore.state.value) { charge = it }
                }
                chargingScreen -> ChargingScreen(model, summaryList, { showStats = true }) { expanded = it }
                data == null -> Page { errorCard(model) }
                tab == Tab.SUMMARY -> Page(summaryList) {
                    errorCard(model)
                    summary(model, data, attributedRows, onAll = { tab = Tab.APPS }, onApp = { detail = it }, onDrain = { showDrain = true })
                }
                else -> Page(appsList) {
                    errorCard(model)
                    apps(model, data, attributedRows, unallocatedRow(data.stats), part, { part = it }, sort, { sort = it }, { detail = it })
                }
            }
        }
    }
}

@Composable
internal fun Page(state: LazyListState = rememberLazyListState(), content: LazyListScope.() -> Unit) {
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
internal fun Block(
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    padding: Dp = 20.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(if (primary) 28.dp else 20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (primary) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(Modifier.padding(padding), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun Title(id: Int) = Text(stringResource(id), style = MaterialTheme.typography.titleMedium)

@Composable
internal fun Line(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f))
        Text(value, Modifier.weight(1f), textAlign = TextAlign.End)
    }
}

@Composable
internal fun Bar(fraction: Double, height: Int = 4) {
    Box(
        Modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(
            Modifier.fillMaxWidth(fraction.toFloat().coerceIn(0f, 1f)).fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
private fun AccessScreen(model: MainViewModel, modifier: Modifier, onOpen: () -> Unit) {
    val context = LocalContext.current
    val commands = PERMISSIONS.map { "pm grant ${context.packageName} $it" }
    val adbCommands = commands.map { "adb shell $it" }
    Box(modifier) {
        Page {
            item {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        painterResource(R.drawable.ic_plug), null, Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.access_title),
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.access_text), textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.access_required),
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                val ok = model.access
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = if (ok) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.errorContainer,
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(if (ok) R.string.access_granted else R.string.access_denied),
                            Modifier.weight(1f),
                        )
                        Button(onClick = { if (ok) onOpen() else model.checkAccess() }) {
                            Text(stringResource(if (ok) R.string.open else R.string.check))
                        }
                    }
                }
            }
            item { CommandCard(R.string.shizuku_title, R.string.shizuku_text, commands) }
            item { CommandCard(R.string.adb_title, R.string.adb_text, adbCommands) }
            item { Text(stringResource(R.string.access_footer), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun CommandCard(title: Int, text: Int, commands: List<String>) {
    val context = LocalContext.current
    Block {
        Title(title)
        Text(stringResource(text))
        commands.forEach { command ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    command,
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
                IconButton(onClick = { copy(context, command) }) {
                    Icon(painterResource(R.drawable.ic_copy), stringResource(R.string.copy))
                }
            }
        }
    }
}

private fun LazyListScope.errorCard(model: MainViewModel) {
    val error = model.error ?: return
    item {
        val context = LocalContext.current
        Block {
            Title(R.string.error_title)
            Text(error.message.orEmpty().take(200))
            Button(onClick = {
                val report = listOf(error.message.orEmpty()) + error.output.lineSequence().take(200)
                copy(context, report.joinToString("\n"))
            }) { Text(stringResource(R.string.copy_report)) }
        }
    }
}

private fun LazyListScope.summary(
    model: MainViewModel, data: Data, attributedRows: List<AppRow>,
    onAll: () -> Unit, onApp: (Int) -> Unit, onDrain: () -> Unit,
) {
    val stats = data.stats
    val level = model.battery.level
    item {
        val context = LocalContext.current
        var ask by remember { mutableStateOf(false) }
        val (sinceMs, spent) = Calc.sinceUnplug(stats, level, model.battery.charging, System.currentTimeMillis())
        Block(primary = true) {
            Title(R.string.since_unplug)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$level%", style = MaterialTheme.typography.displayLarge, modifier = Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    Text(duration(context, sinceMs), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.used, Calc.spentText(spent, stats.dischargeMah), num(stats.dischargeMah, 0)))
                }
            }
            Bar(level / 100.0, 10)
            Text(
                stringResource(
                    R.string.removed_at,
                    startTime(context, stats.startClock),
                    stats.startLevel ?: Calc.startLevel(level, stats.amountUpper),
                ),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = { ask = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                ) { Text(stringResource(R.string.restart)) }
            }
            if (ask) RestartDialog(model) { ask = false }
        }
    }
    item {
        val capacity = stats.capacityMah ?: model.ratedMah.takeIf { it > 0 }?.toDouble()
        Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ScreenCard(
                R.string.screen_on, R.drawable.ic_smartphone, stats.screenOnMs, stats.amountScreenOn, stats.screenOnDischargeMah, capacity,
                Modifier.weight(1f).fillMaxHeight(),
            )
            ScreenCard(
                R.string.screen_off, R.drawable.ic_dark_mode, stats.screenOffMs, stats.amountScreenOff, stats.screenOffDischargeMah, capacity,
                Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
    item {
        val context = LocalContext.current
        val capacity = stats.capacityMah ?: model.ratedMah.takeIf { it > 0 }?.toDouble()
        Block {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.tertiaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_schedule), null, Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Title(R.string.forecast_title)
                    Forecast(Calc.forecastHours(level, stats, capacity), R.string.forecast, R.string.forecast_sub)
                    HorizontalDivider()
                    Forecast(Calc.overallHours(level, stats, capacity), R.string.forecast_all, R.string.forecast_all_sub)
                }
            }
        }
    }
    item {
        Block(Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onDrain)) {
            Title(R.string.drain_title)
            Text(stringResource(R.string.drain_entry_sub), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    item {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Title(R.string.top_apps) }
            TextButton(onClick = onAll) { Text(stringResource(R.string.all)) }
        }
    }
    items(attributedRows.sortedByDescending { it.usage.totalMah }.take(3), key = { it.usage.uid }) {
        AppItem(it, it.usage.totalMah, null, model.unit, stats) { onApp(it.usage.uid) }
    }
}

@Composable
private fun Forecast(hours: Double?, value: Int, caption: Int) {
    val context = LocalContext.current
    Column {
        Text(
            if (hours == null) stringResource(R.string.not_enough)
            else stringResource(value, duration(context, (hours * 3_600_000).toLong())),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(stringResource(caption), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ScreenCard(
    title: Int, icon: Int, ms: Long, percent: Int, mah: Double, capacityMah: Double?, modifier: Modifier,
) {
    val context = LocalContext.current
    val rate = Calc.rate(percent, mah, ms)
    val perHour = Calc.perHour(mah, percent.toDouble(), ms, capacityMah)
    Block(modifier, padding = 14.dp) {
        // Icon above the label: the label keeps the theme style and stays on one line.
        Icon(painterResource(icon), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
        )
        Text(duration(context, ms), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.pct_mah, Calc.spentText(percent, mah), num(mah, 0)))
        if (rate != null && perHour != null) Text(
            stringResource(R.string.rate, Calc.rateText(perHour), num(rate.milliAmps, 0)),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun amount(mah: Double, unit: Units, stats: Stats): String {
    val value = Calc.convert(mah, unit, stats)
    return if (unit == Units.MAH) stringResource(R.string.mah_value, small(value)) else "${pct(value)}%"
}

private fun formatAmount(context: Context, mah: Double, unit: Units, stats: Stats): String {
    val value = Calc.convert(mah, unit, stats)
    return if (unit == Units.MAH) context.getString(R.string.mah_value, small(value)) else "${pct(value)}%"
}

@Composable
private fun AppIcon(row: AppRow) {
    val icon = row.icon
    if (icon != null) Image(icon, null, Modifier.size(40.dp))
    else Icon(
        painterResource(if (row.usage.uid == UNALLOCATED_UID) R.drawable.ic_battery else R.drawable.ic_apps), null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun AppItem(
    row: AppRow, mah: Double, fraction: Double?, unit: Units, stats: Stats,
    valueText: String? = null, sub: String? = null, onClick: () -> Unit,
) {
    val context = LocalContext.current
    val unallocatedBreakdown = if (row.usage.uid == UNALLOCATED_UID) {
        row.usage.components.entries
            .filter { it.value > 0 }
            .sortedByDescending { it.value }
            .take(3)
            .joinToString(" · ") { (k, v) ->
                val label = COMPONENT_NAMES[k]?.let { context.getString(it) } ?: k
                "$label ${formatAmount(context, v, unit, stats)}"
            }
            .ifEmpty { stringResource(R.string.unallocated_sub) }
    } else null

    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppIcon(row)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(valueText ?: amount(mah, unit, stats))
            }
            if (fraction != null) Bar(fraction)
            Text(
                if (sub != null) sub
                else if (unallocatedBreakdown != null) unallocatedBreakdown
                else if (row.usage.noSplit) stringResource(R.string.no_split)
                else stringResource(
                    R.string.on_off,
                    amount(row.usage.onMah, unit, stats),
                    amount(row.usage.offMah, unit, stats),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private val SORT_NAMES = mapOf(
    AppSort.USAGE to R.string.sort_usage, AppSort.RADIO to R.string.sort_radio,
    AppSort.WAKE to R.string.sort_wake, AppSort.BLUETOOTH to R.string.sort_bt,
)

/** "1 h 15 min · 242 times" for the sort the list is in. */
internal fun activityText(context: Context, app: AppUsage, sort: AppSort): String = when (sort) {
    AppSort.RADIO -> listOfNotNull(
        shortDuration(context, app.radioMs ?: 0),
        app.radioCount?.takeIf { it > 0 }?.let { timesText(context, it) },
    ).joinToString(" · ")
    AppSort.WAKE -> shortDuration(context, app.wakelockMs ?: 0)
    AppSort.BLUETOOTH -> btText(context, app) ?: ""
    AppSort.USAGE -> ""
}

internal fun timesText(context: Context, n: Long): String =
    context.resources.getQuantityString(R.plurals.act_times, n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), n.toInt())

internal fun btText(context: Context, app: AppUsage): String? {
    val total = app.btScanMs?.takeIf { it > 0 } ?: return null
    val bg = app.btScanBgMs?.takeIf { it > 0 } ?: return shortDuration(context, total)
    return context.getString(R.string.act_bt_value, shortDuration(context, total), shortDuration(context, bg))
}

private fun LazyListScope.apps(
    model: MainViewModel,
    data: Data,
    attributedRows: List<AppRow>,
    unallocated: AppRow,
    part: Part,
    onPart: (Part) -> Unit,
    sort: AppSort,
    onSort: (AppSort) -> Unit,
    onApp: (Int) -> Unit,
) {
    val stats = data.stats
    item {
        val context = LocalContext.current
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                when (model.unit) {
                    Units.MAH -> stringResource(
                        R.string.apps_since, startTime(context, stats.startClock), num(stats.dischargeMah, 0),
                    )
                    Units.CHARGE -> stringResource(
                        R.string.apps_since_pct,
                        Calc.spentText(
                            Calc.sinceUnplug(stats, model.battery.level, model.battery.charging, System.currentTimeMillis()).second,
                            stats.dischargeMah,
                        ),
                    )
                    Units.SHARE -> stringResource(R.string.apps_since_share)
                },
            )
            if (sort == AppSort.USAGE) {
                Segments(Part.entries.map { it.title }, part.ordinal, Modifier.fillMaxWidth()) { onPart(Part.entries[it]) }
                Segments(
                    listOf(R.string.unit_mah, R.string.unit_charge, R.string.unit_share),
                    model.unit.ordinal, Modifier.fillMaxWidth(),
                ) { model.chooseUnit(Units.entries[it]) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppSort.entries.forEach {
                    FilterChip(
                        selected = sort == it,
                        onClick = { onSort(it) },
                        label = { Text(stringResource(SORT_NAMES.getValue(it)), maxLines = 1) },
                    )
                }
            }
        }
    }
    if (sort != AppSort.USAGE) {
        val rows = Activity.sorted(data.apps, sort) { it.usage }
        if (rows.isEmpty()) item { Text(stringResource(R.string.sort_empty)) }
        val top = rows.firstOrNull()?.let { Activity.value(it.usage, sort) } ?: 0L
        items(rows, key = { it.usage.uid }) {
            val ms = Activity.value(it.usage, sort)
            val text = activityText(LocalContext.current, it.usage, sort)
            AppItem(it, 0.0, if (top > 0) ms.toDouble() / top else 0.0, model.unit, stats, valueText = "", sub = text) {
                onApp(it.usage.uid)
            }
        }
        return
    }
    val sorted = (attributedRows + unallocated).filter { it.usage.value(part) > 0 }
        .sortedByDescending { it.usage.value(part) }
    val max = sorted.firstOrNull()?.usage?.value(part) ?: 0.0
    items(sorted, key = { it.usage.uid }) {
        val value = it.usage.value(part)
        AppItem(it, value, if (max > 0) value / max else 0.0, model.unit, stats) { onApp(it.usage.uid) }
    }
}

@Composable
private fun Segments(labels: List<Int>, selected: Int, modifier: Modifier, onSelect: (Int) -> Unit) {
    // The buttons share the given width; a label that does not fit goes to a second line.
    SingleChoiceSegmentedButtonRow(modifier.height(IntrinsicSize.Min)) {
        labels.forEachIndexed { i, label ->
            SegmentedButton(
                selected = i == selected,
                onClick = { onSelect(i) },
                shape = SegmentedButtonDefaults.itemShape(i, labels.size),
                icon = {},
                modifier = Modifier.fillMaxHeight(),
            ) { Text(stringResource(label), maxLines = 2, textAlign = TextAlign.Center) }
        }
    }
}

private val COMPONENT_NAMES = mapOf(
    "screen" to R.string.c_screen, "cpu" to R.string.c_cpu, "audio" to R.string.c_audio,
    "video" to R.string.c_video, "camera" to R.string.c_camera, "gnss" to R.string.c_gnss,
    "sensors" to R.string.c_sensors, "wakelock" to R.string.c_wakelock,
    "flashlight" to R.string.c_flashlight, "wifi" to R.string.c_wifi,
    "bluetooth" to R.string.c_bluetooth, "mobile_radio" to R.string.c_mobile,
    Calc.UNEXPLAINED to R.string.c_unexplained,
)

/** The system "App info" screen: permissions, notifications, stop, uninstall. */
private fun openAppInfo(context: Context, pkg: String) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: Exception) {
        Toast.makeText(context, R.string.app_info_failed, Toast.LENGTH_SHORT).show()
    }
}

private fun LazyListScope.detail(model: MainViewModel, stats: Stats, row: AppRow) {
    val app = row.usage
    item {
        val context = LocalContext.current
        val pkg = row.packageName?.takeIf { row.canOpen }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .then(if (pkg != null) Modifier.clickable { openAppInfo(context, pkg) } else Modifier)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppIcon(row)
            Column(Modifier.weight(1f)) {
                row.packageName?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (pkg != null) Icon(
                painterResource(R.drawable.ic_open_in_new), stringResource(R.string.app_info_open), Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    item {
        val context = LocalContext.current
        Block(primary = true) {
            Text(stringResource(R.string.mah_value, small(app.totalMah)), style = MaterialTheme.typography.displaySmall)
            Text(
                stringResource(
                    R.string.detail_summary,
                    small(Calc.convert(app.totalMah, Units.CHARGE, stats)),
                    small(Calc.convert(app.totalMah, Units.SHARE, stats)),
                    startTime(context, stats.startClock),
                ),
            )
            if (app.noSplit) {
                if (app.onMah > 0) Text("${stringResource(R.string.tab_on)}: ${amount(app.onMah, model.unit, stats)}")
                Text(stringResource(R.string.no_split))
            } else {
                val sum = app.onMah + app.offMah
                Row(
                    Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    if (app.onMah > 0) Box(
                        Modifier.weight((app.onMah / sum).toFloat()).fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    if (app.offMah > 0) Box(
                        Modifier.weight((app.offMah / sum).toFloat()).fillMaxHeight()
                            .background(MaterialTheme.colorScheme.tertiary),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${stringResource(R.string.tab_on)}: ${amount(app.onMah, model.unit, stats)}",
                        Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        "${stringResource(R.string.tab_off)}: ${amount(app.offMah, model.unit, stats)}",
                        Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.tertiary,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
    }
    val (big, rest) = app.components.entries.filter { it.value > 0 }.partition { it.value >= 0.1 }
    val parts = big.sortedByDescending { it.value }.map { it.key to it.value } +
        listOfNotNull(rest.sumOf { it.value }.takeIf { it > 0 }?.let { "" to it })
    if (parts.isNotEmpty()) item {
        Block {
            Title(R.string.made_of)
            val max = parts.maxOf { it.second }
            parts.forEach { (key, value) ->
                val name = if (key.isEmpty()) stringResource(R.string.c_other)
                else COMPONENT_NAMES[key]?.let { stringResource(it) } ?: key
                Line(name, stringResource(R.string.mah_value, small(value)))
                Bar(value / max)
            }
        }
    }
    item {
        val context = LocalContext.current
        fun time(ms: Long?) = ms?.takeIf { it > 0 }?.let { shortDuration(context, it) }
        fun traffic(rx: Long?, tx: Long?) =
            if ((rx ?: 0) + (tx ?: 0) > 0) "${bytes(context, rx ?: 0)} ↓ · ${bytes(context, tx ?: 0)} ↑" else null
        val radio = listOfNotNull(time(app.radioMs), app.radioCount?.takeIf { it > 0 }?.let { timesText(context, it) })
            .takeIf { it.isNotEmpty() }?.joinToString(" · ")
        val gps = time(app.gpsMs)
        val alarms = app.alarmWakeups?.takeIf { it > 0 }?.let { timesText(context, it) }
        val newLines = listOf(
            R.string.act_radio to radio,
            R.string.act_wake to time(app.wakelockMs),
            R.string.act_bt to btText(context, app),
            R.string.act_gps to gps,
            R.string.act_alarms to alarms,
        ).filter { it.second != null }
        val lines = listOf(
            R.string.a_fg to time(app.fgMs),
            R.string.a_fgs to time(app.fgsMs),
            R.string.a_bg to time(app.bgMs),
            R.string.a_wakeups to app.wakeups?.takeIf { it > 0 }?.toString(),
            R.string.a_mobile_data to traffic(app.mobileRx, app.mobileTx),
            R.string.a_wifi to traffic(app.wifiRx, app.wifiTx),
        ).filter { it.second != null }
        if (lines.isNotEmpty() || newLines.isNotEmpty()) Block {
            Title(R.string.activity)
            newLines.forEach { (label, value) ->
                Line(stringResource(label), value.orEmpty())
                if (label == R.string.act_wake) Activity.topWakelocks(app).forEach { (name, ms) ->
                    Text(
                        "$name · ${shortDuration(context, ms)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            lines.forEach { (label, value) -> Line(stringResource(label), value.orEmpty()) }
            if (newLines.isNotEmpty()) Text(
                stringResource(R.string.act_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "1000 · android.uid.system"; the number alone when the system has no name for it. */
private fun uidName(context: Context, uid: Int): String =
    context.packageManager.getNameForUid(uid)?.substringBefore(':')?.let { "$uid · $it" } ?: uid.toString()

/** "System processes": the merged UIDs, the drain by kind and the processes by CPU time. */
private fun LazyListScope.systemDetail(stats: Stats, app: AppUsage) {
    item {
        val context = LocalContext.current
        Block(primary = true) {
            Text(stringResource(R.string.mah_value, small(app.totalMah)), style = MaterialTheme.typography.displaySmall)
            Title(R.string.sys_uids_title)
            Text(stringResource(R.string.sys_uids_hint), style = MaterialTheme.typography.bodySmall)
            val (shown, rest) = stats.systemUids.entries.sortedByDescending { it.value }.partition { it.value >= 0.1 }
            shown.forEach { (uid, mah) -> Line(uidName(context, uid), stringResource(R.string.mah_value, small(mah))) }
            if (rest.isNotEmpty()) Line(
                stringResource(R.string.sys_uids_rest, rest.size),
                stringResource(R.string.mah_value, small(rest.sumOf { it.value })),
            )
        }
    }
    val kinds = app.components.entries.filter { it.value > 0 }.sortedByDescending { it.value }
    if (kinds.isNotEmpty()) item {
        Block {
            Title(R.string.sys_components)
            val total = kinds.sumOf { it.value }
            val max = kinds.first().value
            kinds.forEach { (key, value) ->
                Line(
                    COMPONENT_NAMES[key]?.let { stringResource(it) } ?: key,
                    stringResource(R.string.sys_comp_value, small(value), pct(value / total * 100, 0)),
                )
                if (!app.noSplit) Text(
                    stringResource(R.string.sys_on_off, small(app.componentsOn[key] ?: 0.0), small(app.componentsOff[key] ?: 0.0)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Bar(value / max)
            }
        }
    }
    item {
        val context = LocalContext.current
        Block {
            Title(R.string.sys_procs)
            val rows = SystemProcs.top(stats)
            if (rows.isEmpty()) Text(stringResource(R.string.sys_procs_none))
            rows.forEach { r ->
                Column {
                    Text(r.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(
                            duration(context, r.cpuMs).takeIf { r.cpuMs >= 60_000 } ?: stringResource(R.string.sys_seconds, (r.cpuMs / 1000).toInt()),
                            r.mah?.let { stringResource(R.string.sys_proc_mah, small(it)) },
                            "UID ${r.uid}",
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (rows.isNotEmpty()) Text(stringResource(R.string.sys_procs_note), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Values of BatteryManager.BATTERY_HEALTH_*. */
private fun healthName(health: Int) = when (health) {
    2 -> R.string.h_good
    3 -> R.string.h_overheat
    4 -> R.string.h_dead
    5 -> R.string.h_overvoltage
    6 -> R.string.h_failure
    7 -> R.string.h_cold
    else -> R.string.h_unknown
}

private fun LazyListScope.battery(model: MainViewModel) {
    val history = model.history
    item {
        var edit by remember { mutableStateOf(false) }
        Block {
            Title(R.string.capacity)
            val chargeAverage = ChargeMath.averageCapacity(ChargeStore.state.value.estimates)
            val capacity = chargeAverage?.first ?: history.capacity()
            Text(
                if (capacity == null) stringResource(R.string.collecting)
                else if (chargeAverage != null) stringResource(R.string.cap_average, num(capacity, 0))
                else stringResource(R.string.mah_value, num(capacity, 0)),
                style = MaterialTheme.typography.displaySmall,
            )
            if (chargeAverage != null) {
                Text(pluralStringResource(R.plurals.cap_by_charges, chargeAverage.second, chargeAverage.second))
            } else if (capacity == null) {
                val done = history.estimates().size.coerceAtMost(3)
                Text(stringResource(R.string.estimate_hint))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(3) { i -> Box(Modifier.weight(1f)) { Bar(if (i < done) 1.0 else 0.0, 8) } }
                }
                Text(stringResource(R.string.progress, done))
                val context = LocalContext.current
                val start = history.currentStart()?.let { clock(context, it) } ?: "—"
                Text(stringResource(R.string.current_drop, start, history.currentDrop()))
            }
            HorizontalDivider()
            Line(
                stringResource(R.string.rated),
                if (model.ratedMah > 0) stringResource(R.string.mah_value, num(model.ratedMah.toDouble(), 0))
                else stringResource(R.string.set_value),
                Modifier.clickable { edit = true },
            )
            Line(
                stringResource(R.string.firmware),
                model.data?.stats?.capacityMah?.let { stringResource(R.string.mah_value, num(it, 0)) } ?: "—",
            )
            Line(stringResource(R.string.health), stringResource(healthName(model.battery.health)))
        }
        if (edit) {
            var text by remember { mutableStateOf(if (model.ratedMah > 0) model.ratedMah.toString() else "") }
            AlertDialog(
                onDismissRequest = { edit = false },
                title = { Text(stringResource(R.string.rated)) },
                text = {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { value -> text = value.filter { it.isDigit() }.take(6) },
                        suffix = { Text(stringResource(R.string.unit_mah)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        model.saveRated(text.toIntOrNull() ?: 0)
                        edit = false
                    }) { Text(stringResource(R.string.ok)) }
                },
                dismissButton = { TextButton(onClick = { edit = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
    item {
        Block {
            Title(R.string.cycles)
            val system = model.battery.cycles
            if (system == null) {
                Text(stringResource(R.string.system_cycles_na))
            } else {
                Text(num(system.toDouble(), 0), style = MaterialTheme.typography.displaySmall)
                Text(stringResource(R.string.system_cycles_sub))
            }
        }
    }
}

@Composable
private fun SettingsScreen(model: MainViewModel, onBack: () -> Unit, onAccess: () -> Unit) {
    val labels = mapOf(
        StatusIcon.STATIC to R.string.st_static,
        StatusIcon.SCREEN_TIME to R.string.st_screen,
        StatusIcon.REMAINING to R.string.st_remaining,
        StatusIcon.CURRENT to R.string.st_current,
        StatusIcon.POWER to R.string.st_power,
    )
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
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
                    Block {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.settings_notification), Modifier.weight(1f))
                            Switch(checked = model.notifyEnabled, onCheckedChange = model::setNotify)
                        }
                    }
                }
                item {
                    Block {
                        Title(R.string.settings_icon)
                        StatusIcon.entries.forEach { option ->
                            Row(
                                Modifier.fillMaxWidth().clickable { model.chooseStatusIcon(option) }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(selected = model.statusIcon == option, onClick = null)
                                Text(stringResource(labels.getValue(option)))
                            }
                        }
                    }
                }
                item {
                    Block {
                        Title(R.string.settings_limit)
                        val limit = model.limit
                        Text(
                            stringResource(
                                when (limit.source) {
                                    LimitSource.SYSTEM -> R.string.limit_system
                                    LimitSource.LEARNED -> R.string.limit_learned
                                    LimitSource.MANUAL -> R.string.limit_manual
                                    LimitSource.DEFAULT -> R.string.limit_default
                                },
                                limit.percent,
                            ),
                        )
                        // The system's limit cannot be overridden, so there is nothing to choose then.
                        if (limit.source != LimitSource.SYSTEM) {
                            val manual = limit.source == LimitSource.MANUAL
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.limit_set_manual), Modifier.weight(1f))
                                Switch(
                                    checked = manual,
                                    onCheckedChange = { model.setManualLimit(if (it) limit.percent else null) },
                                )
                            }
                            if (manual) SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                CHARGE_LIMITS.forEachIndexed { i, value ->
                                    SegmentedButton(
                                        selected = limit.percent == value,
                                        onClick = { model.setManualLimit(value) },
                                        shape = SegmentedButtonDefaults.itemShape(i, CHARGE_LIMITS.size),
                                        icon = {},
                                    ) { Text("$value%", maxLines = 1) }
                                }
                            }
                        }
                    }
                }
                item {
                    Block(Modifier.clickable(onClick = onAccess)) { Title(R.string.access_settings) }
                }
                item { BackupBlock() }
                item { AboutBlock() }
            }
        }
    }
}

@Composable
private fun RestartDialog(model: MainViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.restart)) },
        text = {
            Column {
                model.pendingAt?.let { at ->
                    RestartOption(stringResource(R.string.restart_limit, clock(context, at))) {
                        model.restartFromLimit()
                        onDismiss()
                    }
                }
                RestartOption(stringResource(R.string.restart_now)) {
                    model.restartNow()
                    onDismiss()
                }
                RestartOption(stringResource(R.string.restart_system)) {
                    model.restoreSystem()
                    onDismiss()
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun RestartOption(text: String, onClick: () -> Unit) {
    Text(
        text,
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp),
        style = MaterialTheme.typography.bodyLarge,
    )
}
