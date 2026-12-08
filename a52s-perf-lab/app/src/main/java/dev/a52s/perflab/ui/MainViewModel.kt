package dev.a52s.perflab.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.a52s.perflab.bench.BenchOptions
import dev.a52s.perflab.bench.BenchRun
import dev.a52s.perflab.bench.Benchmark
import dev.a52s.perflab.bench.FrameStats
import dev.a52s.perflab.bench.Progress
import dev.a52s.perflab.data.Actions
import dev.a52s.perflab.data.ChangeEntry
import dev.a52s.perflab.data.DiagRecord
import dev.a52s.perflab.data.Store
import dev.a52s.perflab.diag.Collector
import dev.a52s.perflab.diag.Facts
import dev.a52s.perflab.diag.Parsers
import dev.a52s.perflab.diag.PrivilegedProbe
import dev.a52s.perflab.engine.Engine
import dev.a52s.perflab.model.OptAction
import dev.a52s.perflab.model.Recommendation
import dev.a52s.perflab.model.Section
import dev.a52s.perflab.privileged.Privileged
import dev.a52s.perflab.privileged.ShizukuState
import dev.a52s.perflab.report.ReportBuilder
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

    /** Set by the Benchmark screen while it is visible, so the UI test measures real frames. */
    @Volatile var frameProbe: (suspend (Long) -> FrameStats?)? = null

    init {
        _ui.update { it.copy(benchmarks = store.benchmarks(), baselineId = store.baselineId, changes = store.changes(), history = store.diagnostics()) }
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
                val priv = if (ready) PrivilegedProbe.collect(ctx, Runtime.getRuntime().availableProcessors(), launcher) else null
                val (facts, sections) = collector.collect(priv, priv != null)
                val recs = Engine.analyse(facts, store.benchmarks())
                val md = ReportBuilder.markdown(facts, sections, recs, store.benchmarks(), store.baselineId, store.changes())
                store.addDiagnostic(DiagRecord(facts.timestamp, ReportBuilder.summary(facts), md))
                Triple(facts, sections, recs)
            }
            _ui.update { it.copy(loading = false, facts = result.first, sections = result.second, recommendations = result.third, history = store.diagnostics()) }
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
                _ui.value.facts?.let { f -> _ui.update { it.copy(recommendations = Engine.analyse(f, store.benchmarks())) } }
            } catch (e: kotlinx.coroutines.CancellationException) {
                _ui.update { it.copy(message = "Benchmark cancelled") }
            } finally {
                _ui.update { it.copy(benchProgress = null) }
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

    fun perform(action: OptAction) {
        viewModelScope.launch {
            _ui.update { it.copy(busyAction = actionLabel(action)) }
            val entry: ChangeEntry? = try {
                when (action) {
                    is OptAction.SetGlobalSetting -> actions.setGlobal(action.key, action.value, action.label)
                    is OptAction.DisablePackage -> actions.disablePackage(action.pkg, action.label)
                    OptAction.RunBackgroundDexopt -> actions.backgroundDexopt()
                    OptAction.TrimAllCaches -> actions.trimCaches()
                    else -> null
                }
            } catch (t: Throwable) {
                _ui.update { it.copy(message = t.message) }; null
            }
            _ui.update { it.copy(busyAction = null, changes = store.changes(), message = entry?.let { e -> "${e.title}: ${e.status}" } ?: it.message) }
            if (entry?.status == "applied") refresh()
        }
    }

    private fun actionLabel(a: OptAction) = when (a) {
        is OptAction.SetGlobalSetting -> a.label
        is OptAction.DisablePackage -> a.label
        OptAction.RunBackgroundDexopt -> "ART optimisation running (can take 5–30 min)…"
        OptAction.TrimAllCaches -> "Clearing caches…"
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
        return ReportBuilder.markdown(f, s.sections, s.recommendations, s.benchmarks, s.baselineId, s.changes)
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
