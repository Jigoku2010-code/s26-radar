package dev.a23.perflab.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import dev.a23.perflab.diag.Facts
import dev.a23.perflab.diag.Parsers
import dev.a23.perflab.privileged.ShizukuState
import dev.a23.perflab.util.Fmt

/** Per-app summary of how processes ended (memory kill / crash / ANR) in a time window. */
data class StabilityRow(val pkg: String, val label: String, val memKills: Int, val visibleKills: Int, val crashes: Int, val anrs: Int, val lastTs: Long?, val maxPssKb: Long?) {
    val total get() = memKills + crashes + anrs
}

object Stability {
    fun summarise(f: Facts, windowMs: Long): List<StabilityRow> {
        val exits = f.privileged?.exits ?: return emptyList()
        val from = f.timestamp - windowMs
        return exits.filter { it.timestamp == null || it.timestamp >= from }
            .filter { it.memKill(f.lmkReportSupported) || it.isCrash || it.isAnr }
            .groupBy { it.pkg }
            .map { (pkg, l) ->
                StabilityRow(
                    pkg, f.apps.firstOrNull { it.pkg == pkg }?.label ?: pkg,
                    l.count { it.memKill(f.lmkReportSupported) }, l.count { it.memKill(f.lmkReportSupported) && it.userVisible }, l.count { it.isCrash }, l.count { it.isAnr },
                    l.mapNotNull { it.timestamp }.maxOrNull(), l.mapNotNull { it.pssKb }.maxOrNull(),
                )
            }
            .sortedWith(compareByDescending<StabilityRow> { it.visibleKills + it.crashes + it.anrs }.thenByDescending { it.total })
    }
}

@Composable
fun StabilityScreen(f: Facts, shizuku: ShizukuState) {
    val ctx = LocalContext.current
    var window by rememberSaveable { mutableIntStateOf(1) }
    val windows = listOf("24 h" to 86_400_000L, "7 days" to 7 * 86_400_000L, "All recorded" to Long.MAX_VALUE / 2)
    val rows = remember(f, window) { Stability.summarise(f, windows[window].second) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            SectionCard("Why apps close, freeze or reload") {
                if (f.privileged == null) {
                    Text(
                        "Not accessible without Shizuku. Android only shows an app its own exit history; reading every app's history (memory kills, crashes, ANRs) needs ADB-level access. " +
                            "Status: ${shizuku.label}. Set up Shizuku (see README) and run diagnostics again.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    val all = rows
                    KeyValue("Memory kills (low-memory killer)", "${all.sumOf { it.memKills }}")
                    KeyValue("…of apps you were using/seeing", "${all.sumOf { it.visibleKills }}")
                    KeyValue("Crashes (Java + native)", "${all.sumOf { it.crashes }}")
                    KeyValue("ANRs (\"isn't responding\")", "${all.sumOf { it.anrs }}")
                    KeyValue("Direct-reclaim stalls since boot", "${Parsers.allocStalls(f.privileged.vmstat)}")
                    KeyValue("Kill reporting on this firmware", if (f.lmkReportSupported) "lmkd reports kills" else "not reported – SIGKILLs counted instead (approximate)")
                    Text(
                        "Source: dumpsys activity exit-info (Android keeps a limited number of records per app, so older events drop out). " +
                            "A memory kill of a visible app looks like a crash to you but is the system running out of RAM.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (f.privileged != null) {
            item {
                Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    windows.forEachIndexed { i, w -> FilterChip(selected = window == i, onClick = { window = i }, label = { Text(w.first) }) }
                }
            }
            if (rows.isEmpty()) item { Text("No memory kills, crashes or ANRs recorded in this window.", Modifier.padding(14.dp)) }
            items(rows, key = { it.pkg }) { r ->
                Column(Modifier.fillMaxWidth().clickable { Intents.appInfo(ctx, r.pkg) }.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(r.label, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        r.lastTs?.let { Text(Fmt.time(it), style = MaterialTheme.typography.bodySmall) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (r.memKills > 0) Pill("memory kills ${r.memKills}", Color(0xFFF57C00))
                        if (r.visibleKills > 0) Pill("while visible ${r.visibleKills}", Color(0xFFD32F2F))
                        if (r.crashes > 0) Pill("crashes ${r.crashes}", Color(0xFFB71C1C))
                        if (r.anrs > 0) Pill("ANR ${r.anrs}", Color(0xFF8E24AA))
                        r.maxPssKb?.let { Pill("up to ${Fmt.bytes(it * 1024)}", Color(0xFF455A64)) }
                    }
                }
                HorizontalDivider(thickness = 0.5.dp)
            }
        }
        item { Spacer(Modifier.size(24.dp)) }
    }
}
