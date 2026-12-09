package dev.perflab.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.perflab.bench.BenchOptions
import dev.perflab.bench.BenchRun
import dev.perflab.bench.Benchmark
import dev.perflab.bench.FrameStats
import dev.perflab.bench.Progress
import dev.perflab.data.Actions
import dev.perflab.data.ChangeEntry
import dev.perflab.data.DiagRecord
import dev.perflab.data.Store
import dev.perflab.diag.Collector
import dev.perflab.diag.Facts
import dev.perflab.diag.Parsers
import dev.perflab.diag.PrivilegedProbe
import dev.perflab.diag.DeepProbe
import dev.perflab.engine.SysSample
import dev.perflab.engine.VerdictEngine
import dev.perflab.engine.VerdictReport
import dev.perflab.engine.Engine
import dev.perflab.model.OptAction
import dev.perflab.model.Recommendation
import dev.perflab.model.Section
import dev.perflab.privileged.Privileged
import dev.perflab.privileged.ShizukuState
import dev.perflab.report.ReportBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class UiState(
    val loading: Boolean = false,
    val facts: Facts? = null,
    val sections: List<Section> = emptyList(),
    val recommendations: List<Recommendation> = emptyList(),
    val benchmarks: List<BenchRun> = emptyList(),
    val baselineId: String? = null,
    val changes: List<ChangeEntry> = emptyList(),
    val history: List<DiagRecord> = emptyList(),
    val benchProgress: Progress? = null,
    val busyAction: String? = null,
    val message: String? = null,
    val launcherTest: Parsers.GfxStats? = null,
    val launcherTestRunning: Boolean = false,
    val verdict: dev.perflab.engine.VerdictReport? = null,
    val purchaseTime: Long? = null,
    val progress: Map<String, dev.perflab.engine.StepProgress> = emptyMap(),
    /** The plan step whose proof test is running (so the Plan can show progress there). */
    val testingFor: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    @Suppress("StaticFieldLeak") // application context, not an Activity
    private val ctx = app.applicationContext
    private val store = Store(ctx)
    private val actions = Actions(ctx, store)
    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui
    val shizuku: StateFlow<ShizukuState> = Privileged.state
    private var benchJob: Job? = null
    @Volatile private var verdictCache: VerdictReport? = null

    private fun reanalyse() {
        val f = _ui.value.facts ?: return
        val b = store.benchmarks()
        val v = VerdictEngine.analyse(f, b, store.sysSamples(), store.purchaseTime)
        _ui.update { it.copy(recommendations = Engine.analyse(f, b), verdict = v, purchaseTime = store.purchaseTime) }
        track(v, f)
    }

    /** Reconcile plan progress with the latest analysis and announce what was confirmed fixed. */
    private fun track(v: VerdictReport, f: Facts) {
        val (m, fixed) = dev.perflab.engine.ProgressLogic.update(store.progress(), v, f.privileged?.deep != null, System.currentTimeMillis())
        store.saveProgress(m)
        _ui.update { it.copy(progress = m, message = if (fixed.isNotEmpty()) "✓ Confirmed fixed: " + fixed.joinToString("; ") else it.message) }
    }

    private fun editProgress(id: String, change: (dev.perflab.engine.StepProgress) -> dev.perflab.engine.StepProgress) {
        val m = store.progress().toMutableMap()
        val cur = m[id] ?: _ui.value.verdict?.findings?.firstOrNull { it.id == id }?.let { dev.perflab.engine.StepProgress(id, it.title, System.currentTimeMillis(), it.now) } ?: return
        m[id] = change(cur)
        store.saveProgress(m)
        _ui.update { it.copy(progress = m) }
    }

    fun toggleSubstep(id: String, index: Int, total: Int) = editProgress(id) { dev.perflab.engine.ProgressLogic.toggle(it, index, total, System.currentTimeMillis()) }
    fun markDone(id: String, done: Boolean) {
        editProgress(id) { dev.perflab.engine.ProgressLogic.markDone(it, done, "you", System.currentTimeMillis()) }
        if (done) _ui.update { it.copy(message = "Marked done. The app checks it at every analysis and confirms it when the measurement changes.") }
    }

    /** Run the test that proves a plan step, labelled so before/after is obvious in the history. */
    fun runProof(findingId: String, kind: dev.perflab.engine.TestKind) {
        val f = _ui.value.facts ?: return
        val done = store.progress()[findingId]?.doneAt != null
        val top = Benchmark.topApps(f, ctx.packageName)
        _ui.update { it.copy(testingFor = findingId) }
        runBenchmark(dev.perflab.engine.Proof.options(kind, top, "${kind.title} – ${if (done) "after" else "before"}"))
    }

    fun setPurchaseTime(t: Long?) { store.purchaseTime = t; reanalyse() }

    /** Set by the Benchmark screen while it is visible, so the UI test measures real frames. */
    @Volatile var frameProbe: (suspend (Long) -> FrameStats?)? = null

    init {
        _ui.update { it.copy(benchmarks = store.benchmarks(), baselineId = store.baselineId, changes = store.changes(), history = store.diagnostics(), purchaseTime = store.purchaseTime, progress = store.progress()) }
        refresh()
    }

    fun refresh() {
        if (_ui.value.loading) return
        _ui.update { it.copy(loading = true) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                Privileged.refresh()
                val collector = Collector(ctx)
                val ready = Privileged.state.value == ShizukuState.READY
                val launcher = ctx.packageManager.resolveActivity(
                    android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0,
                )?.activityInfo?.packageName
                val priv = if (ready) PrivilegedProbe.collect(ctx, Runtime.getRuntime().availableProcessors(), launcher)
                    ?.copy(deep = runCatching { DeepProbe.collect(ctx) }.getOrNull()) else null
                val (facts, sections) = collector.collect(priv, priv != null)
                priv?.topMemory?.firstOrNull { it.name == "system" || it.name == "system_server" }?.let {
                    store.addSysSample(SysSample(facts.timestamp, facts.uptimeMs, it.pssKb))
                }
                val recs = Engine.analyse(facts, store.benchmarks())
                verdictCache = VerdictEngine.analyse(facts, store.benchmarks(), store.sysSamples(), store.purchaseTime)
                val md = ReportBuilder.markdown(facts, sections, recs, store.benchmarks(), store.baselineId, store.changes(), verdictCache)
                store.addDiagnostic(DiagRecord(facts.timestamp, ReportBuilder.summary(facts), md))
                Triple(facts, sections, recs)
            }
            _ui.update { it.copy(loading = false, facts = result.first, sections = result.second, recommendations = result.third, history = store.diagnostics(), verdict = verdictCache, purchaseTime = store.purchaseTime) }
            verdictCache?.let { track(it, result.first) }
        }
    }

    fun runBenchmark(opt: BenchOptions) {
        if (benchJob?.isActive == true) return
        benchJob = viewModelScope.launch {
            _ui.update { it.copy(benchProgress = Progress("Starting…", 0f)) }
            try {
                val run = Benchmark(ctx) { ms -> frameProbe?.invoke(ms) }.run(opt) { p -> _ui.update { s -> s.copy(benchProgress = p) } }
                withContext(Dispatchers.IO) {
                    store.addBenchmark(run)
                    if (store.baselineId == null) store.baselineId = run.id
                }
                _ui.update { it.copy(benchmarks = store.benchmarks(), baselineId = store.baselineId, message = "Benchmark saved") }
                reanalyse()
            } catch (e: kotlinx.coroutines.CancellationException) {
                _ui.update { it.copy(message = "Benchmark cancelled") }
            } finally {
                _ui.update { it.copy(benchProgress = null, testingFor = null) }
            }
        }
    }

    fun cancelBenchmark() { benchJob?.cancel() }

    fun setBaseline(id: String) { store.baselineId = id; _ui.update { it.copy(baselineId = id) } }
    fun deleteRun(id: String) {
        store.deleteBenchmark(id)
        if (store.baselineId == id) store.baselineId = null
        _ui.update { it.copy(benchmarks = store.benchmarks(), baselineId = store.baselineId) }
    }

    fun perform(action: OptAction, forFinding: String? = null) {
        viewModelScope.launch {
            _ui.update { it.copy(busyAction = actionLabel(action)) }
            val entry: ChangeEntry? = try {
                when (action) {
                    is OptAction.SetGlobalSetting -> actions.setGlobal(action.key, action.value, action.label)
                    is OptAction.DisablePackage -> actions.disablePackage(action.pkg, action.label)
                    OptAction.RunBackgroundDexopt -> actions.backgroundDexopt()
                    OptAction.TrimAllCaches -> actions.trimCaches()
                    OptAction.RunIdleMaintenance -> actions.idleMaintenance()
                    is OptAction.SetFreezer -> actions.setFreezer(action.enabled)
                    is OptAction.ResetDebugProp -> actions.resetDebugProp(action.key)
                    else -> null
                }
            } catch (t: Throwable) {
                _ui.update { it.copy(message = t.message) }; null
            }
            _ui.update { it.copy(busyAction = null, changes = store.changes(), message = entry?.let { e -> "${e.title}: ${e.status}" } ?: it.message) }
            if (entry?.status == "applied") {
                forFinding?.let { id -> editProgress(id) { dev.perflab.engine.ProgressLogic.markDone(it, true, "app", System.currentTimeMillis()) } }
                refresh()
            }
        }
    }

    private fun actionLabel(a: OptAction) = when (a) {
        is OptAction.SetGlobalSetting -> a.label
        is OptAction.DisablePackage -> a.label
        OptAction.RunBackgroundDexopt -> "ART optimisation running (can take 5–30 min)…"
        OptAction.TrimAllCaches -> "Clearing caches…"
        OptAction.RunIdleMaintenance -> "Starting storage maintenance…"
        else -> "Working…"
    }

    fun rollback(entry: ChangeEntry) {
        viewModelScope.launch {
            val r = actions.rollback(entry)
            _ui.update { it.copy(changes = store.changes(), message = "Rollback: ${r.status}") }
            refresh()
        }
    }

    fun startLauncherTest() {
        viewModelScope.launch {
            PrivilegedProbe.resetLauncherGfx(ctx, _ui.value.facts?.defaultLauncher)
            _ui.update { it.copy(launcherTestRunning = true, launcherTest = null) }
        }
    }

    fun finishLauncherTest() {
        viewModelScope.launch {
            val g = PrivilegedProbe.readLauncherGfx(ctx, _ui.value.facts?.defaultLauncher)
            _ui.update { it.copy(launcherTestRunning = false, launcherTest = g, message = if (g == null) "No launcher frame data – is Shizuku connected?" else null) }
        }
    }

    fun consumeMessage() = _ui.update { it.copy(message = null) }

    fun reportMarkdown(): String {
        val s = _ui.value
        val f = s.facts ?: return "No diagnostic yet."
        return ReportBuilder.markdown(f, s.sections, s.recommendations, s.benchmarks, s.baselineId, s.changes, s.verdict)
    }

    fun reportJson(): String {
        val s = _ui.value
        val root = JSONObject()
        root.put("generated", System.currentTimeMillis())
        root.put("sections", JSONArray(s.sections.map { sec ->
            JSONObject().put("title", sec.title).put("metrics", JSONArray(sec.metrics.map { m ->
                JSONObject().put("label", m.label).put("value", m.value).put("kind", m.kind.name).put("note", m.note ?: JSONObject.NULL)
            }))
        }))
        root.put("recommendations", JSONArray(s.recommendations.map { r ->
            JSONObject().put("id", r.id).put("title", r.title).put("severity", r.severity.name).put("evidence", JSONArray(r.evidence))
        }))
        root.put("benchmarks", JSONArray(s.benchmarks.map { Store.benchToJson(it) }))
        root.put("changes", JSONArray(s.changes.map { Store.changeToJson(it) }))
        return root.toString(2)
    }
}
