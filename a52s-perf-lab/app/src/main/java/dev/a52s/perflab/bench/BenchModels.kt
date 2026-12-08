package dev.a52s.perflab.bench

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

data class BenchMetric(
    val key: String,
    val label: String,
    val value: Double,
    val unit: String,
    val higherIsBetter: Boolean,
    val cv: Double? = null,       // coefficient of variation across repetitions (0.03 = 3 %)
    val valid: Boolean = true,
    val note: String? = null,
)

data class SustainedSample(val tSec: Int, val score: Double, val batteryTempC: Double?, val thermalStatus: Int?, val headroom: Float?)

data class BenchRun(
    val id: String,
    val timestamp: Long,
    val label: String,
    val conditions: Map<String, String>,
    val metrics: List<BenchMetric>,
    val warnings: List<String>,
    val sustained: List<SustainedSample> = emptyList(),
)

object Stats {
    fun median(v: List<Double>): Double {
        if (v.isEmpty()) return Double.NaN
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    fun mean(v: List<Double>) = if (v.isEmpty()) Double.NaN else v.sum() / v.size

    fun cv(v: List<Double>): Double {
        if (v.size < 2) return 0.0
        val m = mean(v)
        if (m == 0.0) return 0.0
        val sd = sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
        return sd / m
    }

    fun percentile(v: List<Double>, p: Double): Double {
        if (v.isEmpty()) return Double.NaN
        val s = v.sorted()
        val idx = ((p / 100.0) * (s.size - 1)).coerceIn(0.0, (s.size - 1).toDouble())
        val lo = idx.toInt()
        val hi = minOf(lo + 1, s.size - 1)
        return s[lo] + (s[hi] - s[lo]) * (idx - lo)
    }
}

enum class Verdict(val label: String) { BETTER("better"), WORSE("worse"), NOISE("within noise"), INVALID("not comparable") }

data class Comparison(val key: String, val label: String, val unit: String, val before: Double, val after: Double, val deltaPct: Double, val noisePct: Double, val verdict: Verdict)

object BenchCompare {
    /** Minimum change that counts as real: 5 %, or twice the larger run-to-run variation. */
    fun noiseThresholdPct(a: BenchMetric, b: BenchMetric): Double = max(5.0, 2 * 100 * max(a.cv ?: 0.0, b.cv ?: 0.0))

    fun compare(before: BenchRun, after: BenchRun): List<Comparison> = after.metrics.mapNotNull { m ->
        val o = before.metrics.firstOrNull { it.key == m.key } ?: return@mapNotNull null
        val delta = if (o.value == 0.0) 0.0 else (m.value - o.value) / abs(o.value) * 100
        val noise = noiseThresholdPct(o, m)
        val verdict = when {
            !o.valid || !m.valid -> Verdict.INVALID
            abs(delta) < noise -> Verdict.NOISE
            (delta > 0) == m.higherIsBetter -> Verdict.BETTER
            else -> Verdict.WORSE
        }
        Comparison(m.key, m.label, m.unit, o.value, m.value, delta, noise, verdict)
    }

    /** Sustained ratio: mean of the last minute ÷ first window. 1.0 = no throttling. */
    fun sustainedRatio(samples: List<SustainedSample>): Double? {
        if (samples.size < 3) return null
        val first = samples.first().score
        val lastT = samples.last().tSec
        val tail = samples.filter { it.tSec > lastT - 60 }.map { it.score }
        return if (first <= 0) null else Stats.mean(tail) / first
    }
}
