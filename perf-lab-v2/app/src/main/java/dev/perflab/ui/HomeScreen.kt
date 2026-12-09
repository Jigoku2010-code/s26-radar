package dev.perflab.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import dev.perflab.engine.Finding
import dev.perflab.engine.Fix
import dev.perflab.engine.Proof
import dev.perflab.engine.ProgressLogic
import dev.perflab.engine.StepStatus
import dev.perflab.engine.TestKind
import dev.perflab.engine.VerdictReport
import dev.perflab.model.OptAction
import dev.perflab.privileged.Privileged
import dev.perflab.privileged.ShizukuState
import dev.perflab.util.Fmt

private val GREEN = Color(0xFF2E7D32)

/**
 * The only screen most people need: 1. checks (only the ones whose result changes what to do),
 * 2. fixes, one at a time, with exact instructions and buttons on the same card, 3. what cannot be fixed.
 * Nothing here points to another page.
 */
@Composable
fun HomeScreen(f: Facts, shizuku: ShizukuState, vm: MainViewModel, initialSelected: String? = null) {
    val ui by vm.ui.collectAsState()
    val v = ui.verdict ?: run { Text("Checking your phone…", Modifier.padding(16.dp)); return }
    val ctx = LocalContext.current
    val now = System.currentTimeMillis()
    var pending by remember { mutableStateOf<Pair<OptAction, String>?>(null) }
    var selected by rememberSaveable { mutableStateOf(initialSelected) }
    val st = { x: Finding -> ProgressLogic.status(ui.progress[x.id], now) }
    val steps = v.plan
    val todo = steps.filter { st(it) == StepStatus.TODO || st(it) == StepStatus.STARTED || st(it) == StepStatus.STILL_THERE }
    val current = steps.firstOrNull { it.id == selected } ?: todo.firstOrNull()
    val fixed = ui.progress.values.filter { it.resolvedAt != null && steps.none { s -> s.id == it.id } }.sortedByDescending { it.resolvedAt }
    val deep = f.privileged?.deep
    val battery = v.findings.firstOrNull { it.id == "battery" }
    val heat = v.findings.firstOrNull { it.id == "thermal" }
    val checksLeft = (if (deep == null) 1 else 0) + listOfNotNull(battery, heat).count { it.fix == Fix.UNKNOWN }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp)) {
                Text(f.variant?.marketingName ?: f.model, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(buildList {
                    if (checksLeft > 0) add(if (checksLeft == 1) "1 check to do" else "$checksLeft checks to do")
                    add(when (steps.size) { 0 -> "nothing left to fix"; 1 -> "1 thing to fix"; else -> "${steps.size} things to fix" })
                    if (fixed.isNotEmpty()) add("${fixed.size} fixed ✓")
                }.joinToString(" · "), style = MaterialTheme.typography.bodyLarge)
            }
        }

        // ---------------------------------------------------------------- 1. checks
        item { SectionTitle("1. Check your phone") }
        if (deep == null) item { ShizukuGuide(f, shizuku, ui.loading, vm) }
        else item {
            CheckCard("Full scan", "✓ Done ${Fmt.time(f.timestamp)}") {
                val win = v.auditWindowH
                if (win != null && win < 12) Text("To judge which apps run in the background, the phone needs a normal day of use. Charge it to 100 %, use it normally until the evening, then tap Scan again.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { vm.refresh() }, enabled = !ui.loading) { Text(if (ui.loading) "Scanning…" else "Scan again") }
            }
        }
        battery?.let { b -> item { BatteryCheck(b, f, ui, vm) } }
        heat?.let { h -> item { HeatCheck(h, ui, vm) } }

        // ---------------------------------------------------------------- 2. fixes
        item { SectionTitle("2. Fix") }
        if (steps.isEmpty()) item {
            Text(if (deep == null) "Connect Shizuku above first – most problems can only be found with it." else "Nothing left that you can fix on this phone.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyLarge)
        }
        items(steps, key = { "s_" + it.id }) { x ->
            val n = steps.indexOf(x) + 1
            if (x.id == current?.id) StepCard(n, steps.size, x, st(x), ui, shizuku, vm,
                onAct = { a -> if (a is OptAction.Open) Intents.open(ctx, a.target) else pending = a to x.id },
                onLater = { selected = steps.getOrNull((n) % steps.size)?.id })
            else CompactStep(n, x, st(x)) { selected = x.id }
        }
        if (fixed.isNotEmpty()) items(fixed, key = { "f_" + it.id }) { p ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text("✓", color = GREEN, fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp))
                Column {
                    Text(p.title, style = MaterialTheme.typography.bodyLarge)
                    Text("Before: ${p.beforeNow}\nNow: ${p.afterNow ?: "fixed"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // ---------------------------------------------------------------- 3. what cannot be fixed
        val perm = v.findings.filter { (it.fix == Fix.PERMANENT || it.fix == Fix.REPAIR) && it.id != "security" && it.impact != dev.perflab.engine.Impact.NONE }
        if (perm.isNotEmpty() || v.notCauses.isNotEmpty()) item { SectionTitle("3. What cannot be fixed by software") }
        items(perm, key = { "p_" + it.id }) { x ->
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(x.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(x.summary ?: x.now, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val ruled = v.notCauses.filter { it.id != "security" && it.id != "apps" }
        if (ruled.isNotEmpty()) item {
            Text("Checked and fine: " + ruled.joinToString(", ") { plainName(it) } + ".",
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item { Spacer(Modifier.size(32.dp)) }
    }
    pending?.let { (a, id) ->
        val (t, b) = ActionUi.confirm(a) ?: ("Confirm" to "")
        ConfirmDialog(t, b, onConfirm = { pending = null; vm.perform(a, id) }, onDismiss = { pending = null })
    }
}

private fun plainName(x: Finding) = when (x.id) {
    "battery" -> "battery"; "thermal" -> "heat"; "chip" -> "processor"; "flash_wear" -> "storage chip wear"; "maintenance" -> "storage clean-up"
    "uptime" -> "time since restart"; "compiled" -> "app optimisation"; "freezer" -> "app freezer"; "dev_options" -> "developer settings"
    "ram" -> "memory"; "background", "churn" -> "background apps"; else -> x.title.lowercase()
}

@Composable
private fun SectionTitle(t: String) =
    Text(t, Modifier.padding(start = 16.dp, top = 18.dp, bottom = 6.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)

@Composable
private fun CheckCard(title: String, status: String, body: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(status, style = MaterialTheme.typography.bodyMedium, color = if (status.startsWith("✓")) GREEN else MaterialTheme.colorScheme.primary)
            }
            body()
        }
    }
}

@Composable
private fun RunningBar(ui: UiState, id: String, vm: MainViewModel): Boolean {
    val p = ui.benchProgress ?: return false
    if (ui.testingFor == id) {
        Text(p.message, style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
        TextButton(onClick = { vm.cancelBenchmark() }) { Text("Cancel") }
    } else Text("Another check is running – wait for it to finish.", style = MaterialTheme.typography.bodyMedium)
    return true
}

@Composable
private fun BatteryCheck(b: Finding, f: Facts, ui: UiState, vm: MainViewModel) {
    val r = Proof.evaluate(TestKind.BATTERY, ui.benchmarks, null)
    val hiDone = r.before != null; val loDone = r.after != null
    val decided = b.fix != Fix.UNKNOWN
    CheckCard("Battery check", if (decided) "✓ Done" else listOf(hiDone, loDone).count { it }.let { "$it of 2 runs" }) {
        if (decided) Text(b.summary ?: "", style = MaterialTheme.typography.bodyMedium)
        else {
            Text("Finds out whether your worn battery makes the phone slower. Two runs of 40 seconds, with the charger unplugged: one when the battery is above 60 %, one when it is below 30 %.", style = MaterialTheme.typography.bodyMedium)
            Text("${if (hiDone) "✓" else "○"} Run 1 – battery above 60 %\n${if (loDone) "✓" else "○"} Run 2 – battery below 30 %", style = MaterialTheme.typography.bodyMedium)
            if (!RunningBar(ui, "battery", vm)) {
                val lvl = f.batteryLevel
                val need = when { !hiDone && (lvl ?: 0) >= 60 -> 1; !loDone && (lvl ?: 100) <= 30 -> 2; else -> 0 }
                when {
                    f.charging -> Text("Unplug the charger, then tap Scan again (above) to update the battery level.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    need > 0 -> Button(onClick = { vm.runProof("battery", TestKind.BATTERY) }) { Text("Start run $need now (40 s)") }
                    else -> Text("Your battery is at ${lvl ?: "?"} %. Come back for run ${if (!hiDone) "1 when it is above 60 %" else "2 when it is below 30 %"} (charger unplugged).",
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun HeatCheck(h: Finding, ui: UiState, vm: MainViewModel) {
    val decided = h.fix != Fix.UNKNOWN
    CheckCard("Heat check", if (decided) "✓ Done" else "To do") {
        if (decided) Text(h.summary ?: "", style = MaterialTheme.typography.bodyMedium)
        else Text("Finds out whether the phone slows down when it gets hot. Runs the processor at full load for 5 minutes – the phone gets warm. Use it as you normally do (with your case), charger unplugged, and do not touch it meanwhile.",
            style = MaterialTheme.typography.bodyMedium)
        if (!RunningBar(ui, "thermal", vm)) {
            if (decided) TextButton(onClick = { vm.runProof("thermal", TestKind.SUSTAINED) }) { Text("Run again") }
            else Button(onClick = { vm.runProof("thermal", TestKind.SUSTAINED) }) { Text("Start (5 min)") }
        }
    }
}

@Composable
private fun CompactStep(n: Int, x: Finding, s: StepStatus, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (s == StepStatus.DONE_WAITING) "⏳" else "$n", Modifier.width(28.dp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(x.title, style = MaterialTheme.typography.bodyLarge)
            if (s == StepStatus.DONE_WAITING) Text("Done – ${x.verify ?: "waiting to be confirmed"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("Open", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
    }
    HorizontalDivider(thickness = 0.5.dp)
}

@Composable
private fun StepCard(n: Int, total: Int, x: Finding, s: StepStatus, ui: UiState, shizuku: ShizukuState, vm: MainViewModel, onAct: (OptAction) -> Unit, onLater: () -> Unit) {
    val wss = Privileged.hasWriteSecureSettings(LocalContext.current)
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Step $n of $total", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(x.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            x.summary?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            x.tasks.forEachIndexed { i, t ->
                Row {
                    Text(if (t.done) "✓" else "${i + 1}.", Modifier.width(28.dp), fontWeight = FontWeight.Bold, color = if (t.done) GREEN else MaterialTheme.colorScheme.onSecondaryContainer)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(t.text, style = MaterialTheme.typography.bodyLarge, color = if (t.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSecondaryContainer)
                        t.action?.takeIf { !t.done }?.let { a ->
                            val (label, enabled) = ActionUi.button(a, shizuku, wss)
                            Button(onClick = { onAct(a) }, enabled = enabled && ui.busyAction == null) { Text(label) }
                            if (!enabled) Text("This button needs Shizuku to be running (see 1. Check your phone).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            when (s) {
                StepStatus.DONE_WAITING -> {
                    Text("Marked as done. ${x.verify ?: ""}", style = MaterialTheme.typography.bodyMedium, color = GREEN)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.refresh() }, enabled = !ui.loading) { Text(if (ui.loading) "Checking…" else "Check again") }
                        TextButton(onClick = { vm.markDone(x.id, false) }) { Text("I haven't done it") }
                    }
                }
                StepStatus.STILL_THERE -> {
                    Text("You marked this done ${Fmt.duration(System.currentTimeMillis() - (ui.progress[x.id]?.doneAt ?: 0))} ago, but the phone still shows: ${x.now}. Please go through the steps above again.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Button(onClick = { vm.markDone(x.id, true); vm.refresh() }, enabled = !ui.loading) { Text("Done – check again") }
                }
                else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { vm.markDone(x.id, true); vm.refresh() }, enabled = !ui.loading) { Text(if (ui.loading) "Checking…" else "I've done this – check") }
                    if (total > 1) TextButton(onClick = onLater) { Text("Later") }
                }
            }
        }
    }
}
