package dev.perflab.report

import dev.perflab.bench.BenchCompare
import dev.perflab.bench.BenchRun
import dev.perflab.data.ChangeEntry
import dev.perflab.diag.Facts
import dev.perflab.model.Kind
import dev.perflab.model.Recommendation
import dev.perflab.model.Section
import dev.perflab.util.Fmt
import dev.perflab.engine.Finding
import dev.perflab.engine.VerdictReport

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

    fun markdown(f: Facts, sections: List<Section>, recs: List<Recommendation>, runs: List<BenchRun>, baselineId: String?, changes: List<ChangeEntry>, verdict: VerdictReport? = null): String = buildString {
        appendLine("# Perf Lab 2 report – ${Fmt.time(f.timestamp)}")
        appendLine()
        appendLine("Device: **${f.variant?.marketingName ?: f.model}** (${f.model}), Android ${f.androidRelease}, One UI ${f.oneUi ?: "?"}, patch ${f.securityPatch}")
        appendLine()
        appendLine("Value labels: *measured* = read by this app now; *reported by OS* = value Android provides; *estimate* = derived; *not accessible* = Android does not expose it at this permission level.")
        appendLine()
        if (verdict != null) {
            appendLine("## Verdict")
            appendLine(verdict.headline)
            verdict.ageText?.let { appendLine(); appendLine(it) }
            appendLine()
            appendLine("### Action plan")
            verdict.plan.forEachIndexed { i, x ->
                appendLine("${i + 1}. **${x.title}** (${x.fix.label}, impact ${x.impact.label}) – now: ${x.now}")
                x.steps.forEach { appendLine("   - $it") }
                x.verify?.let { appendLine("   - Check: $it") }
            }
            fun group(t: String, l: List<Finding>) { if (l.isNotEmpty()) { appendLine(); appendLine("### $t"); l.forEach { x ->
                appendLine("- **${x.title}** – ${x.now}" + (x.then?.let { " (when new: $it)" } ?: ""))
                appendLine("  - ${x.why}")
                x.evidence.forEach { appendLine("  - Evidence: $it") }
                x.source?.let { appendLine("  - Basis: $it") }
            } } }
            group("Permanent on this phone", verdict.permanent)
            group("Checked and not a cause", verdict.notCauses)
            group("Not determined yet", verdict.unknown)
            if (verdict.audit.isNotEmpty()) {
                appendLine(); appendLine("### Background audit (per day, since last full charge: ${Fmt.d1(verdict.auditWindowH ?: 0.0)} h)")
                appendLine("| App / feature | bg CPU min | CPU min | awake min | wake-ups | your use min |"); appendLine("|---|---|---|---|---|---|")
                verdict.audit.take(25).forEach { r -> appendLine("| ${r.name} | ${r.bgCpuMinDay?.let { Fmt.d1(it) } ?: "?"} | ${Fmt.d1(r.cpuMinDay)} | ${Fmt.d1(r.wakelockBgMinDay)} | ${Fmt.d1(r.wakeupsDay)} | ${r.fgMinDay?.let { Fmt.d1(it) } ?: "?"} |") }
                appendLine(); appendLine("${verdict.idleApps} installed apps did nothing since the last charge.")
            }
            appendLine()
        }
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
