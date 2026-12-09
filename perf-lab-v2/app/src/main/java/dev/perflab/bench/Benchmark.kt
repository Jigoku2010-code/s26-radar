package dev.perflab.bench

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import dev.perflab.diag.Collector
import dev.perflab.diag.Parsers
import dev.perflab.privileged.Privileged
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

data class BenchOptions(
    val cpu: Boolean = true,
    val memory: Boolean = true,
    val storage: Boolean = true,
    val ui: Boolean = true,
    val sustainedMinutes: Int = 0,      // 0 = skip
    val appLaunch: Boolean = false,     // requires Shizuku
    val label: String = "",
    val launchPackages: List<String> = emptyList(), // your most-used apps (from Usage Access), measured first
    val retention: Boolean = false,                 // multitasking retention test, requires Shizuku; opens your apps
    val batteryTest: Boolean = false,               // battery limiter test: run once above 60 % and once below 30 %
)

data class Progress(val message: String, val fraction: Float)

data class FrameStats(val frames: Int, val p50Ms: Double, val p95Ms: Double, val p99Ms: Double, val missedPct: Double, val refreshHz: Float)

/**
 * Repeatable benchmark. Design rules (see docs/ARCHITECTURE.md):
 *  - every CPU test is repeated and reported as median + coefficient of variation;
 *  - storage tests use fsync so they measure the flash, not RAM, and flag cache-inflated reads;
 *  - the sustained test runs for minutes to expose throttling that burst benchmarks hide;
 *  - test conditions (temperature, charge, power-saving, thermal state) are recorded with the result.
 */
class Benchmark(private val ctx: Context, private val frameProbe: suspend (Long) -> FrameStats?) {

    private val collector = Collector(ctx)

    suspend fun run(opt: BenchOptions, progress: (Progress) -> Unit): BenchRun = withContext(Dispatchers.Default) {
        val metrics = ArrayList<BenchMetric>()
        val warnings = ArrayList<String>()
        val bat = collector.battery()
        val thermal = collector.thermalStatus()
        val power = ctx.getSystemService(android.os.PowerManager::class.java)
        val conditions = linkedMapOf(
            "battery_temp_c" to (bat.tempC?.toString() ?: "?"),
            "battery_level" to (bat.level?.toString() ?: "?"),
            "charging" to bat.charging.toString(),
            "power_save" to power.isPowerSaveMode.toString(),
            "thermal_status" to (thermal?.toString() ?: "?"),
            "headroom" to (collector.thermalHeadroom()?.toString() ?: "?"),
            "uptime_min" to (android.os.SystemClock.elapsedRealtime() / 60000).toString(),
        )
        if (bat.charging) warnings += "Charging during the test: heat from charging lowers sustained scores. Unplug for comparable results."
        if (power.isPowerSaveMode) warnings += "Power saving mode is ON: CPU is capped, results are not comparable with normal mode."
        if ((bat.tempC ?: 0.0) >= 38.0) warnings += "Battery already at ${bat.tempC} °C before the test: let the phone cool to below 35 °C for comparable results."
        if ((thermal ?: 0) >= 2) warnings += "System reports thermal status ≥ moderate before starting."

        val steps = listOf(opt.cpu, opt.memory, opt.storage, opt.ui, opt.sustainedMinutes > 0, opt.appLaunch, opt.retention, opt.batteryTest).count { it }.coerceAtLeast(1)
        var step = 0
        fun p(msg: String) = progress(Progress(msg, step.toFloat() / steps))

        if (opt.cpu) {
            p("CPU: single-thread (3 × 3 s)")
            metrics += cpuSingle()
            p("CPU: all cores (3 × 4 s)")
            metrics += cpuMulti()
            step++
        }
        if (opt.memory) {
            p("Memory: bandwidth and latency")
            metrics += memory()
            step++
        }
        if (opt.storage) {
            p("Storage: sequential and random I/O with fsync")
            metrics += storage(warnings)
            step++
        }
        if (opt.ui) {
            p("UI: frame pacing for 6 s – keep this screen visible")
            frameProbe(6000)?.let { f ->
                metrics += BenchMetric("ui_p95", "UI frame time p95", f.p95Ms, "ms", false, note = "${f.frames} frames at ${f.refreshHz.toInt()} Hz")
                metrics += BenchMetric("ui_missed", "UI missed frames", f.missedPct, "%", false, note = "frames longer than 1.5 × refresh interval")
            } ?: warnings.add("UI frame test skipped: screen was not visible.")
            step++
        }
        var samples: List<SustainedSample> = emptyList()
        if (opt.sustainedMinutes > 0) {
            samples = sustained(opt.sustainedMinutes) { t -> progress(Progress("Sustained load: ${t}s / ${opt.sustainedMinutes * 60}s", (step + t / (opt.sustainedMinutes * 60f)) / steps)) }
            BenchCompare.sustainedRatio(samples)?.let {
                metrics += BenchMetric("sustained_ratio", "Sustained / initial performance", it * 100, "%", true, note = "last minute vs first 10 s")
            }
            samples.maxOfOrNull { it.batteryTempC ?: 0.0 }?.let { metrics += BenchMetric("sustained_max_temp", "Peak battery temperature under load", it, "°C", false) }
            step++
        }
        if (opt.appLaunch) {
            p("App cold-start times via Shizuku")
            metrics += appLaunch(opt.launchPackages, warnings)
            step++
        }
        if (opt.batteryTest) {
            p("Battery limiter test: idle, then all cores (≈30 s) – keep the phone unplugged")
            metrics += batteryTest(bat.charging, bat.level, warnings)
            step++
        }
        if (opt.retention) {
            p("Multitasking: opening your apps one after another")
            metrics += retention(opt.launchPackages, warnings)
            step++
        }
        progress(Progress("Done", 1f))
        BenchRun(UUID.randomUUID().toString(), System.currentTimeMillis(), opt.label.ifBlank { "Run" }, conditions, metrics, warnings, samples)
    }

    // ---------------- CPU ----------------

    /** One work unit: integer LCG + mixing, floating-point chain and a small sort (fits in L1/L2). */
    private fun unit(seed: Long, scratch: IntArray): Long {
        var x = seed
        var acc = 0L
        var f = 1.0001
        for (i in 0 until 60_000) {
            x = x * 6364136223846793005L + 1442695040888963407L
            acc += (x ushr 29) xor (acc shl 1)
            f = f * 1.0000001 + (x and 1023L).toDouble() * 1e-9
            if (f > 2.0) f -= 1.0
        }
        for (i in scratch.indices) { x = x * 6364136223846793005L + 1L; scratch[i] = (x ushr 33).toInt() }
        java.util.Arrays.sort(scratch)
        return acc + f.toBits() + scratch[scratch.size / 2]
    }

    private suspend fun unitsFor(ms: Long, seed: Long): Pair<Long, Long> {
        val scratch = IntArray(2048)
        var units = 0L
        var sink = 0L
        val start = System.nanoTime()
        val end = start + ms * 1_000_000
        while (System.nanoTime() < end) {
            sink += unit(seed + units, scratch)
            units++
            if (units % 16 == 0L) coroutineContext.ensureActive()
        }
        return units to sink
    }

    private suspend fun cpuSingle(): BenchMetric {
        unitsFor(1000, 1) // warm-up: JIT + frequency ramp
        val runs = (1..3).map { r -> unitsFor(3000, r.toLong()).first / 3.0 }
        return BenchMetric("cpu_single", "CPU single-thread", Stats.median(runs), "units/s", true, Stats.cv(runs))
    }

    private suspend fun multiOnce(ms: Long): Double = coroutineScope {
        val n = Runtime.getRuntime().availableProcessors()
        (0 until n).map { i -> async(Dispatchers.Default) { unitsFor(ms, i * 1000L).first } }.awaitAll().sum() / (ms / 1000.0)
    }

    private suspend fun cpuMulti(): BenchMetric {
        val runs = (1..3).map { multiOnce(4000).also { delay(1500) } }
        return BenchMetric("cpu_multi", "CPU all cores", Stats.median(runs), "units/s", true, Stats.cv(runs))
    }

    // ---------------- Memory ----------------

    private suspend fun memory(): List<BenchMetric> {
        val maxHeap = Runtime.getRuntime().maxMemory()
        val longs = if (maxHeap > 256L shl 20) 4 shl 20 else 1 shl 20 // 32 MB or 8 MB per array
        val a = LongArray(longs) { it.toLong() }
        val b = LongArray(longs)
        val bw = (1..3).map {
            val t0 = System.nanoTime()
            repeat(8) { System.arraycopy(a, 0, b, 0, longs); coroutineContext.ensureActive() }
            val sec = (System.nanoTime() - t0) / 1e9
            8.0 * longs * 8 * 2 / sec / 1e9 // read + write, GB/s
        }
        // Pointer chase over a random single cycle (Sattolo) defeats the prefetcher → DRAM latency.
        val n = if (maxHeap > 256L shl 20) 8 shl 20 else 2 shl 20
        val next = IntArray(n) { it }
        val rnd = Random(42)
        for (i in n - 1 downTo 1) { val j = rnd.nextInt(i); val t = next[i]; next[i] = next[j]; next[j] = t }
        val steps = 5_000_000
        val lat = (1..3).map {
            var idx = 0
            val t0 = System.nanoTime()
            for (s in 0 until steps) idx = next[idx]
            if (idx == -1) println() // keep result alive
            (System.nanoTime() - t0).toDouble() / steps
        }
        return listOf(
            BenchMetric("mem_bw", "Memory copy bandwidth", Stats.median(bw), "GB/s", true, Stats.cv(bw)),
            BenchMetric("mem_lat", "Memory random-access latency", Stats.median(lat), "ns", false, Stats.cv(lat), note = "${n * 4 / (1 shl 20)} MB working set"),
        )
    }

    // ---------------- Storage ----------------

    private fun oDirect(): Int? = try { OsConstants::class.java.getField("O_DIRECT").getInt(null) } catch (_: Throwable) { null }

    private suspend fun storage(warnings: MutableList<String>): List<BenchMetric> = withContext(Dispatchers.IO) {
        val dir = File(ctx.filesDir, "bench").apply { mkdirs() }
        @Suppress("UsableSpace") // a plain free-space guard before writing test files
        val free = dir.usableSpace
        if (free < 1L shl 30) {
            warnings += "Storage test skipped: less than 1 GB free."
            return@withContext emptyList()
        }
        val out = ArrayList<BenchMetric>()
        val seqFile = File(dir, "seq.bin")
        val randFile = File(dir, "rand.bin")
        try {
            // Sequential write 256 MB, 1 MB blocks, fsync before stopping the clock.
            val size = 256L shl 20
            val block = ByteArray(1 shl 20).also { Random(7).nextBytes(it) }
            var t0 = System.nanoTime()
            RandomAccessFile(seqFile, "rw").use { raf ->
                var w = 0L
                while (w < size) { raf.write(block); w += block.size; coroutineContext.ensureActive() }
                raf.fd.sync()
            }
            out += BenchMetric("io_seq_write", "Storage sequential write", size / 1e6 / ((System.nanoTime() - t0) / 1e9), "MB/s", true)

            // Random 4 KB writes, each followed by fdatasync: what SQLite/app databases do on every commit.
            val rsize = 64L shl 20
            RandomAccessFile(randFile, "rw").use { it.setLength(rsize); it.fd.sync() }
            val page = ByteArray(4096).also { Random(9).nextBytes(it) }
            val lat = ArrayList<Double>()
            val rnd = Random(11)
            RandomAccessFile(randFile, "rw").use { raf ->
                repeat(600) {
                    val off = rnd.nextLong(rsize / 4096) * 4096
                    val s = System.nanoTime()
                    raf.seek(off); raf.write(page); Os.fdatasync(raf.fd)
                    lat += (System.nanoTime() - s) / 1e6
                    if (it % 50 == 0) coroutineContext.ensureActive()
                }
            }
            out += BenchMetric("io_rand_write_iops", "Storage random 4K sync write", 1000.0 / Stats.mean(lat), "IOPS", true)
            out += BenchMetric("io_rand_write_p99", "Storage sync-write latency p99", Stats.percentile(lat, 99.0), "ms", false,
                note = "median ${"%.2f".format(Stats.median(lat))} ms")

            // Reads: try O_DIRECT to bypass the page cache. On f2fs with file-based encryption, older kernels
            // silently fall back to buffered I/O, so implausible speeds are marked invalid instead of reported.
            out += readTests(seqFile, warnings)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            warnings += "Storage test error: ${e.message}"
        } finally {
            seqFile.delete(); randFile.delete()
        }
        out
    }

    private fun readTests(seqFile: File, warnings: MutableList<String>): List<BenchMetric> {
        val od = oDirect()
        val flags = OsConstants.O_RDONLY or (od ?: 0)
        val out = ArrayList<BenchMetric>()
        val blk = 512 * 1024
        var fd = try { Os.open(seqFile.path, flags, 0) } catch (_: ErrnoException) { Os.open(seqFile.path, OsConstants.O_RDONLY, 0) }
        try {
            val buf = ByteBuffer.allocateDirect(blk + 4096)
            var align = 0
            if (od != null) {
                // Find a 4 KB-aligned start inside the direct buffer (Android only guarantees 8-byte alignment).
                align = -1
                for (offset in 0 until 4096 step 8) {
                    buf.clear(); buf.position(offset); buf.limit(offset + 4096)
                    try { Os.pread(fd, buf, 0); align = offset; break } catch (e: ErrnoException) { if (e.errno != OsConstants.EINVAL) throw e }
                }
            }
            val direct = od != null && align >= 0
            if (align < 0) {
                // No aligned buffer accepted: fall back to buffered reads on a normal descriptor.
                Os.close(fd)
                fd = Os.open(seqFile.path, OsConstants.O_RDONLY, 0)
                align = 0
            }
            val size = seqFile.length()
            var pos = 0L
            val t0 = System.nanoTime()
            while (pos < size) {
                buf.clear(); buf.position(align); buf.limit(align + blk)
                val n = Os.pread(fd, buf, pos)
                if (n <= 0) break
                pos += n
            }
            val mbps = size / 1e6 / ((System.nanoTime() - t0) / 1e9)
            val plausible = mbps < 1500 // UFS 2.x cannot exceed ~1.2 GB/s
            out += BenchMetric("io_seq_read", "Storage sequential read", mbps, "MB/s", true, valid = plausible,
                note = if (!plausible) "served from RAM cache – invalid" else if (direct) "O_DIRECT" else "buffered (may include cache)")
            if (!plausible) warnings += "Sequential read was served from the page cache (O_DIRECT not honoured by this filesystem); the read figure is excluded from comparisons."
        } finally { Os.close(fd) }
        return out
    }

    // ---------------- Sustained ----------------

    private suspend fun sustained(minutes: Int, tick: (Int) -> Unit): List<SustainedSample> {
        val samples = ArrayList<SustainedSample>()
        val total = minutes * 60
        var t = 0
        while (t < total && coroutineContext.isActive) {
            val score = multiOnce(10_000)
            t += 10
            samples += SustainedSample(t, score, collector.battery().tempC, collector.thermalStatus(), collector.thermalHeadroom())
            tick(t)
        }
        return samples
    }

    // ---------------- App launch (Shizuku) ----------------

    private suspend fun appLaunch(top: List<String>, warnings: MutableList<String>): List<BenchMetric> {
        val defaults = listOf("com.android.settings", "com.sec.android.app.popupcalculator", "com.samsung.android.app.notes", "com.sec.android.app.myfiles")
        val pm = ctx.packageManager
        val out = ArrayList<BenchMetric>()
        for (pkg in (top.take(5) + defaults).distinct().take(7)) {
            val intent = pm.getLaunchIntentForPackage(pkg) ?: continue
            val comp = intent.component?.flattenToShortString() ?: continue
            val name = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
            val times = ArrayList<Double>()
            val states = ArrayList<String>()
            repeat(3) {
                coroutineContext.ensureActive()
                val r = Privileged.exec(ctx, "am start -W -S -n $comp", 30)
                if (r == null) { warnings += "App launch test needs Shizuku."; return out }
                Parsers.amStartTotalTime(r.out)?.let { times += it.toDouble() }
                Parsers.amLaunchState(r.out)?.let { states += it }
                delay(1500)
            }
            if (times.isNotEmpty()) out += BenchMetric(
                "launch_$pkg", "Cold start: $name", Stats.median(times), "ms", false, Stats.cv(times),
                note = (if (pkg in top) "your app" else "reference app") + (states.distinct().takeIf { it.isNotEmpty() }?.joinToString(prefix = ", ") ?: ""),
            )
        }
        Privileged.exec(ctx, "am start -n ${ctx.packageName}/.MainActivity")
        return out
    }

    // ---------------- Battery limiter test ----------------

    /** One voltage (V) / current (A, discharge positive) sample: sysfs via the shell if possible, else BatteryManager. */
    private suspend fun vi(): Pair<Double, Double>? {
        val base = "/sys/class/power_supply/battery"
        val raw = dev.perflab.util.Shell.readFile("$base/voltage_now")?.let { v -> dev.perflab.util.Shell.readFile("$base/current_now")?.let { v to it } }
            ?: Privileged.exec(ctx, "cat $base/voltage_now $base/current_now", 5)?.out?.lines()?.takeIf { it.size >= 2 }?.let { it[0] to it[1] }
        raw?.let { (v, c) ->
            val vv = v.trim().toDoubleOrNull(); val cc = c.trim().toDoubleOrNull()
            if (vv != null && cc != null) return BatteryMath.normalise(vv, cc)
        }
        val b = collector.battery()
        val mv = b.voltageMv ?: return null
        val ua = b.currentNowUa ?: return null
        return BatteryMath.normalise(mv.toDouble(), ua.toDouble())
    }

    private suspend fun batteryTest(charging: Boolean, level: Int?, warnings: MutableList<String>): List<BenchMetric> {
        if (charging) { warnings += "Battery limiter test skipped: unplug the charger (the charger supplies the current and hides battery sag)."; return emptyList() }
        delay(3000)
        val idle = ArrayList<Pair<Double, Double>>()
        repeat(10) { vi()?.let { idle += it }; delay(400) }
        val load = ArrayList<Pair<Double, Double>>()
        var limiters = 0
        val score = coroutineScope {
            val work = async { multiOnce(14_000) }
            delay(5000)
            withContext(Dispatchers.IO) {
                repeat(14) { vi()?.let { load += it }; delay(500) }
                limiters = dev.perflab.diag.DeepProbe.coolingNow(ctx)?.count { it.active && Regex("vbat|ibat|bcl|vph|batt|socd", RegexOption.IGNORE_CASE).containsMatchIn(it.type) } ?: 0
            }
            work.await()
        }
        delay(1500)
        val repeat = listOf(score, multiOnce(4000)).also { delay(1000) } + multiOnce(4000)
        val out = arrayListOf(BenchMetric("bat_cpu_multi", "All-core CPU at ${level ?: "?"} % charge", Stats.median(repeat), "units/s", true, Stats.cv(repeat), note = "compare a run above 60 % with one below 30 %"))
        val r = BatteryMath.resistanceMohm(idle, load)
        if (r != null) out += BenchMetric("bat_r_mohm", "Battery internal resistance (estimate)", r, "mΩ", false, note = "voltage sag ÷ current step; track over time")
        else warnings += "Could not read battery voltage/current reliably; resistance not estimated."
        load.minOfOrNull { it.first }?.let { out += BenchMetric("bat_vmin_load", "Lowest battery voltage under load", it, "V", true) }
        out += BenchMetric("bat_limiter_active", "Battery limiters engaged under load", limiters.toDouble(), "", false, note = "kernel cooling devices vbat/ibat/bcl (Shizuku only)")
        return out
    }

    // ---------------- Multitasking retention (Shizuku) ----------------

    /**
     * Opens up to 5 of your apps one after another (as you would when multitasking), then checks
     * which processes Android kept and re-opens the first one. HOT/WARM = it stayed in memory,
     * COLD = it was killed and had to start from scratch (the "app reloads" symptom).
     */
    private suspend fun retention(top: List<String>, warnings: MutableList<String>): List<BenchMetric> {
        val pm = ctx.packageManager
        val apps = top.mapNotNull { pkg -> pm.getLaunchIntentForPackage(pkg)?.component?.flattenToShortString()?.let { pkg to it } }.take(5)
        if (apps.size < 3) { warnings += "Multitasking test needs at least 3 of your apps with Usage Access granted – skipped."; return emptyList() }
        for ((_, comp) in apps) {
            coroutineContext.ensureActive()
            Privileged.exec(ctx, "am start -W -n $comp", 30) ?: run { warnings += "Multitasking test needs Shizuku."; return emptyList() }
            delay(4000) // let the app finish loading its first screen
        }
        Privileged.exec(ctx, "input keyevent KEYCODE_HOME")
        delay(3000)
        val alive = apps.count { (pkg, _) -> Privileged.exec(ctx, "pidof $pkg")?.out?.trim()?.isNotEmpty() == true }
        val (firstPkg, firstComp) = apps.first()
        val r = Privileged.exec(ctx, "am start -W -n $firstComp", 30)
        val state = r?.let { Parsers.amLaunchState(it.out) }
        val time = r?.let { Parsers.amStartTotalTime(it.out) }
        delay(1500)
        Privileged.exec(ctx, "am start -n ${ctx.packageName}/.MainActivity")
        val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(firstPkg, 0)).toString() }.getOrDefault(firstPkg)
        val out = arrayListOf(BenchMetric("retention_alive", "Apps still in memory after opening ${apps.size}", 100.0 * alive / apps.size, "%", true, note = "$alive of ${apps.size} processes alive"))
        if (time != null) out += BenchMetric("retention_relaunch", "Re-open first app ($label)", time.toDouble(), "ms", false, note = "launch state: ${state ?: "?"}" + if (state == "COLD") " – it was killed" else "")
        if (state == "COLD") warnings += "$label had been killed by the time it was re-opened: memory could not hold ${apps.size} apps."
        return out
    }

    companion object {
        private val EXCLUDE = Regex("inputmethod|honeyboard|keyboard|launcher|systemui", RegexOption.IGNORE_CASE)

        /** Most-used launchable apps over 30 days, excluding this app, the launcher and keyboards. */
        fun topApps(f: dev.perflab.diag.Facts, self: String, n: Int = 5): List<String> =
            f.apps.asSequence()
                .filter { it.hasLauncherIcon && it.enabled && it.pkg != self && it.pkg != f.defaultLauncher && !EXCLUDE.containsMatchIn(it.pkg) }
                .filter { (it.foregroundMs30d ?: 0) > 0 }
                .sortedByDescending { it.foregroundMs30d }
                .map { it.pkg }.take(n).toList()
    }
}
