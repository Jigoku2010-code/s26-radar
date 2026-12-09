package dev.perflab.data

import android.content.Context
import dev.perflab.bench.BenchMetric
import dev.perflab.bench.BenchRun
import dev.perflab.bench.SustainedSample
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A recorded system change. Every change the app makes is written here before it is applied. */
data class ChangeEntry(
    val id: String,
    val timestamp: Long,
    val title: String,
    val target: String,
    val oldValue: String?,
    val newValue: String?,
    val applyCommand: String,
    val rollbackCommand: String?,   // null = irreversible
    val status: String,             // applied | failed | rolled_back
    val output: String = "",
)

data class DiagRecord(val timestamp: Long, val summary: Map<String, String>, val reportMarkdown: String)

/** Small JSON files in the app's private storage. No network access, nothing leaves the phone unless you export it. */
class Store(ctx: Context) {
    private val dir = File(ctx.filesDir, "store").apply { mkdirs() }
    private val benchFile = File(dir, "benchmarks.json")
    private val changeFile = File(dir, "changes.json")
    private val diagFile = File(dir, "diagnostics.json")
    private val prefsFile = File(dir, "prefs.json")

    private fun readArray(f: File): JSONArray = try { if (f.exists()) JSONArray(f.readText()) else JSONArray() } catch (_: Throwable) { JSONArray() }
    private fun write(f: File, text: String) { val tmp = File(f.path + ".tmp"); tmp.writeText(text); tmp.renameTo(f) }

    // ---- benchmarks
    @Synchronized fun benchmarks(): List<BenchRun> = readArray(benchFile).let { a -> (0 until a.length()).mapNotNull { runCatching { benchFromJson(a.getJSONObject(it)) }.getOrNull() } }
    @Synchronized fun addBenchmark(r: BenchRun) { val a = readArray(benchFile); a.put(benchToJson(r)); write(benchFile, a.toString()) }
    @Synchronized fun deleteBenchmark(id: String) { write(benchFile, JSONArray(benchmarks().filter { it.id != id }.map { benchToJson(it) }).toString()) }

    var baselineId: String?
        get() = prefs().optString("baseline").ifBlank { null }
        set(v) { val p = prefs(); p.put("baseline", v ?: ""); write(prefsFile, p.toString()) }

    /** Purchase date the user entered (ms epoch), used for "then vs now". */
    var purchaseTime: Long?
        get() = prefs().optLong("purchase", 0L).takeIf { it > 0 }
        set(v) { val p = prefs(); p.put("purchase", v ?: 0L); write(prefsFile, p.toString()) }

    /** system_server memory samples, to compare against the size right after a restart. */
    @Synchronized fun sysSamples(): List<dev.perflab.engine.SysSample> {
        val a = prefs().optJSONArray("sys") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { dev.perflab.engine.SysSample(it.getLong("ts"), it.getLong("up"), it.getLong("kb")) } }
    }
    @Synchronized fun addSysSample(s: dev.perflab.engine.SysSample) {
        val list = (sysSamples() + s).takeLast(60)
        val p = prefs(); p.put("sys", JSONArray(list.map { JSONObject().put("ts", it.ts).put("up", it.uptimeMs).put("kb", it.systemServerKb) })); write(prefsFile, p.toString())
    }

    // ---- plan progress (what you did, what was confirmed fixed)
    private val progressFile = File(dir, "progress.json")
    @Synchronized fun progress(): Map<String, dev.perflab.engine.StepProgress> {
        val o = try { if (progressFile.exists()) JSONObject(progressFile.readText()) else JSONObject() } catch (_: Throwable) { JSONObject() }
        return o.keys().asSequence().mapNotNull { k -> runCatching { progressFromJson(o.getJSONObject(k)) }.getOrNull() }.associateBy { it.id }
    }
    @Synchronized fun saveProgress(m: Map<String, dev.perflab.engine.StepProgress>) {
        val o = JSONObject(); m.values.forEach { o.put(it.id, progressToJson(it)) }; write(progressFile, o.toString())
    }

    private fun prefs(): JSONObject = try { if (prefsFile.exists()) JSONObject(prefsFile.readText()) else JSONObject() } catch (_: Throwable) { JSONObject() }

    // ---- change log
    @Synchronized fun changes(): List<ChangeEntry> = readArray(changeFile).let { a -> (0 until a.length()).map { changeFromJson(a.getJSONObject(it)) } }
    @Synchronized fun upsertChange(c: ChangeEntry) {
        val list = changes().filter { it.id != c.id } + c
        write(changeFile, JSONArray(list.map { changeToJson(it) }).toString())
    }

    // ---- diagnostic history
    @Synchronized fun diagnostics(): List<DiagRecord> = readArray(diagFile).let { a ->
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val s = o.getJSONObject("summary")
            DiagRecord(o.getLong("ts"), s.keys().asSequence().associateWith { s.getString(it) }, o.optString("md"))
        }
    }
    @Synchronized fun addDiagnostic(r: DiagRecord) {
        val a = readArray(diagFile)
        a.put(JSONObject().put("ts", r.timestamp).put("summary", JSONObject(r.summary)).put("md", r.reportMarkdown))
        // keep the last 30 snapshots
        val trimmed = JSONArray(); val start = maxOf(0, a.length() - 30)
        for (i in start until a.length()) trimmed.put(a.get(i))
        write(diagFile, trimmed.toString())
    }

    companion object {
        private fun JSONObject.optLongOrNull(k: String) = if (has(k) && !isNull(k)) getLong(k) else null
        fun progressToJson(p: dev.perflab.engine.StepProgress): JSONObject = JSONObject().put("id", p.id).put("title", p.title).put("first", p.firstSeen)
            .put("before", p.beforeNow).put("last", p.lastNow).put("checked", JSONArray(p.checked.toList()))
            .put("done", p.doneAt ?: JSONObject.NULL).put("by", p.doneBy ?: JSONObject.NULL)
            .put("resolved", p.resolvedAt ?: JSONObject.NULL).put("after", p.afterNow ?: JSONObject.NULL).put("reg", p.regressions)
        fun progressFromJson(o: JSONObject): dev.perflab.engine.StepProgress {
            val c = o.optJSONArray("checked") ?: JSONArray()
            return dev.perflab.engine.StepProgress(o.getString("id"), o.getString("title"), o.getLong("first"), o.getString("before"), o.optString("last", o.getString("before")),
                (0 until c.length()).map { c.getInt(it) }.toSet(), o.optLongOrNull("done"), if (o.isNull("by")) null else o.optString("by"),
                o.optLongOrNull("resolved"), if (o.isNull("after")) null else o.optString("after"), o.optInt("reg", 0))
        }

        fun benchToJson(r: BenchRun): JSONObject = JSONObject()
            .put("id", r.id).put("ts", r.timestamp).put("label", r.label)
            .put("conditions", JSONObject(r.conditions as Map<*, *>))
            .put("warnings", JSONArray(r.warnings))
            .put("metrics", JSONArray(r.metrics.map { m ->
                JSONObject().put("key", m.key).put("label", m.label).put("value", m.value).put("unit", m.unit)
                    .put("hib", m.higherIsBetter).put("cv", m.cv ?: JSONObject.NULL).put("valid", m.valid).put("note", m.note ?: JSONObject.NULL)
            }))
            .put("sustained", JSONArray(r.sustained.map { s ->
                JSONObject().put("t", s.tSec).put("score", s.score).put("temp", s.batteryTempC ?: JSONObject.NULL)
                    .put("ts", s.thermalStatus ?: JSONObject.NULL).put("hr", s.headroom?.toDouble() ?: JSONObject.NULL)
            }))

        fun benchFromJson(o: JSONObject): BenchRun {
            val c = o.getJSONObject("conditions")
            val m = o.getJSONArray("metrics")
            val w = o.optJSONArray("warnings") ?: JSONArray()
            val s = o.optJSONArray("sustained") ?: JSONArray()
            return BenchRun(
                id = o.getString("id"), timestamp = o.getLong("ts"), label = o.optString("label"),
                conditions = c.keys().asSequence().associateWith { c.getString(it) },
                metrics = (0 until m.length()).map { i ->
                    val x = m.getJSONObject(i)
                    BenchMetric(x.getString("key"), x.getString("label"), x.getDouble("value"), x.getString("unit"), x.getBoolean("hib"),
                        if (x.isNull("cv")) null else x.getDouble("cv"), x.optBoolean("valid", true), if (x.isNull("note")) null else x.getString("note"))
                },
                warnings = (0 until w.length()).map { w.getString(it) },
                sustained = (0 until s.length()).map { i ->
                    val x = s.getJSONObject(i)
                    SustainedSample(x.getInt("t"), x.getDouble("score"), if (x.isNull("temp")) null else x.getDouble("temp"),
                        if (x.isNull("ts")) null else x.getInt("ts"), if (x.isNull("hr")) null else x.getDouble("hr").toFloat())
                },
            )
        }

        fun changeToJson(c: ChangeEntry): JSONObject = JSONObject().put("id", c.id).put("ts", c.timestamp).put("title", c.title)
            .put("target", c.target).put("old", c.oldValue ?: JSONObject.NULL).put("new", c.newValue ?: JSONObject.NULL)
            .put("apply", c.applyCommand).put("rollback", c.rollbackCommand ?: JSONObject.NULL).put("status", c.status).put("output", c.output)

        fun changeFromJson(o: JSONObject) = ChangeEntry(
            o.getString("id"), o.getLong("ts"), o.getString("title"), o.getString("target"),
            if (o.isNull("old")) null else o.getString("old"), if (o.isNull("new")) null else o.getString("new"),
            o.getString("apply"), if (o.isNull("rollback")) null else o.getString("rollback"), o.getString("status"), o.optString("output"),
        )
    }
}
