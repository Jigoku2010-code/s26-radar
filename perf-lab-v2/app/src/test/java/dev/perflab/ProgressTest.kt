package dev.perflab

import dev.perflab.bench.BenchMetric
import dev.perflab.bench.BenchRun
import dev.perflab.bench.Verdict
import dev.perflab.engine.Finding
import dev.perflab.engine.Fix
import dev.perflab.engine.Impact
import dev.perflab.engine.Proof
import dev.perflab.engine.ProgressLogic
import dev.perflab.engine.StepStatus
import dev.perflab.engine.TestKind
import dev.perflab.engine.VerdictReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressTest {
    private fun fnd(id: String, fix: Fix, now: String = "x") = Finding(id, "A", "Title $id", fix, if (fix == Fix.NOT_A_CAUSE) Impact.NONE else Impact.MEDIUM, null, now, "why", steps = listOf("a", "b"))
    private fun rep(vararg f: Finding) = VerdictReport("h", null, f.toList(), emptyList(), null, 0)
    private val h = 3_600_000L

    @Test fun stepLifecycleTodoDoneVerified() {
        var (m, fixed) = ProgressLogic.update(emptyMap(), rep(fnd("maintenance", Fix.FIXABLE, "never")), true, 0)
        assertEquals(StepStatus.TODO, ProgressLogic.status(m["maintenance"], 0))
        assertTrue(fixed.isEmpty())
        // tick one of two sub-steps -> started; both -> done
        var p = ProgressLogic.toggle(m.getValue("maintenance"), 0, 2, 10)
        assertEquals(StepStatus.STARTED, ProgressLogic.status(p, 10))
        p = ProgressLogic.toggle(p, 1, 2, 20)
        assertEquals(StepStatus.DONE_WAITING, ProgressLogic.status(p, 20))
        // still measured after the proof window -> flagged
        assertEquals(StepStatus.STILL_THERE, ProgressLogic.status(p, 20 + 49 * h))
        // next analysis no longer finds it -> verified with before/after
        val r = ProgressLogic.update(mapOf("maintenance" to p), rep(fnd("maintenance", Fix.NOT_A_CAUSE, "yesterday")), true, 30)
        m = r.first; fixed = r.second
        assertEquals(StepStatus.VERIFIED, ProgressLogic.status(m["maintenance"], 30))
        assertEquals("never", m.getValue("maintenance").beforeNow)
        assertEquals("yesterday", m.getValue("maintenance").afterNow)
        assertEquals(listOf("Title maintenance"), fixed)
    }

    @Test fun notDeterminedNeverCountsAsFixed() {
        val (m, _) = ProgressLogic.update(emptyMap(), rep(fnd("background", Fix.FIXABLE)), true, 0)
        // Shizuku disconnected: the finding becomes "not determined" -> must stay open
        val (m2, fixed) = ProgressLogic.update(m, rep(fnd("background", Fix.UNKNOWN)), false, 10)
        assertNull(m2.getValue("background").resolvedAt)
        assertTrue(fixed.isEmpty())
        // finding missing entirely without deep data -> also stays open
        val (m3, _) = ProgressLogic.update(m, rep(), false, 10)
        assertNull(m3.getValue("background").resolvedAt)
    }

    @Test fun regressionReopensStep() {
        val (m, _) = ProgressLogic.update(emptyMap(), rep(fnd("uptime", Fix.FIXABLE)), true, 0)
        val (m2, _) = ProgressLogic.update(m, rep(fnd("uptime", Fix.NOT_A_CAUSE)), true, 10)
        val (m3, _) = ProgressLogic.update(m2, rep(fnd("uptime", Fix.FIXABLE)), true, 20)
        assertEquals(StepStatus.TODO, ProgressLogic.status(m3["uptime"], 20))
        assertEquals(1, m3.getValue("uptime").regressions)
    }

    private fun run(ts: Long, p99: Double, cv: Double = 0.02) = BenchRun("r$ts", ts, "", emptyMap(),
        listOf(BenchMetric("io_rand_write_p99", "Storage sync-write latency p99", p99, "ms", false, cv)), emptyList())

    @Test fun proofComparesBeforeAndAfterTheStep() {
        val none = Proof.evaluate(TestKind.STORAGE, emptyList(), null)
        assertNull(none.before)
        val waiting = Proof.evaluate(TestKind.STORAGE, listOf(run(10, 40.0)), 100)
        assertNull(waiting.after)
        val better = Proof.evaluate(TestKind.STORAGE, listOf(run(10, 40.0), run(200, 20.0)), 100)
        assertEquals(Verdict.BETTER, better.verdict)
        assertTrue(better.summary.startsWith("Improved"))
        val noise = Proof.evaluate(TestKind.STORAGE, listOf(run(10, 40.0), run(200, 39.0)), 100)
        assertEquals(Verdict.NOISE, noise.verdict)
    }
}
