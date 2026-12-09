package dev.perflab.engine

import dev.perflab.bench.BenchCompare
import dev.perflab.bench.BenchOptions
import dev.perflab.bench.BenchRun
import dev.perflab.bench.Comparison
import dev.perflab.bench.Verdict
import dev.perflab.util.Fmt

/** The test that proves (or disproves) a plan step. Tests exist only to decide things. */
enum class TestKind(val title: String, val minutes: String, val decides: String, val needsShizuku: Boolean) {
    LAUNCH("App opening speed", "≈2 min", "whether your apps open faster after the fix", true),
    STORAGE("Storage speed", "≈1 min", "whether storage maintenance / free space made writes faster", false),
    RETENTION("Multitasking", "≈2 min", "how many of your apps stay open when you switch between them", true),
    SUSTAINED("Heat throttling", "5 min", "whether the phone slows down when it gets warm", false),
    BATTERY("Battery limiting", "≈40 s, twice", "whether a worn battery slows the CPU (run above 60 % and below 30 %)", false),
    UI("Smoothness", "≈10 s, keep the screen on", "whether the interface draws frames on time", false),
}

data class ProofResult(
    val kind: TestKind,
    val before: BenchRun?,
    val after: BenchRun?,
    val comparisons: List<Comparison>,
    val verdict: Verdict?,
    /** One sentence: what the test decided, or what is still missing. */
    val summary: String,
)

object Proof {
    val forFinding: Map<String, TestKind> = mapOf(
        "compiled" to TestKind.LAUNCH, "uptime" to TestKind.LAUNCH,
        "maintenance" to TestKind.STORAGE, "free_space" to TestKind.STORAGE,
        "background" to TestKind.RETENTION, "churn" to TestKind.RETENTION, "ram" to TestKind.RETENTION, "freezer" to TestKind.RETENTION, "os_growth" to TestKind.RETENTION,
        "thermal" to TestKind.SUSTAINED, "battery" to TestKind.BATTERY, "dev_options" to TestKind.UI,
    )

    fun matches(k: TestKind, key: String) = when (k) {
        TestKind.LAUNCH -> key.startsWith("launch_")
        TestKind.STORAGE -> key == "io_rand_write_p99" || key == "io_rand_write_iops" || key == "io_seq_write"
        TestKind.RETENTION -> key == "retention_alive" || key == "retention_relaunch"
        TestKind.SUSTAINED -> key == "sustained_ratio"
        TestKind.BATTERY -> key == "bat_cpu_multi"
        TestKind.UI -> key == "ui_p95" || key == "ui_missed"
    }

    fun options(k: TestKind, topApps: List<String>, label: String) = BenchOptions(
        cpu = false, memory = false, storage = k == TestKind.STORAGE, ui = k == TestKind.UI,
        sustainedMinutes = if (k == TestKind.SUSTAINED) 5 else 0, appLaunch = k == TestKind.LAUNCH, label = label,
        launchPackages = topApps, retention = k == TestKind.RETENTION, batteryTest = k == TestKind.BATTERY,
    )

    private fun has(r: BenchRun, k: TestKind) = r.metrics.any { matches(k, it.key) && it.valid }

    /** Before = the last run before you did the step (or the last run at all); after = the last run after it. */
    fun evaluate(k: TestKind, runs: List<BenchRun>, doneAt: Long?): ProofResult {
        val rel = runs.filter { has(it, k) }.sortedBy { it.timestamp }
        if (k == TestKind.BATTERY) {
            fun lvl(r: BenchRun) = r.conditions["battery_level"]?.toIntOrNull()
            val hi = rel.lastOrNull { (lvl(it) ?: 0) >= 60 }; val lo = rel.lastOrNull { (lvl(it) ?: 100) <= 30 }
            val s = when {
                hi != null && lo != null -> "Both runs done – the verdict above uses them."
                hi != null -> "High-charge run done. Run it again when the battery is below 30 % (unplugged)."
                lo != null -> "Low-charge run done. Run it again above 60 % (unplugged)."
                else -> "Not run yet: once above 60 % and once below 30 %, unplugged."
            }
            return ProofResult(k, hi, lo, emptyList(), null, s)
        }
        val before = if (doneAt == null) rel.lastOrNull() else rel.lastOrNull { it.timestamp < doneAt }
        val after = doneAt?.let { d -> rel.lastOrNull { it.timestamp > d } }
        if (before == null && after == null) return ProofResult(k, null, null, emptyList(), null,
            if (doneAt == null) "Run the test now to record the 'before' – then you can see the effect of the fix." else "No measurement from before; run it now to have a reference for next time.")
        if (after == null) return ProofResult(k, before, null, emptyList(), null,
            if (doneAt == null) "'Before' recorded ${Fmt.time(before!!.timestamp)}. Do the step, then run the test again." else "'Before' recorded. Run the test again now to see the effect.")
        if (before == null) return ProofResult(k, null, after, emptyList(), null, "Measured after the fix, but there is no 'before' to compare with.")
        val comps = BenchCompare.compare(before, after).filter { matches(k, it.key) && it.verdict != Verdict.INVALID }
        if (comps.isEmpty()) return ProofResult(k, before, after, comps, Verdict.INVALID, "The two runs measured different things (e.g. different apps); run it again.")
        val better = comps.count { it.verdict == Verdict.BETTER }; val worse = comps.count { it.verdict == Verdict.WORSE }
        val v = when { better > worse -> Verdict.BETTER; worse > better -> Verdict.WORSE; else -> Verdict.NOISE }
        val best = comps.maxByOrNull { kotlin.math.abs(it.deltaPct) }!!
        val s = when (v) {
            Verdict.BETTER -> "Improved: ${best.label} ${Fmt.d1(best.before)} → ${Fmt.d1(best.after)} ${best.unit} (${sign(best.deltaPct)}${Fmt.d1(best.deltaPct)} %)" + if (comps.size > 1) ", $better of ${comps.size} measurements better." else "."
            Verdict.WORSE -> "Worse after the change: ${best.label} ${sign(best.deltaPct)}${Fmt.d1(best.deltaPct)} %. Check the test conditions (temperature, charge) or undo the change from Reports."
            else -> "No measurable change (differences are within run-to-run noise). The fix may still help over days; re-test later."
        }
        return ProofResult(k, before, after, comps, v, s)
    }

    private fun sign(d: Double) = if (d > 0) "+" else ""
}
