package dev.perflab.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.perflab.bench.Verdict
import dev.perflab.engine.Fix
import dev.perflab.engine.Proof
import dev.perflab.engine.TestKind
import dev.perflab.privileged.ShizukuState

/**
 * Every test shown as the decision it feeds: which cause it confirms or rules out, and what it concluded.
 * Tests no cause needs are not offered here (they stay in the custom run below).
 */
@Composable
fun TestsDecided(state: UiState, shizuku: ShizukuState, vm: MainViewModel) {
    val v = state.verdict ?: return
    SectionCard("What your tests decided") {
        Text("Each test exists to settle one question about a cause on your phone. Run the ones marked 'needed'; the Plan uses the result automatically.",
            style = MaterialTheme.typography.bodySmall)
        TestKind.entries.forEach { k ->
            val linked = v.findings.filter { Proof.forFinding[it.id] == k }
            if (linked.isEmpty()) return@forEach
            val onPlan = linked.firstOrNull { x -> v.plan.any { it.id == x.id } }
            val target = onPlan ?: linked.first()
            val r = Proof.evaluate(k, state.benchmarks, state.progress[target.id]?.doneAt)
            val needed = (onPlan != null && r.after == null) || (r.before == null && r.after == null) || linked.any { it.fix == Fix.UNKNOWN }
            HorizontalDivider(Modifier.padding(vertical = 6.dp), thickness = 0.5.dp)
            Column {
                Text(k.title + if (needed) " – needed" else "", fontWeight = FontWeight.Medium, color = if (needed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                Text("Decides ${k.decides}. Used for: " + linked.joinToString("; ") { "${it.title} (${it.fix.label.lowercase()})" }, style = MaterialTheme.typography.bodySmall)
                Text(r.summary, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium,
                    color = when (r.verdict) { Verdict.BETTER -> Color(0xFF2E7D32); Verdict.WORSE -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.onSurface })
                val canRun = (!k.needsShizuku || shizuku == ShizukuState.READY) && state.benchProgress == null
                if (state.benchProgress != null && state.testingFor == target.id) Text(state.benchProgress.message, style = MaterialTheme.typography.bodySmall)
                else OutlinedButton(onClick = { vm.runProof(target.id, k) }, enabled = canRun) { Text("Run (${k.minutes})") }
                if (k.needsShizuku && shizuku != ShizukuState.READY) Text("Needs Shizuku.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        }
        Spacer(Modifier.size(4.dp))
        Text("Raw numbers of every run are further down (history and comparisons).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
