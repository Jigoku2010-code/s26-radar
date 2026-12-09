package dev.perflab.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import dev.perflab.bench.Verdict
import dev.perflab.engine.Finding
import dev.perflab.engine.Fix
import dev.perflab.engine.Proof
import dev.perflab.engine.ProgressLogic
import dev.perflab.engine.StepProgress
import dev.perflab.engine.StepStatus
import dev.perflab.engine.TestKind
import dev.perflab.engine.VerdictReport
import dev.perflab.model.OptAction
import dev.perflab.model.Tab
import dev.perflab.privileged.ShizukuState
import dev.perflab.util.Fmt

fun statusColor(s: StepStatus): Color = when (s) {
    StepStatus.TODO -> Color(0xFF757575)
    StepStatus.STARTED -> Color(0xFF1565C0)
    StepStatus.DONE_WAITING -> Color(0xFFF9A825)
    StepStatus.STILL_THERE -> Color(0xFFD32F2F)
    StepStatus.VERIFIED -> Color(0xFF2E7D32)
}

/** Counts for the progress bar: confirmed fixes, steps done and waiting, steps left. */
data class PlanTally(val fixed: List<StepProgress>, val waiting: Int, val todo: Int) {
    val total get() = fixed.size + waiting + todo
    val fraction get() = if (total == 0) 0f else (fixed.size + waiting * 0.5f) / total
}

fun tally(v: VerdictReport, progress: Map<String, StepProgress>, now: Long): PlanTally {
    val ids = v.plan.map { it.id }.toSet()
    val st = v.plan.map { ProgressLogic.status(progress[it.id], now) }
    return PlanTally(
        progress.values.filter { it.resolvedAt != null && it.id !in ids }.sortedByDescending { it.resolvedAt },
        st.count { it == StepStatus.DONE_WAITING || it == StepStatus.STILL_THERE },
        st.count { it == StepStatus.TODO || it == StepStatus.STARTED },
    )
}

@Composable
fun ProgressSummary(t: PlanTally) {
    if (t.total == 0) return
    LinearProgressIndicator(progress = { t.fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), color = Color(0xFF2E7D32))
    Text(buildString {
        append("✓ ${t.fixed.size} fixed and confirmed")
        if (t.waiting > 0) append(" · ${t.waiting} done, waiting for proof")
        append(" · ${t.todo} to do")
    }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
}

@Composable
fun PlanScreen(v: VerdictReport?, shizuku: ShizukuState, vm: MainViewModel, go: (Int) -> Unit) {
    val ctx = LocalContext.current
    val ui by vm.ui.collectAsState()
    var pending by remember { mutableStateOf<Pair<OptAction, String>?>(null) }
    if (v == null) { Text("Analysing…", Modifier.padding(16.dp)); return }
    val now = System.currentTimeMillis()
    val t = tally(v, ui.progress, now)
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard("Your plan") {
                Text("Work from the top. Tick the sub-steps as you go or tap 'I did this'. The app re-checks at every analysis (⟳) and moves a step to 'Fixed ✓' only when the measurement confirms it.",
                    style = MaterialTheme.typography.bodySmall)
                ProgressSummary(t)
            }
        }
        if (v.plan.isEmpty()) item {
            Text(if (t.fixed.isNotEmpty()) "Nothing left to fix. Everything below was confirmed fixed by measurement. What remains is permanent – see Verdict."
            else "No fixable cause with measurable impact found in this snapshot. See Verdict for what is permanent and what was ruled out.", Modifier.padding(14.dp))
        }
        items(v.plan.withIndex().toList(), key = { it.value.id }) { (i, x) ->
            StepCard(i + 1, x, ui.progress[x.id], ui, shizuku, vm, now, go) { a ->
                when (a) {
                    is OptAction.Navigate -> go(a.tab)
                    is OptAction.Open -> Intents.open(ctx, a.target)
                    else -> pending = a to x.id
                }
            }
        }
        if (t.fixed.isNotEmpty()) {
            item { Text("Done ✓", Modifier.padding(start = 16.dp, top = 16.dp), style = MaterialTheme.typography.titleMedium, color = Color(0xFF2E7D32)) }
            items(t.fixed, key = { "fixed_" + it.id }) { p -> FixedCard(p, ui) }
        }
        item { Spacer(Modifier.size(24.dp)) }
    }
    pending?.let { (a, id) ->
        val (title, body) = ActionUi.confirm(a) ?: ("Confirm" to "")
        ConfirmDialog(title, body, onConfirm = { pending = null; vm.perform(a, id) }, onDismiss = { pending = null })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepCard(n: Int, x: Finding, p: StepProgress?, ui: UiState, shizuku: ShizukuState, vm: MainViewModel, now: Long, go: (Int) -> Unit, act: (OptAction) -> Unit) {
    val status = ProgressLogic.status(p, now)
    var showWhy by rememberSaveable(x.id) { mutableStateOf(false) }
    val wss = hasWriteSecureSettings()
    SectionCard("Step $n · ${x.title}") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Pill(status.label, statusColor(status))
            if (x.fix == Fix.REPAIR) Pill("repair", Color(0xFF6D4C41))
            Pill("≈${x.effortMin} min", Color(0xFF455A64))
            Pill("impact: ${x.impact.label}", impactColor(x.impact))
        }
        KeyValue("On your phone", x.now)
        if ((p?.regressions ?: 0) > 0) Text("This came back after it had been fixed – do it again; if it keeps returning, the 'why' below explains what brings it back.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)

        Spacer(Modifier.size(4.dp))
        Text("What to do", fontWeight = FontWeight.Medium)
        x.steps.forEachIndexed { i, s ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { vm.toggleSubstep(x.id, i, x.steps.size) }) {
                Checkbox(checked = p?.checked?.contains(i) == true || p?.doneAt != null, onCheckedChange = { vm.toggleSubstep(x.id, i, x.steps.size) })
                Text(s, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
        }
        if (x.actions.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            x.actions.forEach { a ->
                val (label, enabled) = ActionUi.button(a, shizuku, wss)
                if (a is OptAction.Navigate || a is OptAction.Open) OutlinedButton(onClick = { act(a) }) { Text(label) }
                else Button(onClick = { act(a) }, enabled = enabled) { Text(label) }
            }
        }

        Proof.forFinding[x.id]?.let { kind -> ProofBlock(x.id, kind, p?.doneAt, ui, shizuku, vm, go) }

        Spacer(Modifier.size(4.dp))
        when (status) {
            StepStatus.TODO, StepStatus.STARTED -> Button(onClick = { vm.markDone(x.id, true) }) { Text("✓ I did this") }
            StepStatus.DONE_WAITING -> {
                Text("Done ${Fmt.time(p!!.doneAt!!)}${if (p.doneBy == "app") " (by the app)" else ""}. How it gets confirmed: ${x.verify ?: "the next analysis no longer finds it."}",
                    style = MaterialTheme.typography.bodySmall, color = statusColor(status))
                Row { TextButton(onClick = { vm.refresh() }) { Text("Check now") }; TextButton(onClick = { vm.markDone(x.id, false) }) { Text("Not done yet") } }
            }
            StepStatus.STILL_THERE -> {
                Text("You did this ${Fmt.duration(now - p!!.doneAt!!)} ago but it is still measured. Check every sub-step is done; if it is, what remains is probably permanent (see Verdict).",
                    style = MaterialTheme.typography.bodySmall, color = statusColor(status))
                Row { TextButton(onClick = { vm.refresh() }) { Text("Check now") }; TextButton(onClick = { vm.markDone(x.id, false) }) { Text("Start over") } }
            }
            StepStatus.VERIFIED -> {}
        }

        Text(if (showWhy) "▾ Why this slows your phone" else "▸ Why this slows your phone", Modifier.clickable { showWhy = !showWhy }.padding(top = 6.dp),
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
        if (showWhy) {
            Text(x.why, style = MaterialTheme.typography.bodySmall)
            x.evidence.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            x.source?.let { Text("Source: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun hasWriteSecureSettings(): Boolean = dev.perflab.privileged.Privileged.hasWriteSecureSettings(LocalContext.current)

/** "Prove it": the one test that decides whether this step worked, with before/after. */
@Composable
fun ProofBlock(id: String, kind: TestKind, doneAt: Long?, ui: UiState, shizuku: ShizukuState, vm: MainViewModel, go: (Int) -> Unit) {
    val r = Proof.evaluate(kind, ui.benchmarks, doneAt)
    val canRun = !kind.needsShizuku || shizuku == ShizukuState.READY
    HorizontalDivider(Modifier.padding(vertical = 6.dp), thickness = 0.5.dp)
    Text("Prove it: ${kind.title} test", fontWeight = FontWeight.Medium)
    Text("Decides ${kind.decides}.", style = MaterialTheme.typography.bodySmall)
    Text(r.summary, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = when (r.verdict) {
        Verdict.BETTER -> Color(0xFF2E7D32); Verdict.WORSE -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.onSurface
    })
    val running = ui.benchProgress
    when {
        running != null && ui.testingFor == id -> { Text(running.message, style = MaterialTheme.typography.bodySmall); LinearProgressIndicator(progress = { running.fraction }, Modifier.fillMaxWidth()) }
        running != null -> Text("Another test is running…", style = MaterialTheme.typography.bodySmall)
        !canRun -> Text("Needs Shizuku (Verdict ▸ Start here).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        else -> OutlinedButton(onClick = { vm.runProof(id, kind); if (kind == TestKind.UI) go(Tab.BENCHMARK) }) {
            Text("${if (doneAt == null) "Measure 'before'" else "Measure 'after'"} (${kind.minutes})")
        }
    }
    if (kind == TestKind.LAUNCH || kind == TestKind.RETENTION) Text("Opens your most-used apps; save unsaved work in them first.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun FixedCard(p: StepProgress, ui: UiState) {
    SectionCard("✓ ${p.title}") {
        KeyValue("Before", p.beforeNow)
        KeyValue("Now", p.afterNow ?: "no longer detected")
        Text("Confirmed ${Fmt.time(p.resolvedAt!!)}" + (p.doneAt?.let { " · you did it ${Fmt.time(it)}" } ?: " · detected automatically"),
            style = MaterialTheme.typography.bodySmall, color = Color(0xFF2E7D32))
        Proof.forFinding[p.id]?.let { k ->
            val r = Proof.evaluate(k, ui.benchmarks, p.doneAt ?: p.firstSeen)
            if (r.verdict != null && r.verdict != Verdict.INVALID) Text("${k.title} test: ${r.summary}", style = MaterialTheme.typography.bodySmall)
        }
    }
}
