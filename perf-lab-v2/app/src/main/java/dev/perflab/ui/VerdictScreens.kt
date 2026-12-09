package dev.perflab.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.perflab.diag.Facts
import dev.perflab.engine.AuditRow
import dev.perflab.engine.Finding
import dev.perflab.engine.Fix
import dev.perflab.engine.Impact
import dev.perflab.engine.VerdictReport
import dev.perflab.model.OptAction
import dev.perflab.privileged.Privileged
import dev.perflab.privileged.ShizukuState
import dev.perflab.util.Fmt
import java.text.SimpleDateFormat
import java.util.Locale

fun fixColor(f: Fix): Color = when (f) {
    Fix.FIXABLE -> Color(0xFF2E7D32)
    Fix.PARTLY -> Color(0xFF00897B)
    Fix.REPAIR -> Color(0xFFF57C00)
    Fix.PERMANENT -> Color(0xFF6D4C41)
    Fix.NOT_A_CAUSE -> Color(0xFF546E7A)
    Fix.UNKNOWN -> Color(0xFF9E9E9E)
}

fun impactColor(i: Impact): Color = when (i) {
    Impact.HIGH -> Color(0xFFD32F2F)
    Impact.MEDIUM -> Color(0xFFF9A825)
    Impact.LOW -> Color(0xFF1565C0)
    Impact.NONE -> Color(0xFF9E9E9E)
    Impact.UNKNOWN -> Color(0xFF9E9E9E)
}

// ------------------------------------------------------------------ Verdict

@Composable
fun VerdictScreen(f: Facts, v: VerdictReport?, shizuku: ShizukuState, vm: MainViewModel, go: (Int) -> Unit) {
    if (v == null) { Text("Analysing…", Modifier.padding(16.dp)); return }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard("Why is my ${f.variant?.marketingName ?: "phone"} slower than when new?") {
                Text(v.headline, style = MaterialTheme.typography.titleMedium)
                v.ageText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.size(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { go(dev.perflab.model.Tab.PLAN) }) { Text("Open the action plan (${v.plan.size})") }
                }
                PurchaseDate(vm, v)
            }
        }
        if (f.privileged?.deep == null) item { AccessCard(f, shizuku, vm) }
        val ranked = v.findings.filter { it.id != "security" && (it.impact.rank <= Impact.LOW.rank) && it.fix != Fix.NOT_A_CAUSE }.sortedBy { it.impact.rank }
        if (ranked.isNotEmpty()) {
            item { Header("What changed since it was new – ranked by impact") }
            items(ranked, key = { "r_" + it.id }) { FindingCard(it, compact = true) { a -> handle(a, go) } }
        }
        val perm = v.permanent.filter { it.id != "security" }
        item { Header("Permanent on your phone") }
        if (perm.isEmpty()) item { Text("Nothing measured so far is permanent.", Modifier.padding(horizontal = 16.dp)) }
        items(perm, key = { "p_" + it.id }) { FindingCard(it, compact = true) { a -> handle(a, go) } }
        item { Header("Checked and NOT a cause on your phone") }
        items(v.notCauses.filter { it.id != "security" }, key = { "n_" + it.id }) { FindingCard(it, compact = true) { a -> handle(a, go) } }
        if (v.unknown.isNotEmpty()) {
            item { Header("Not determined yet – how to find out") }
            items(v.unknown, key = { "u_" + it.id }) { FindingCard(it, compact = true) { a -> handle(a, go) } }
        }
        v.findings.firstOrNull { it.id == "security" }?.let { s -> item { Header("Safety of the access method"); FindingCard(s, compact = false) { a -> handle(a, go) } } }
        item { Spacer(Modifier.size(24.dp)) }
    }
}

private fun handle(a: OptAction, go: (Int) -> Unit) { if (a is OptAction.Navigate) go(a.tab) }

@Composable
private fun Header(t: String) = Text(t, Modifier.padding(start = 16.dp, top = 14.dp, bottom = 2.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun PurchaseDate(vm: MainViewModel, v: VerdictReport) {
    var editing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    val ui by vm.ui.collectAsState()
    val bought = ui.purchaseTime
    if (!editing) TextButton(onClick = { editing = true }) { Text(if (bought == null) "Set purchase date (improves 'then vs now')" else "Purchase date: ${SimpleDateFormat("yyyy-MM", Locale.US).format(bought)} – change") }
    else Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { text = it }, label = { Text("YYYY-MM") }, singleLine = true, modifier = Modifier.weight(1f))
        TextButton(onClick = {
            val t = runCatching { SimpleDateFormat("yyyy-MM", Locale.US).parse(text.trim())?.time }.getOrNull()
            vm.setPurchaseTime(t); editing = false
        }) { Text("Save") }
    }
}

@Composable
private fun AccessCard(f: Facts, shizuku: ShizukuState, vm: MainViewModel) {
    val ctx = LocalContext.current
    val sec = dev.perflab.engine.VerdictEngine.securityFinding(f)
    SectionCard("Unlock the deep analysis (Shizuku)") {
        Text("Most causes are hidden from normal apps: what runs in the background, when storage maintenance last ran, flash wear, the app freezer, which apps are uncompiled, kill history. Android lets the ADB 'shell' user read them. Shizuku is an open-source app that gives this app that shell access – nothing more.", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.size(4.dp))
        Text("What Shizuku can and cannot do", fontWeight = FontWeight.Medium)
        Text("• Can: read system diagnostics, run Android's own maintenance jobs, change settings, disable/uninstall apps – for apps you grant it to.\n• Cannot: read other apps' private data (photos inside WhatsApp, passwords) – Android's sandbox and SELinux still apply.\n• Grant it only to apps you trust; it stops at every restart.", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.size(4.dp))
        Text(if (sec.fix == Fix.PERMANENT) "⚠ ${sec.why}" else sec.why, style = MaterialTheme.typography.bodySmall, color = if (sec.fix == Fix.PERMANENT) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        sec.steps.forEachIndexed { i, s -> Text("${i + 1}. $s", style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.size(4.dp))
        KeyValue("Shizuku", shizuku.label)
        when (shizuku) {
            ShizukuState.NO_PERMISSION -> OutlinedButton(onClick = { Privileged.requestPermission() }) { Text("Grant Shizuku permission") }
            ShizukuState.NOT_RUNNING -> OutlinedButton(onClick = { Intents.open(ctx, dev.perflab.engine.Engine.T.shizukuApp) }) { Text("Open Shizuku") }
            ShizukuState.READY -> OutlinedButton(onClick = { vm.refresh() }) { Text("Run deep analysis") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FindingCard(x: Finding, compact: Boolean, showActions: Boolean = false, shizuku: ShizukuState? = null, onAction: (OptAction) -> Unit) {
    var open by rememberSaveable(x.id + compact) { mutableStateOf(!compact) }
    val ctx = LocalContext.current
    SectionCard(x.title, Modifier.clickable { open = !open }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Pill(x.fix.label, fixColor(x.fix)); if (x.impact != Impact.NONE) Pill("Impact: ${x.impact.label}", impactColor(x.impact)); Pill(x.area, Color(0xFF455A64))
        }
        x.then?.let { KeyValue("When new", it) }
        KeyValue("Now", x.now)
        if (open) {
            Spacer(Modifier.size(4.dp))
            Text(x.why, style = MaterialTheme.typography.bodySmall)
            if (x.evidence.isNotEmpty()) { Lbl("Evidence from your phone"); x.evidence.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) } }
            if (x.steps.isNotEmpty()) { Lbl("What to do"); x.steps.forEachIndexed { i, s -> Text("${i + 1}. $s", style = MaterialTheme.typography.bodySmall) } }
            x.verify?.let { Lbl("How to check it worked"); Text(it, style = MaterialTheme.typography.bodySmall) }
            x.source?.let { Lbl("Basis"); Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (x.actions.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                x.actions.forEach { a ->
                    val (label, enabled) = ActionUi.button(a, shizuku ?: ShizukuState.READY, Privileged.hasWriteSecureSettings(ctx))
                    if (showActions || a is OptAction.Navigate) OutlinedButton(onClick = { onAction(a) }, enabled = enabled) { Text(label) }
                }
            }
        } else Text("Tap for why, evidence and steps", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Lbl(t: String) = Text(t, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))

// ------------------------------------------------------------------ Plan

@Composable
fun PlanScreen(v: VerdictReport?, shizuku: ShizukuState, vm: MainViewModel, go: (Int) -> Unit) {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<OptAction?>(null) }
    if (v == null) { Text("Analysing…", Modifier.padding(16.dp)); return }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text("Ordered by measured impact, then effort. Each step says why it applies to YOUR phone, what to do, and how to check it worked. Generic advice (\"delete files\") only appears when a measurement triggers it.",
                Modifier.padding(14.dp), style = MaterialTheme.typography.bodySmall)
        }
        if (v.plan.isEmpty()) item { Text("No fixable cause with measurable impact found in this snapshot. See Verdict for what is permanent and what was ruled out.", Modifier.padding(14.dp)) }
        items(v.plan.withIndex().toList(), key = { it.value.id }) { (i, x) ->
            Column {
                Text("Step ${i + 1}", Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                FindingCard(x, compact = false, showActions = true, shizuku = shizuku) { a ->
                    when (a) {
                        is OptAction.Navigate -> go(a.tab)
                        is OptAction.Open -> Intents.open(ctx, a.target)
                        else -> pending = a
                    }
                }
            }
        }
        item { Spacer(Modifier.size(24.dp)) }
    }
    pending?.let { a ->
        val (t, b) = ActionUi.confirm(a) ?: ("Confirm" to "")
        ConfirmDialog(t, b, onConfirm = { pending = null; vm.perform(a) }, onDismiss = { pending = null })
    }
}

// ------------------------------------------------------------------ Background audit

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackgroundScreen(f: Facts, v: VerdictReport?) {
    val ctx = LocalContext.current
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val filters = listOf("Costs > use", "All", "Samsung/Google features", "Your apps")
    val rows = remember(v, filter) {
        val a = v?.audit ?: emptyList()
        when (filter) {
            0 -> a.filter { it.wasteful }
            2 -> a.filter { it.feature != null || it.system }
            3 -> a.filter { !it.system && it.uid % 100_000 >= 10_000 }
            else -> a
        }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard("What actually runs when you are not using it") {
                if (v?.auditWindowH == null) {
                    Text("Not accessible without Shizuku: Android's battery statistics (per-app CPU, wake-locks, alarms, jobs) are only readable by the shell user.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("Measured since the last full charge (${Fmt.d1(v.auditWindowH)} h), scaled to per day. 'Background CPU' is CPU time while the app was not on screen.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.size(4.dp))
                    Text("Does uninstalling apps help? Only for apps that run. ${v.idleApps} of your installed apps did nothing since the last charge – removing them frees storage, not speed. The rows below are the ones that cost CPU, wake-ups and memory.", style = MaterialTheme.typography.bodyMedium)
                    if (v.auditWindowH < 4) Text("Short window: re-check after a normal day off the charger.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (v?.auditWindowH != null) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    filters.forEachIndexed { i, t -> FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text(t) }) }
                }
            }
            if (rows.isEmpty()) item { Text("Nothing in this filter.", Modifier.padding(14.dp)) }
            items(rows.take(60), key = { "${it.uid}_${it.pkg}" }) { r -> AuditItem(r) { r.pkg?.let { Intents.appInfo(ctx, it) } } }
        }
        item { Spacer(Modifier.size(24.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AuditItem(r: AuditRow, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(r.name, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (r.wasteful) Pill("costs more than you use it", Color(0xFFD32F2F))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Pill("bg CPU ${r.bgCpuMinDay?.let { Fmt.d1(it) } ?: "?"} min/day", Color(0xFFF57C00))
            Pill("total CPU ${Fmt.d1(r.cpuMinDay)} min/day", Color(0xFF6D4C41))
            if (r.wakelockBgMinDay >= 0.5) Pill("keeps awake ${Fmt.d1(r.wakelockBgMinDay)} min/day", Color(0xFF8E24AA))
            if (r.wakeupsDay >= 1) Pill("${Fmt.d1(r.wakeupsDay)} wake-ups/day", Color(0xFF5D4037))
            if (r.jobsDay >= 1) Pill("${Fmt.d1(r.jobsDay)} jobs/day", Color(0xFF00897B))
            r.fgMinDay?.let { Pill("you use it ${Fmt.d1(it)} min/day", Color(0xFF1565C0)) }
        }
        r.feature?.let { ft ->
            Text("${ft.name}: ${ft.what}", style = MaterialTheme.typography.bodySmall)
            Text(if (ft.keep) "Keep: ${ft.howToTurnOff}" else "Turn off: ${ft.howToTurnOff}", style = MaterialTheme.typography.bodySmall, color = if (ft.keep) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
            if (!ft.keep) Text("Side effect: ${ft.sideEffects}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } ?: r.pkg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    HorizontalDivider(thickness = 0.5.dp)
}
