package dev.a52s.perflab.report

import dev.a52s.perflab.bench.BenchCompare
import dev.a52s.perflab.bench.BenchRun
import dev.a52s.perflab.data.ChangeEntry
import dev.a52s.perflab.diag.Facts
import dev.a52s.perflab.model.Kind
import dev.a52s.perflab.model.Recommendation
import dev.a52s.perflab.model.Section
import dev.a52s.perflab.util.Fmt

object ReportBuilder {
    fun summary(f: Facts): Map<String, String> = linkedMapOf(
        "model" to f.model,
        "android" to f.androidRelease,
        "oneui" to (f.oneUi ?: "?"),
        "ram_avail_pct" to Fmt.pct(100.0 * f.availRam / f.totalRam),
        "storage_free_pct" to Fmt.pct(100.0 * f.dataFree / f.dataTotal),
        "battery_temp" to (f.batteryTempC?.toString() ?: "?"),
        "thermal_status" to (f.thermalStatus?.toString() ?: "?"),
        "uptime" to Fmt.duration(f.uptimeMs),
    )

    fun markdown(f: Facts, sections: List<Section>, recs: List<Recommendation>, runs: List<BenchRun>, baselineId: String?, changes: List<ChangeEntry>): String = buildString {
        appendLine("# A52s Perf Lab report – ${Fmt.time(f.timestamp)}")
        appendLine()
        appendLine("Device: **${f.variant?.marketingName ?: f.model}** (${f.model}), Android ${f.androidRelease}, One UI ${f.oneUi ?: "?"}, patch ${f.securityPatch}")
        appendLine()
        appendLine("Value labels: *measured* = read by this app now; *reported by OS* = value Android provides; *estimate* = derived; *not accessible* = Android does not expose it at this permission level.")
        appendLine()
        appendLine("## Findings (${recs.size})")
        recs.forEach { r ->
            appendLine()
            appendLine("### [${r.severity.label}] ${r.title}")
            appendLine("- Problem: ${r.problem}")
            r.evidence.forEach { appendLine("- Evidence: $it") }
            appendLine("- Change: ${r.change}")
            appendLine("- Benefit (${r.benefitType.label}): ${r.benefit}")
            appendLine("- Risks: ${r.risks}")
            appendLine("- Reversible: ${r.reversible}")
            appendLine("- Requires: ${r.requirement.label} · Confidence: ${r.confidence}")
            r.steps.forEachIndexed { i, s -> appendLine("  ${i + 1}. $s") }
        }
        appendLine()
        appendLine("## Measurements")
        sections.forEach { s ->
            appendLine()
            appendLine("### ${s.title}")
            s.metrics.forEach { m -> appendLine("- ${m.label}: ${m.value} _(${m.kind.label})_" + (m.note?.let { " – $it" } ?: "")) }
        }
        if (runs.isNotEmpty()) {
            appendLine()
            appendLine("## Benchmarks")
            runs.takeLast(5).forEach { run ->
                appendLine()
                appendLine("### ${run.label} – ${Fmt.time(run.timestamp)}" + if (run.id == baselineId) " (baseline)" else "")
                appendLine("Conditions: ${run.conditions.entries.joinToString { "${it.key}=${it.value}" }}")
                run.warnings.forEach { appendLine("- ⚠ $it") }
                run.metrics.forEach { m -> appendLine("- ${m.label}: ${Fmt.d2(m.value)} ${m.unit}" + (m.cv?.let { " (±${Fmt.d1(it * 100)} %)" } ?: "") + if (!m.valid) " – INVALID" else "") }
            }
            val base = runs.firstOrNull { it.id == baselineId }
            val last = runs.last()
            if (base != null && base.id != last.id) {
                appendLine()
                appendLine("### Latest vs baseline")
                BenchCompare.compare(base, last).forEach { c ->
                    appendLine("- ${c.label}: ${Fmt.d2(c.before)} → ${Fmt.d2(c.after)} ${c.unit} (${if (c.deltaPct >= 0) "+" else ""}${Fmt.d1(c.deltaPct)} %, ${c.verdict.label}, noise ±${Fmt.d1(c.noisePct)} %)")
                }
            }
        }
        if (changes.isNotEmpty()) {
            appendLine()
            appendLine("## Change log")
            changes.forEach { c ->
                appendLine("- ${Fmt.time(c.timestamp)} · ${c.title} · ${c.status} · `${c.applyCommand}`" + (c.rollbackCommand?.let { " · rollback: `$it`" } ?: " · irreversible"))
            }
        }
        val unavailable = sections.flatMap { s -> s.metrics.filter { it.kind == Kind.UNAVAILABLE }.map { "${s.title}: ${it.label}" } }
        if (unavailable.isNotEmpty()) {
            appendLine()
            appendLine("## Not measurable at current access level")
            unavailable.forEach { appendLine("- $it") }
        }
    }
}
