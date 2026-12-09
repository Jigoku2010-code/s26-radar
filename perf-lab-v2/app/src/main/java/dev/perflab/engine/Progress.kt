package dev.perflab.engine

/** What you did about one plan step, and what the measurements say since. Stored on the phone only. */
data class StepProgress(
    val id: String,
    val title: String,
    val firstSeen: Long,
    /** "Now" text when the step first appeared – the before picture. */
    val beforeNow: String,
    val lastNow: String = beforeNow,
    /** Sub-steps you ticked (index into Finding.steps). */
    val checked: Set<Int> = emptySet(),
    val doneAt: Long? = null,
    /** "you" (ticked/marked) or "app" (the app ran the fix for you). */
    val doneBy: String? = null,
    /** When a later analysis no longer found the problem. */
    val resolvedAt: Long? = null,
    val afterNow: String? = null,
    /** Came back after having been fixed. */
    val regressions: Int = 0,
)

enum class StepStatus(val label: String) {
    TODO("To do"),
    STARTED("In progress"),
    DONE_WAITING("Done – waiting for proof"),
    STILL_THERE("Done, but still measured"),
    VERIFIED("Fixed ✓ confirmed"),
}

object ProgressLogic {
    const val PROOF_WINDOW_MS = 48 * 3_600_000L

    /**
     * Reconciles stored progress with a new analysis.
     * A step counts as fixed only when the new analysis could actually check it (it is not "not determined"),
     * so disconnecting Shizuku never turns open steps into fake successes.
     * Returns the new map and the titles of steps that just became verified.
     */
    fun update(old: Map<String, StepProgress>, v: VerdictReport, canCheckMissing: Boolean, now: Long): Pair<Map<String, StepProgress>, List<String>> {
        val out = old.toMutableMap()
        val newlyFixed = ArrayList<String>()
        val planIds = v.plan.map { it.id }.toSet()
        for (x in v.plan) {
            val p = out[x.id]
            out[x.id] = when {
                p == null -> StepProgress(x.id, x.title, now, x.now)
                p.resolvedAt != null -> StepProgress(x.id, x.title, now, x.now, regressions = p.regressions + 1)
                else -> p.copy(title = x.title, lastNow = x.now)
            }
        }
        for ((id, p) in old) {
            if (id in planIds || p.resolvedAt != null) continue
            val cur = v.findings.firstOrNull { it.id == id }
            val checkable = if (cur != null) cur.fix != Fix.UNKNOWN else canCheckMissing
            if (!checkable) continue
            out[id] = p.copy(resolvedAt = now, afterNow = cur?.now ?: "no longer detected")
            newlyFixed += p.title
        }
        return out to newlyFixed
    }

    fun status(p: StepProgress?, now: Long): StepStatus = when {
        p == null -> StepStatus.TODO
        p.resolvedAt != null -> StepStatus.VERIFIED
        p.doneAt != null -> if (now - p.doneAt > PROOF_WINDOW_MS) StepStatus.STILL_THERE else StepStatus.DONE_WAITING
        p.checked.isNotEmpty() -> StepStatus.STARTED
        else -> StepStatus.TODO
    }

    fun toggle(p: StepProgress, index: Int, total: Int, now: Long): StepProgress {
        val c = if (index in p.checked) p.checked - index else p.checked + index
        val all = total > 0 && c.size >= total
        return p.copy(checked = c, doneAt = if (all) p.doneAt ?: now else null, doneBy = if (all) p.doneBy ?: "you" else null)
    }

    fun markDone(p: StepProgress, done: Boolean, by: String, now: Long): StepProgress =
        if (done) p.copy(doneAt = p.doneAt ?: now, doneBy = p.doneBy ?: by) else p.copy(doneAt = null, doneBy = null, checked = emptySet())
}
