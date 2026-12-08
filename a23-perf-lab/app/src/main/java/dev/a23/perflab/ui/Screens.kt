package dev.a23.perflab.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.a23.perflab.bench.BenchCompare
import dev.a23.perflab.bench.BenchOptions
import dev.a23.perflab.bench.Benchmark
import dev.a23.perflab.bench.BenchRun
import dev.a23.perflab.bench.Verdict
import dev.a23.perflab.data.ChangeEntry
import dev.a23.perflab.diag.AppRow
import dev.a23.perflab.diag.Facts
import dev.a23.perflab.diag.Parsers
import dev.a23.perflab.engine.KnownPackages
import dev.a23.perflab.model.OptAction
import dev.a23.perflab.model.Recommendation
import dev.a23.perflab.model.Requirement
import dev.a23.perflab.model.Severity
import dev.a23.perflab.privileged.Privileged
import dev.a23.perflab.privileged.ShizukuState
import dev.a23.perflab.util.Fmt

// ------------------------------------------------------------------ CPU & RAM

@Composable
fun CpuRamScreen(f: Facts, state: UiState) {
    LazyColumn(Modifier.fillMaxSize()) {
        state.sections.filter { it.id in setOf("cpu", "memory", "thermal") }.forEach { s -> item(key = s.id) { SectionView(s) } }
        val p = f.privileged
        if (p == null) {
            item { SectionCard("Per-process CPU and memory") { Text("Android does not let ordinary apps see other apps' CPU or memory use. Connect Shizuku (Overview ▸ Access level) to read it from dumpsys.") } }
        } else {
            item {
                SectionCard("Top memory users (dumpsys meminfo, measured)") {
                    p.memSummary?.let { s ->
                        KeyValue("Used / Free RAM", "${Fmt.bytes(s.usedRamKb?.times(1024))} / ${Fmt.bytes(s.freeRamKb?.times(1024))}")
                        KeyValue("zRAM", "${Fmt.bytes(s.zramPhysicalKb?.times(1024))} physical for ${Fmt.bytes(s.swapUsedKb?.times(1024))} swapped")
                        KeyValue("Lost RAM (kernel/drivers)", Fmt.bytes(s.lostRamKb?.times(1024)))
                    }
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    p.topMemory.take(20).forEach { KeyValue(it.name, Fmt.bytes(it.pssKb * 1024)) }
                }
            }
            item {
                SectionCard("Top CPU users (dumpsys cpuinfo, recent window)") {
                    p.cpu?.let { c ->
                        KeyValue("Load average 1/5/15 min", "${c.load1} / ${c.load5} / ${c.load15}")
                        c.totalPercent?.let { KeyValue("Total CPU", "$it %") }
                        HorizontalDivider(Modifier.padding(vertical = 6.dp))
                        c.processes.take(15).forEach { KeyValue(it.name, "${Fmt.d1(it.percent)} %") }
                    } ?: Text("cpuinfo not available")
                }
            }
            if (p.memoryProps.isNotEmpty() || p.swapsRaw != null) item {
                SectionCard("Swap / RAM Plus configuration (raw)") {
                    p.swapsRaw?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    p.memoryProps.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item { Spacer(Modifier.size(24.dp)) }
    }
}

// ------------------------------------------------------------------ Storage

@Composable
fun StorageScreen(f: Facts, state: UiState, shizuku: ShizukuState, vm: MainViewModel) {
    val ctx = LocalContext.current
    var confirmTrim by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize()) {
        state.sections.firstOrNull { it.id == "storage" }?.let { s -> item { SectionView(s) } }
        item {
            SectionCard("Largest apps") {
                if (!f.usageAccess) Text("Grant Usage Access to see per-app storage.")
                f.apps.filter { it.totalBytes != null }.sortedByDescending { it.totalBytes }.take(15).forEach { a ->
                    Row(Modifier.fillMaxWidth().clickable { Intents.appInfo(ctx, a.pkg) }.padding(vertical = 4.dp)) {
                        Text(a.label, Modifier.weight(0.5f), style = MaterialTheme.typography.bodyMedium)
                        Text("${Fmt.bytes(a.totalBytes)}\napp ${Fmt.bytes(a.appBytes)} · data ${Fmt.bytes(a.dataBytes)} · cache ${Fmt.bytes(a.cacheBytes)}",
                            Modifier.weight(0.5f), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item {
            SectionCard("Largest caches") {
                f.apps.filter { (it.cacheBytes ?: 0) > 50L shl 20 }.sortedByDescending { it.cacheBytes }.take(12).forEach { a ->
                    Row(Modifier.fillMaxWidth().clickable { Intents.appInfo(ctx, a.pkg) }.padding(vertical = 4.dp)) {
                        Text(a.label, Modifier.weight(0.6f)); Text(Fmt.bytes(a.cacheBytes), Modifier.weight(0.4f))
                    }
                }
                Text("Tap an app ▸ Storage ▸ Clear cache. Never 'Clear data' unless you want to reset the app.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.size(6.dp))
                OutlinedButton(onClick = { confirmTrim = true }, enabled = shizuku == ShizukuState.READY) { Text("Clear ALL app caches (Shizuku)") }
            }
        }
        item {
            SectionCard("What cannot be measured") {
                Text("Android exposes no public API for flash wear or UFS health. The app tries known Qualcomm UFS health files through Shizuku; if they are blocked (usual on Samsung), flash health is reported as not accessible rather than guessed. Real storage speed is measured in the Benchmark tab (sync-write latency is the number that matters most for app responsiveness).",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        item { Spacer(Modifier.size(24.dp)) }
    }
    if (confirmTrim) ConfirmDialog(
        "Clear all app caches?",
        "Runs `pm trim-caches`. Only cache files are removed – no photos, messages or app data. It cannot be undone, apps rebuild caches over time and may load a little slower at first. Logged in the change log.",
        onConfirm = { confirmTrim = false; vm.perform(OptAction.TrimAllCaches) }, onDismiss = { confirmTrim = false },
    )
}

// ------------------------------------------------------------------ Apps

private enum class AppFilter(val label: String) { USER("Installed"), BACKGROUND("Background"), UNUSED("Unused 60 d"), LARGE("Large"), EXEMPT("Battery-exempt"), BOOT("Starts at boot"), RESIDENT("Resident RAM"), SYSTEM("System") }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppsScreen(f: Facts) {
    val ctx = LocalContext.current
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val now = f.timestamp
    val day = 86_400_000L
    val list = remember(f, filter) {
        val user = f.apps.filter { !it.system || it.updatedSystem }
        when (AppFilter.entries[filter]) {
            AppFilter.USER -> user
            AppFilter.BACKGROUND -> f.apps.filter { (it.fgsMs30d ?: 0) > 30 * 60_000 }.sortedByDescending { it.fgsMs30d }
            AppFilter.UNUSED -> user.filter { !it.system && (it.lastUsed ?: 0) < now - 60 * day && now - it.installedAt > 60 * day }
            AppFilter.LARGE -> f.apps.filter { (it.totalBytes ?: 0) > 500L shl 20 }.sortedByDescending { it.totalBytes }
            AppFilter.EXEMPT -> f.apps.filter { it.batteryOptExempt }
            AppFilter.BOOT -> user.filter { it.startsAtBoot }
            AppFilter.RESIDENT -> f.apps.filter { it.residentPssKb != null }.sortedByDescending { it.residentPssKb }
            AppFilter.SYSTEM -> f.apps.filter { it.system }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppFilter.entries.forEachIndexed { i, a -> FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text(a.label) }) }
        }
        val needs = when (AppFilter.entries[filter]) {
            AppFilter.BACKGROUND, AppFilter.UNUSED, AppFilter.LARGE -> if (!f.usageAccess) "Needs Usage Access." else null
            AppFilter.RESIDENT -> if (f.privileged == null) "Needs Shizuku." else null
            else -> null
        }
        Text((needs?.let { "$it " } ?: "") + "${list.size} apps · tap for App info", Modifier.padding(horizontal = 14.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.fillMaxSize()) {
            items(list, key = { it.pkg }) { a -> AppItem(a, now) { Intents.appInfo(ctx, a.pkg) } }
            item { Spacer(Modifier.size(24.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppItem(a: AppRow, now: Long, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a.label, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            a.totalBytes?.let { Text(Fmt.bytes(it), style = MaterialTheme.typography.bodySmall) }
        }
        Text(a.pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (a.system) Pill(if (a.updatedSystem) "system (updated)" else "system", Color.Gray)
            if (!a.enabled) Pill("disabled", Color.Gray)
            a.lastUsed?.let { Pill(if (it == 0L) "never used (30 d window)" else "used ${(now - it) / 86_400_000} d ago", Color(0xFF1565C0)) }
            a.fgsMs30d?.takeIf { it > 0 }?.let { Pill("bg service ${it / 60_000} min/30 d", Color(0xFFF57C00)) }
            a.fgsStarts7d?.takeIf { it > 0 }?.let { Pill("$it service starts/7 d", Color(0xFFF57C00)) }
            if (a.batteryOptExempt) Pill("battery-exempt", Color(0xFF8E24AA))
            if (a.startsAtBoot) Pill("boot receiver", Color(0xFF6D4C41))
            a.residentPssKb?.let { Pill("resident ${Fmt.bytes(it * 1024)}", Color(0xFFD32F2F)) }
            a.cpuPercent?.let { Pill("CPU ${Fmt.d1(it)} %", Color(0xFFD32F2F)) }
            a.standbyBucket?.let { Pill("bucket: ${Parsers.bucketName(it)}", Color(0xFF00897B)) }
            a.roles.forEach { Pill(it, Color(0xFF455A64)) }
            if (a.grantedDangerous.isNotEmpty()) Pill("perms: ${a.grantedDangerous.joinToString()}", Color(0xFF5D4037))
            KnownPackages.byPackage(a.pkg)?.let { Pill(it.name, Color(0xFF283593)) }
        }
    }
    HorizontalDivider(thickness = 0.5.dp)
}

// ------------------------------------------------------------------ Optimise

@Composable
fun OptimiseScreen(state: UiState, shizuku: ShizukuState, vm: MainViewModel, go: (Int) -> Unit) {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<OptAction?>(null) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text("Each item is triggered by a measurement on this phone. Changes made by the app are logged with a rollback (Reports ▸ Change log).",
                Modifier.padding(14.dp), style = MaterialTheme.typography.bodySmall)
        }
        items(state.recommendations, key = { it.id }) { r ->
            RecommendationCard(r, shizuku, ctx.let { Privileged.hasWriteSecureSettings(it) }) { a ->
                when (a) {
                    is OptAction.Open -> Intents.open(ctx, a.target)
                    is OptAction.Navigate -> go(a.tab)
                    else -> pending = a
                }
            }
        }
        item { Spacer(Modifier.size(24.dp)) }
    }
    pending?.let { a ->
        val (title, body) = when (a) {
            is OptAction.SetGlobalSetting -> a.label to "Writes global setting `${a.key}` = ${a.value}. The current value is saved first; roll back any time from Reports ▸ Change log."
            is OptAction.DisablePackage -> a.label to "Runs `pm disable-user --user 0 ${a.pkg}`.\n\nSide effect: ${KnownPackages.byPackage(a.pkg)?.sideEffects}\n\nRollback: `pm enable --user 0 ${a.pkg}` (one tap in the change log)."
            OptAction.RunBackgroundDexopt -> "Run ART optimisation job?" to "Runs `pm bg-dexopt-job`, the job Android normally runs when idle and charging. 5–30 minutes, the phone gets warm; keep it plugged in. Not reversible, but it only does what Android would do anyway."
            OptAction.TrimAllCaches -> "Clear all app caches?" to "Runs `pm trim-caches`. Only caches are removed. Not reversible; caches regenerate."
            else -> "Confirm" to ""
        }
        ConfirmDialog(title, body, onConfirm = { pending = null; vm.perform(a) }, onDismiss = { pending = null })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecommendationCard(r: Recommendation, shizuku: ShizukuState, wss: Boolean, onAction: (OptAction) -> Unit) {
    var open by rememberSaveable(r.id) { mutableStateOf(r.severity.rank <= Severity.HIGH.rank) }
    SectionCard(r.title, Modifier.clickable { open = !open }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Pill(r.severity.label, severityColor(r.severity)); Pill(r.category.label, Color(0xFF455A64))
            Pill(r.benefitType.label, Color(0xFF00897B)); Pill(r.requirement.label, Color(0xFF6A1B9A))
        }
        Spacer(Modifier.size(6.dp))
        Text(r.problem, style = MaterialTheme.typography.bodyMedium)
        if (open) {
            Spacer(Modifier.size(6.dp))
            Label("Evidence"); r.evidence.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            Label("Proposed change"); Text(r.change, style = MaterialTheme.typography.bodySmall)
            Label("Expected benefit"); Text(r.benefit, style = MaterialTheme.typography.bodySmall)
            Label("Risks"); Text(r.risks, style = MaterialTheme.typography.bodySmall)
            Label("Reversible"); Text(r.reversible, style = MaterialTheme.typography.bodySmall)
            Label("Steps"); r.steps.forEachIndexed { i, s -> Text("${i + 1}. $s", style = MaterialTheme.typography.bodySmall) }
            Label("Confidence"); Text(r.confidence, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.size(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                r.actions.forEach { a ->
                    val (label, enabled) = when (a) {
                        is OptAction.Open -> a.target.label to true
                        is OptAction.Navigate -> a.label to true
                        is OptAction.SetGlobalSetting -> "Apply: ${a.label}" to (shizuku == ShizukuState.READY || wss)
                        is OptAction.DisablePackage -> a.label to (shizuku == ShizukuState.READY)
                        OptAction.RunBackgroundDexopt -> "Run optimisation job" to (shizuku == ShizukuState.READY)
                        OptAction.TrimAllCaches -> "Clear all caches" to (shizuku == ShizukuState.READY)
                    }
                    OutlinedButton(onClick = { onAction(a) }, enabled = enabled) { Text(label) }
                }
            }
            if (r.requirement == Requirement.SHIZUKU && shizuku != ShizukuState.READY) Text("Needs Shizuku – see Overview ▸ Access level.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        } else Text("Tap for evidence and steps", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Label(t: String) = Text(t, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))

@Composable
fun ConfirmDialog(title: String, body: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(body) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Apply") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// ------------------------------------------------------------------ Benchmark

@Composable
fun BenchmarkScreen(state: UiState, shizuku: ShizukuState, vm: MainViewModel) {
    val ctx = LocalContext.current
    DisposableEffect(Unit) {
        vm.frameProbe = { ms -> FrameMeter.measure(ctx, ms) }
        onDispose { vm.frameProbe = null }
    }
    var cpu by rememberSaveable { mutableStateOf(true) }
    var mem by rememberSaveable { mutableStateOf(true) }
    var io by rememberSaveable { mutableStateOf(true) }
    var ui by rememberSaveable { mutableStateOf(true) }
    var launch by rememberSaveable { mutableStateOf(false) }
    var retention by rememberSaveable { mutableStateOf(false) }
    val top = remember(state.facts) { state.facts?.let { Benchmark.topApps(it, ctx.packageName) } ?: emptyList() }
    var sustained by rememberSaveable { mutableIntStateOf(0) }
    var label by rememberSaveable { mutableStateOf("") }
    val running = state.benchProgress != null
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard("Run benchmark") {
                Text("For comparable results: unplugged, battery below 35 °C, power saving off, same screen brightness, close other apps.", style = MaterialTheme.typography.bodySmall)
                Check("CPU (single + all cores, 3 repetitions)", cpu) { cpu = it }
                Check("Memory bandwidth & latency", mem) { mem = it }
                Check("Storage (writes ~320 MB temporarily, fsync)", io) { io = it }
                Check("UI frame pacing (6 s, keep screen visible)", ui) { ui = it }
                Check("App cold-start times (Shizuku) – your top apps + reference apps", launch && shizuku == ShizukuState.READY, shizuku == ShizukuState.READY) { launch = it }
                Check("Multitasking retention (Shizuku) – opens your top apps one after another", retention && shizuku == ShizukuState.READY, shizuku == ShizukuState.READY && top.size >= 3) { retention = it }
                if (launch || retention) Text(
                    if (top.isEmpty()) "Your most-used apps are unknown (grant Usage Access); reference apps only."
                    else "These tests force-stop/open: ${top.joinToString { p -> state.facts?.apps?.firstOrNull { it.pkg == p }?.label ?: p }}. Unsaved work in those apps can be lost.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
                Text("Sustained load (exposes thermal throttling):", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 3, 5, 10, 15).forEach { m -> FilterChip(selected = sustained == m, onClick = { sustained = m }, label = { Text(if (m == 0) "off" else "$m min") }) }
                }
                OutlinedTextField(label, { label = it }, label = { Text("Label (e.g. 'before', 'RAM Plus off')") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.size(8.dp))
                if (!running) Button(onClick = { vm.runBenchmark(BenchOptions(cpu, mem, io, ui, sustained, launch && shizuku == ShizukuState.READY, label, top, retention && shizuku == ShizukuState.READY)) }) { Text("Start") }
                state.benchProgress?.let { p ->
                    Text(p.message); LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(28.dp)) // continuous animation used by the frame-pacing test
                        Spacer(Modifier.size(8.dp))
                        TextButton(onClick = { vm.cancelBenchmark() }) { Text("Cancel") }
                    }
                }
            }
        }
        val base = state.benchmarks.firstOrNull { it.id == state.baselineId }
        val last = state.benchmarks.lastOrNull()
        if (base != null && last != null && base.id != last.id) item {
            SectionCard("Latest vs baseline") {
                Text("Baseline: ${base.label} (${Fmt.time(base.timestamp)}) → ${last.label} (${Fmt.time(last.timestamp)})", style = MaterialTheme.typography.bodySmall)
                BenchCompare.compare(base, last).forEach { c ->
                    val color = when (c.verdict) { Verdict.BETTER -> Color(0xFF2E7D32); Verdict.WORSE -> Color(0xFFD32F2F); else -> Color.Gray }
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(c.label, Modifier.weight(0.45f), style = MaterialTheme.typography.bodySmall)
                        Text("${Fmt.d2(c.before)} → ${Fmt.d2(c.after)} ${c.unit}", Modifier.weight(0.35f), style = MaterialTheme.typography.bodySmall)
                        Pill("${if (c.deltaPct >= 0) "+" else ""}${Fmt.d1(c.deltaPct)}% ${c.verdict.label}", color)
                    }
                }
                Text("'Within noise' = change smaller than 5 % or twice the run-to-run variation.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            SectionCard("Launcher smoothness test (Shizuku)") {
                Text("Resets One UI Home's frame counters. Then go to the home screen, swipe between pages and open/close the app drawer for ~20 s, come back and tap 'Read result'.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.startLauncherTest() }, enabled = shizuku == ShizukuState.READY) { Text("Start") }
                    OutlinedButton(onClick = { vm.finishLauncherTest() }, enabled = state.launcherTestRunning) { Text("Read result") }
                }
                state.launcherTest?.let { g ->
                    KeyValue("Frames", g.totalFrames.toString()); KeyValue("Janky", "${g.jankyFrames} (${Fmt.d1(g.jankyPercent)} %)")
                    KeyValue("50/90/95/99th percentile", "${g.p50} / ${g.p90} / ${g.p95} / ${g.p99} ms")
                }
            }
        }
        items(state.benchmarks.reversed(), key = { it.id }) { run -> RunCard(run, run.id == state.baselineId, vm) }
        item { Spacer(Modifier.size(24.dp)) }
    }
}

@Composable
private fun Check(text: String, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = value, onCheckedChange = onChange, enabled = enabled)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun RunCard(run: BenchRun, isBaseline: Boolean, vm: MainViewModel) {
    SectionCard("${run.label} · ${Fmt.time(run.timestamp)}" + if (isBaseline) " · BASELINE" else "") {
        Text(run.conditions.entries.joinToString(" · ") { "${it.key}=${it.value}" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        run.warnings.forEach { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        run.metrics.forEach { m ->
            KeyValue(m.label, "${Fmt.d2(m.value)} ${m.unit}" + (m.cv?.let { " ±${Fmt.d1(it * 100)}%" } ?: "") + (if (!m.valid) " (invalid)" else "") + (m.note?.let { " · $it" } ?: ""))
        }
        if (run.sustained.size >= 2) SustainedChart(run)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!isBaseline) TextButton(onClick = { vm.setBaseline(run.id) }) { Text("Use as baseline") }
            TextButton(onClick = { vm.deleteRun(run.id) }) { Text("Delete") }
        }
    }
}

@Composable
private fun SustainedChart(run: BenchRun) {
    val s = run.sustained
    val max = s.maxOf { it.score }.coerceAtLeast(1.0)
    val maxT = s.maxOf { it.batteryTempC ?: 0.0 }.coerceAtLeast(1.0)
    val minT = s.minOf { it.batteryTempC ?: maxT }
    val scoreColor = MaterialTheme.colorScheme.primary
    Text("Sustained performance (line) and battery temperature (red), ${s.last().tSec}s", style = MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(120.dp).padding(vertical = 6.dp)) {
        val w = size.width; val h = size.height
        fun x(i: Int) = w * i / (s.size - 1).coerceAtLeast(1)
        for (i in 1 until s.size) {
            drawLine(scoreColor, Offset(x(i - 1), h - (s[i - 1].score / max * h).toFloat()), Offset(x(i), h - (s[i].score / max * h).toFloat()), strokeWidth = 4f)
            val t0 = s[i - 1].batteryTempC; val t1 = s[i].batteryTempC
            if (t0 != null && t1 != null && maxT > minT) {
                val y0 = h - ((t0 - minT) / (maxT - minT) * h * 0.9).toFloat(); val y1 = h - ((t1 - minT) / (maxT - minT) * h * 0.9).toFloat()
                drawLine(Color(0xFFD32F2F), Offset(x(i - 1), y0), Offset(x(i), y1), strokeWidth = 2f)
            }
        }
    }
    BenchCompare.sustainedRatio(s)?.let { Text("Last minute = ${Fmt.pct(it * 100)} of the first 10 s · battery ${Fmt.d1(minT)} → ${Fmt.d1(maxT)} °C", style = MaterialTheme.typography.bodySmall) }
}

// ------------------------------------------------------------------ Reports

@Composable
fun ReportsScreen(state: UiState, vm: MainViewModel, onExport: (String, String) -> Unit) {
    var confirm by remember { mutableStateOf<ChangeEntry?>(null) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard("Export") {
                Text("Reports are written only where you choose. The app has no internet permission.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onExport("a23-report-${System.currentTimeMillis() / 1000}.md", vm.reportMarkdown()) }) { Text("Markdown report") }
                    OutlinedButton(onClick = { onExport("a23-data-${System.currentTimeMillis() / 1000}.json", vm.reportJson()) }) { Text("JSON data") }
                }
            }
        }
        item {
            SectionCard("Change log & rollback") {
                if (state.changes.isEmpty()) Text("No changes made by this app yet.")
                state.changes.reversed().forEach { c ->
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text("${Fmt.time(c.timestamp)} · ${c.title}", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                        Text("Status: ${c.status} · ${c.target}: ${c.oldValue ?: "–"} → ${c.newValue ?: "–"}", style = MaterialTheme.typography.bodySmall)
                        Text("Command: ${c.applyCommand}", style = MaterialTheme.typography.bodySmall)
                        Text(c.rollbackCommand?.let { "Rollback: $it" } ?: "Irreversible (non-destructive)", style = MaterialTheme.typography.bodySmall)
                        if (c.output.isNotBlank()) Text("Output: ${c.output.take(300)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (c.rollbackCommand != null && c.status == "applied") OutlinedButton(onClick = { confirm = c }) { Text("Roll back") }
                    }
                    HorizontalDivider(thickness = 0.5.dp)
                }
            }
        }
        item {
            SectionCard("Diagnostic history (last 30)") {
                state.history.reversed().forEach { h ->
                    Text(Fmt.time(h.timestamp), fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                    Text(h.summary.entries.joinToString(" · ") { "${it.key}=${it.value}" }, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { onExport("a23-report-${h.timestamp / 1000}.md", h.reportMarkdown) }) { Text("Export this snapshot") }
                    HorizontalDivider(thickness = 0.5.dp)
                }
            }
        }
        item { Spacer(Modifier.size(24.dp)) }
    }
    confirm?.let { c ->
        ConfirmDialog("Roll back?", "Runs: ${c.rollbackCommand}", onConfirm = { confirm = null; vm.rollback(c) }, onDismiss = { confirm = null })
    }
}
