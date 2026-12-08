package dev.a52s.perflab

import dev.a52s.perflab.bench.BenchCompare
import dev.a52s.perflab.bench.BenchMetric
import dev.a52s.perflab.bench.BenchRun
import dev.a52s.perflab.bench.Stats
import dev.a52s.perflab.bench.SustainedSample
import dev.a52s.perflab.bench.Verdict
import dev.a52s.perflab.data.ChangeEntry
import dev.a52s.perflab.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchTest {
    @Test fun stats() {
        assertEquals(2.0, Stats.median(listOf(3.0, 1.0, 2.0)), 1e-9)
        assertEquals(2.5, Stats.median(listOf(1.0, 2.0, 3.0, 4.0)), 1e-9)
        assertEquals(0.0, Stats.cv(listOf(5.0, 5.0, 5.0)), 1e-9)
        assertEquals(0.1, Stats.cv(listOf(90.0, 100.0, 110.0)), 1e-9)
        assertEquals(99.01, Stats.percentile((1..100).map { it.toDouble() }, 99.0), 1e-9)
    }

    private fun run(id: String, vararg m: BenchMetric) = BenchRun(id, 0, id, emptyMap(), m.toList(), emptyList())

    @Test fun compareDirectionsAndNoise() {
        val a = run("a", BenchMetric("cpu", "CPU", 100.0, "u/s", true, 0.01), BenchMetric("lat", "Latency", 10.0, "ms", false, 0.01),
            BenchMetric("x", "X", 100.0, "u", true, 0.08), BenchMetric("r", "Read", 900.0, "MB/s", true, valid = false))
        val b = run("b", BenchMetric("cpu", "CPU", 120.0, "u/s", true, 0.01), BenchMetric("lat", "Latency", 12.0, "ms", false, 0.01),
            BenchMetric("x", "X", 110.0, "u", true, 0.02), BenchMetric("r", "Read", 950.0, "MB/s", true))
        val c = BenchCompare.compare(a, b).associateBy { it.key }
        assertEquals(Verdict.BETTER, c["cpu"]!!.verdict)
        assertEquals(Verdict.WORSE, c["lat"]!!.verdict)          // latency went up → worse
        assertEquals(Verdict.NOISE, c["x"]!!.verdict)            // +10 % but CV 8 % → threshold 16 %
        assertEquals(16.0, c["x"]!!.noisePct, 1e-9)
        assertEquals(Verdict.INVALID, c["r"]!!.verdict)
    }

    @Test fun sustainedRatio() {
        val s = (1..30).map { SustainedSample(it * 10, if (it == 1) 1000.0 else 700.0, 35.0, 0, 0.5f) }
        assertEquals(0.7, BenchCompare.sustainedRatio(s)!!, 1e-9)
        assertNull(BenchCompare.sustainedRatio(s.take(2)))
    }

    @Test fun jsonRoundTrip() {
        val r = BenchRun("id1", 42, "before", mapOf("charging" to "false"), listOf(BenchMetric("cpu", "CPU", 1.5, "u", true, 0.02, true, "n")),
            listOf("warn"), listOf(SustainedSample(10, 5.0, null, 1, 0.3f)))
        val back = Store.benchFromJson(Store.benchToJson(r))
        assertEquals(r.copy(sustained = r.sustained), back.copy())
        val c = ChangeEntry("c1", 1, "t", "global/x", null, "0.5", "settings put global x 0.5", "settings delete global x", "applied", "out")
        assertEquals(c, Store.changeFromJson(Store.changeToJson(c)))
    }
}
