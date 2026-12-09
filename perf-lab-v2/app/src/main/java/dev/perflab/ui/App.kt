package dev.perflab.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.perflab.diag.DeviceCatalog
import dev.perflab.diag.Facts
import dev.perflab.engine.Engine
import dev.perflab.model.Severity
import dev.perflab.model.Tab
import dev.perflab.privileged.Privileged
import dev.perflab.privileged.ShizukuState
import dev.perflab.util.Fmt

/** Expert data (⋮ menu): raw measurements and the detailed analysis. The home screen never sends you here. */
val EXPERT_TABS = listOf(
    Tab.VERDICT to "Findings", Tab.BACKGROUND to "Background", Tab.BENCHMARK to "Tests", Tab.STABILITY to "Kills & crashes",
    Tab.OVERVIEW to "Overview", Tab.DIAGNOSTICS to "Diagnostics", Tab.CPU_RAM to "CPU & RAM", Tab.STORAGE to "Storage",
    Tab.APPS to "Apps", Tab.OPTIMISE to "All findings (v1)", Tab.REPORTS to "Reports",
)
private const val HOME = 0
private const val EXPERT = 1
private const val UNDO = 2

@Composable
fun PerfTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(ctx)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(vm: MainViewModel, onExport: (String, String) -> Unit, keepScreenOn: (Boolean) -> Unit) {
    PerfTheme {
        val state by vm.ui.collectAsState()
        val shizuku by vm.shizuku.collectAsState()
        var screen by rememberSaveable { mutableIntStateOf(HOME) }
        var tab by rememberSaveable { mutableIntStateOf(Tab.VERDICT) }
        var menu by remember { mutableStateOf(false) }
        val snack = remember { SnackbarHostState() }
        LaunchedEffect(state.message) { state.message?.let { snack.showSnackbar(it); vm.consumeMessage() } }
        LaunchedEffect(state.benchProgress != null) { keepScreenOn(state.benchProgress != null) }
        androidx.activity.compose.BackHandler(enabled = screen != HOME) { screen = HOME }

        Scaffold(
            topBar = {
                Column {
                    TopAppBar(
                        navigationIcon = {
                            if (screen != HOME) IconButton(onClick = { screen = HOME }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                        },
                        title = { Text(when (screen) { EXPERT -> "Expert data"; UNDO -> "Undo changes"; else -> androidx.compose.ui.res.stringResource(dev.perflab.R.string.app_name) }) },
                        actions = {
                            if (state.loading) CircularProgressIndicator(Modifier.size(24.dp).padding(end = 4.dp), strokeWidth = 2.dp)
                            IconButton(onClick = { vm.refresh() }, enabled = !state.loading) { Icon(Icons.Default.Refresh, contentDescription = "Scan again") }
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(text = { Text("Undo changes") }, onClick = { menu = false; screen = UNDO })
                                    DropdownMenuItem(text = { Text("Expert data") }, onClick = { menu = false; screen = EXPERT })
                                }
                            }
                        },
                    )
                    if (screen == EXPERT) ScrollableTabRow(selectedTabIndex = EXPERT_TABS.indexOfFirst { it.first == tab }.coerceAtLeast(0), edgePadding = 8.dp) {
                        EXPERT_TABS.forEach { (t, label) -> Tab(selected = tab == t, onClick = { tab = t }, text = { Text(label) }) }
                    }
                    state.busyAction?.let { Column(Modifier.padding(8.dp)) { Text(it, style = MaterialTheme.typography.bodyMedium); LinearProgressIndicator(Modifier.fillMaxWidth()) } }
                }
            },
            snackbarHost = { SnackbarHost(snack) },
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                val f = state.facts
                val go: (Int) -> Unit = { t -> tab = if (t == Tab.PLAN) Tab.VERDICT else t; screen = EXPERT }
                if (f == null) {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(); Spacer(Modifier.size(12.dp)); Text("Checking your phone…")
                    }
                } else when (screen) {
                    HOME -> HomeScreen(f, shizuku, vm)
                    UNDO -> ReportsScreen(state, vm, onExport)
                    else -> when (tab) {
                        Tab.BACKGROUND -> BackgroundScreen(f, state.verdict, shizuku, vm)
                        Tab.OVERVIEW -> Overview(f, state, shizuku, vm, go)
                        Tab.STABILITY -> StabilityScreen(f, shizuku)
                        Tab.DIAGNOSTICS -> DiagnosticsScreen(state)
                        Tab.CPU_RAM -> CpuRamScreen(f, state)
                        Tab.STORAGE -> StorageScreen(f, state, shizuku, vm)
                        Tab.APPS -> AppsScreen(f)
                        Tab.OPTIMISE -> OptimiseScreen(state, shizuku, vm, go)
                        Tab.BENCHMARK -> BenchmarkScreen(state, shizuku, vm)
                        Tab.REPORTS -> ReportsScreen(state, vm, onExport)
                        else -> VerdictScreen(f, state.verdict, shizuku, vm, go)
                    }
                }
            }
        }
    }
}

private enum class Health(val color: Color, val label: String) {
    GOOD(Color(0xFF2E7D32), "OK"), WARN(Color(0xFFF9A825), "Watch"), BAD(Color(0xFFD32F2F), "Problem"), UNKNOWN(Color(0xFF9E9E9E), "Unknown")
}

private fun bottlenecks(f: Facts, state: UiState): List<Triple<String, Health, String>> {
    val freePct = 100.0 * f.dataFree / f.dataTotal
    val availPct = 100.0 * f.availRam / f.totalRam
    val capped = f.coreFreqs.count { it.maxKhz != null && it.scalingMaxKhz != null && it.scalingMaxKhz < it.maxKhz * 0.95 }
    val freqKnown = f.coreFreqs.any { it.maxKhz != null }
    val bg = f.apps.count { (it.fgsMs30d ?: 0) > 3 * 3_600_000L && !it.system }
    val est = f.estFullCapacityMah
    val design = f.variant?.designCapacityMah
    val sustained = state.benchmarks.lastOrNull { it.sustained.isNotEmpty() }?.let { dev.perflab.bench.BenchCompare.sustainedRatio(it.sustained) }
    return listOf(
        Triple("Storage", when { freePct < 10 -> Health.BAD; freePct < 15 -> Health.WARN; else -> Health.GOOD }, "${Fmt.pct(freePct)} free"),
        Triple("Memory", when { f.lowMemory || availPct < 12 -> Health.BAD; availPct < 20 -> Health.WARN; else -> Health.GOOD }, "${Fmt.pct(availPct)} available"),
        Triple("Thermal", when { (f.thermalStatus ?: 0) >= 2 || (f.batteryTempC ?: 0.0) >= 42 -> Health.BAD; (f.thermalStatus ?: 0) == 1 || (f.batteryTempC ?: 0.0) >= 38 -> Health.WARN; else -> Health.GOOD },
            "${f.batteryTempC ?: "?"} °C · status ${f.thermalStatus ?: "?"}"),
        Triple("CPU limits", when { !freqKnown -> Health.UNKNOWN; capped > 0 || f.powerSave -> Health.WARN; else -> Health.GOOD },
            if (!freqKnown) "frequencies not readable" else if (f.powerSave) "power saving on" else "$capped cores capped"),
        Triple("Sustained", when { sustained == null -> Health.UNKNOWN; sustained < 0.6 -> Health.BAD; sustained < 0.75 -> Health.WARN; else -> Health.GOOD },
            sustained?.let { "${Fmt.pct(it * 100)} of initial" } ?: "run sustained benchmark"),
        Triple("Background apps", when { !f.usageAccess -> Health.UNKNOWN; bg >= 4 -> Health.BAD; bg >= 1 -> Health.WARN; else -> Health.GOOD },
            if (!f.usageAccess) "needs Usage Access" else "$bg with long background services"),
        Triple("Battery", when { est == null || design == null -> Health.UNKNOWN; est / design < 0.7 -> Health.BAD; est / design < 0.8 -> Health.WARN; else -> Health.GOOD },
            if (est != null && design != null) "≈${Fmt.pct(100 * est / design)} capacity (estimate)" else "estimate unavailable"),
    )
}

@Composable
private fun Overview(f: Facts, state: UiState, shizuku: ShizukuState, vm: MainViewModel, go: (Int) -> Unit) {
    val ctx = LocalContext.current
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard(f.variant?.marketingName ?: "Unrecognised model ${f.model}") {
                KeyValue("Model", "${f.model} · ${DeviceCatalog.ramTierGb(f.totalRam)} GB RAM")
                KeyValue("Chip", f.variant?.soc ?: "unknown")
                KeyValue("Software", "Android ${f.androidRelease} · One UI ${f.oneUi ?: "?"} · patch ${f.securityPatch}")
                KeyValue("Uptime", Fmt.duration(f.uptimeMs))
                KeyValue("Last diagnostic", Fmt.time(f.timestamp))
                if (f.variant == null) Text("This model is not in the catalogue (Galaxy A52/A23 families): model-specific checks are disabled.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            SectionCard("Where the slowdown can come from") {
                bottlenecks(f, state).forEach { (name, h, detail) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Dot(h.color); Spacer(Modifier.size(8.dp))
                        Text(name, Modifier.weight(0.35f), fontWeight = FontWeight.Medium)
                        Text(detail, Modifier.weight(0.5f), style = MaterialTheme.typography.bodySmall)
                        Pill(h.label, h.color)
                    }
                }
                Text("Grey = not measured yet or not accessible. Nothing here is guessed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            val counts = state.recommendations.groupingBy { it.severity }.eachCount()
            SectionCard("Top findings") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Severity.entries.forEach { s -> counts[s]?.let { Pill("${s.label}: $it", severityColor(s)) } }
                }
                Spacer(Modifier.size(8.dp))
                state.recommendations.filter { it.severity.rank <= Severity.MODERATE.rank }.take(4).forEach { r ->
                    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Dot(severityColor(r.severity)); Spacer(Modifier.size(8.dp)); Text(r.title, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (state.recommendations.none { it.severity.rank <= Severity.MODERATE.rank }) Text("No critical, high or moderate findings in this snapshot.")
                Spacer(Modifier.size(8.dp))
                Button(onClick = { go(Tab.PLAN) }) { Text("Open action plan") }
            }
        }
        item {
            SectionCard("Access level") {
                KeyValue("Usage Access", if (f.usageAccess) "granted" else "not granted")
                if (!f.usageAccess) OutlinedButton(onClick = { Intents.open(ctx, Engine.T.usageAccess) }) { Text("Grant Usage Access") }
                KeyValue("Shizuku (ADB level)", shizuku.label + (Privileged.identity()?.takeIf { shizuku == ShizukuState.READY }?.let { " · $it" } ?: ""))
                when (shizuku) {
                    ShizukuState.NO_PERMISSION -> OutlinedButton(onClick = { Privileged.requestPermission() }) { Text("Grant Shizuku permission") }
                    ShizukuState.NOT_RUNNING -> OutlinedButton(onClick = { go(Tab.VERDICT) }) { Text("Set up Shizuku (step by step)") }
                    ShizukuState.READY -> if (!f.shizuku) OutlinedButton(onClick = { vm.refresh() }) { Text("Re-run with Shizuku data") }
                }
                KeyValue("WRITE_SECURE_SETTINGS", if (Privileged.hasWriteSecureSettings(ctx)) "granted" else "not granted (optional)")
                Text("No internet permission: nothing leaves the phone unless you export a report.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item { Spacer(Modifier.size(24.dp)) }
    }
}

@Composable
fun DiagnosticsScreen(state: UiState) {
    LazyColumn(Modifier.fillMaxSize()) {
        items(state.sections, key = { it.id }) { SectionView(it) }
        item { Spacer(Modifier.size(24.dp)) }
    }
}
