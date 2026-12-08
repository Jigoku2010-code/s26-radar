package dev.a23.perflab.diag

/**
 * Pure text parsers for /proc files and `dumpsys` output. They are kept free of Android
 * dependencies so they can be unit-tested on the JVM with captured sample output.
 * All parsers are tolerant: unknown formats yield empty/null results instead of exceptions.
 */
object Parsers {

    /** /proc/meminfo → map of key to kB. */
    fun meminfo(text: String): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        text.lineSequence().forEach { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) return@forEach
            val key = line.substring(0, idx).trim()
            val num = line.substring(idx + 1).trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull()
            if (num != null) out[key] = num
        }
        return out
    }

    /** /proc/pressure/memory: "some avg10=0.00 avg60=0.00 avg300=0.00 total=0" → avg values. */
    data class Psi(val someAvg10: Double, val someAvg60: Double, val someAvg300: Double, val fullAvg10: Double?, val fullAvg60: Double?)

    fun psi(text: String): Psi? {
        fun values(prefix: String): Map<String, Double>? = text.lineSequence()
            .firstOrNull { it.startsWith(prefix) }
            ?.split(' ')?.drop(1)
            ?.mapNotNull { kv -> kv.split('=').takeIf { it.size == 2 }?.let { it[0] to (it[1].toDoubleOrNull() ?: return@let null) } }
            ?.filterNotNull()?.toMap()
        val some = values("some") ?: return null
        val full = values("full")
        return Psi(
            some["avg10"] ?: return null, some["avg60"] ?: 0.0, some["avg300"] ?: 0.0,
            full?.get("avg10"), full?.get("avg60"),
        )
    }

    /** /proc/cpuinfo "CPU part" values → core names (ARM part numbers). */
    fun cpuParts(text: String): List<String> = text.lineSequence()
        .filter { it.startsWith("CPU part") }
        .map { it.substringAfter(':').trim().lowercase() }
        .map { ARM_PARTS[it] ?: it }
        .toList()

    val ARM_PARTS = mapOf(
        "0xd05" to "Cortex-A55", "0xd41" to "Cortex-A78", "0xd44" to "Cortex-X1",
        "0xd0d" to "Cortex-A77", "0xd0b" to "Cortex-A76", "0xd03" to "Cortex-A53",
        "0xd46" to "Cortex-A510", "0xd47" to "Cortex-A710", "0x804" to "Kryo 4xx Silver",
        "0x805" to "Kryo 4xx Silver", "0x802" to "Kryo 3xx Gold", "0x803" to "Kryo 3xx Silver",
    )

    data class ProcMem(val name: String, val pid: Int?, val pssKb: Long)

    /**
     * `dumpsys meminfo` → "Total PSS by process:" (Android 11–13) or "Total RSS by process:" (Android 14
     * switched the summary to RSS on some builds). Lines look like:
     *   "    412,345K: com.sec.android.app.launcher (pid 2345 / activities)"
     */
    fun meminfoProcesses(text: String, limit: Int = 25): List<ProcMem> {
        val lines = text.lines()
        val start = lines.indexOfFirst { it.trim().matches(Regex("Total (PSS|RSS) by process:")) }
        if (start < 0) return emptyList()
        val rx = Regex("^\\s*([\\d,]+)K: (.+?)(?: \\(pid (\\d+)[^)]*\\))?\\s*$")
        val out = ArrayList<ProcMem>()
        for (i in start + 1 until lines.size) {
            val l = lines[i]
            if (l.isBlank()) break
            val m = rx.find(l) ?: continue
            out += ProcMem(m.groupValues[2].trim(), m.groupValues[3].toIntOrNull(), m.groupValues[1].replace(",", "").toLong())
            if (out.size >= limit) break
        }
        return out
    }

    data class MeminfoSummary(
        val totalRamKb: Long?, val freeRamKb: Long?, val usedRamKb: Long?, val lostRamKb: Long?,
        val zramPhysicalKb: Long?, val swapUsedKb: Long?, val swapTotalKb: Long?,
    )

    /** Summary block at the end of `dumpsys meminfo`. */
    fun meminfoSummary(text: String): MeminfoSummary {
        fun kb(label: String): Long? = Regex("^\\s*$label:\\s*([\\d,]+)K", RegexOption.MULTILINE)
            .find(text)?.groupValues?.get(1)?.replace(",", "")?.toLongOrNull()
        val zram = Regex("ZRAM:\\s*([\\d,]+)K physical used for ([\\d,]+)K in swap \\(([\\d,]+)K total swap\\)").find(text)
        return MeminfoSummary(
            totalRamKb = kb("Total RAM"), freeRamKb = kb("Free RAM"), usedRamKb = kb("Used RAM"),
            lostRamKb = kb("Lost RAM"),
            zramPhysicalKb = zram?.groupValues?.get(1)?.replace(",", "")?.toLongOrNull(),
            swapUsedKb = zram?.groupValues?.get(2)?.replace(",", "")?.toLongOrNull(),
            swapTotalKb = zram?.groupValues?.get(3)?.replace(",", "")?.toLongOrNull(),
        )
    }

    data class ProcCpu(val name: String, val pid: Int?, val percent: Double)
    data class CpuInfo(val load1: Double?, val load5: Double?, val load15: Double?, val processes: List<ProcCpu>, val totalPercent: Double?)

    /** `dumpsys cpuinfo`: "Load: 6.1 / 5.9 / 5.8" and "  12% 1234/system_server: 8% user + 4% kernel". */
    fun cpuinfo(text: String, limit: Int = 20): CpuInfo {
        val load = Regex("Load:\\s*([\\d.]+)\\s*/\\s*([\\d.]+)\\s*/\\s*([\\d.]+)").find(text)
        val rx = Regex("^\\s*([\\d.]+)% (\\d+)/([^:]+):")
        val procs = text.lineSequence().mapNotNull { l ->
            rx.find(l)?.let { ProcCpu(it.groupValues[3].trim(), it.groupValues[2].toIntOrNull(), it.groupValues[1].toDouble()) }
        }.sortedByDescending { it.percent }.take(limit).toList()
        val total = Regex("^\\s*([\\d.]+)% TOTAL", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)?.toDoubleOrNull()
        return CpuInfo(load?.groupValues?.get(1)?.toDoubleOrNull(), load?.groupValues?.get(2)?.toDoubleOrNull(),
            load?.groupValues?.get(3)?.toDoubleOrNull(), procs, total)
    }

    data class ThermalSensor(val name: String, val type: Int, val celsius: Double, val status: Int)
    data class ThermalDump(val status: Int?, val sensors: List<ThermalSensor>)

    /** `dumpsys thermalservice`: "Thermal Status: 0" and "Temperature{mValue=36.2, mType=0, mName=CPU0, mStatus=0}". */
    fun thermalservice(text: String): ThermalDump {
        val status = Regex("Thermal Status:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
        val current = text.substringAfter("Current temperatures from HAL:", text)
            .substringBefore("Current cooling devices", text.substringAfter("Current temperatures from HAL:", text))
        val rx = Regex("Temperature\\{mValue=(-?[\\d.]+), mType=(-?\\d+), mName=([^,]+), mStatus=(\\d+)\\}")
        val sensors = rx.findAll(current).map {
            ThermalSensor(it.groupValues[3].trim(), it.groupValues[2].toInt(), it.groupValues[1].toDouble(), it.groupValues[4].toInt())
        }.distinctBy { it.name }.toList()
        return ThermalDump(status, sensors)
    }

    data class GfxStats(val totalFrames: Long, val jankyFrames: Long, val jankyPercent: Double, val p50: Int?, val p90: Int?, val p95: Int?, val p99: Int?)

    /** `dumpsys gfxinfo <pkg>` frame statistics. */
    fun gfxinfo(text: String): GfxStats? {
        val total = Regex("Total frames rendered:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        val janky = Regex("Janky frames:\\s*(\\d+)\\s*\\(([\\d.]+)%\\)").find(text)
        fun pct(p: String) = Regex("$p percentile:\\s*(\\d+)ms").find(text)?.groupValues?.get(1)?.toIntOrNull()
        return GfxStats(total, janky?.groupValues?.get(1)?.toLongOrNull() ?: 0,
            janky?.groupValues?.get(2)?.toDoubleOrNull() ?: 0.0, pct("50th"), pct("90th"), pct("95th"), pct("99th"))
    }

    /** `dumpsys diskstats`: "Latency: 2ms [512B Data Write]". */
    fun diskstatsLatencyMs(text: String): Int? =
        Regex("Latency:\\s*(\\d+)ms").find(text)?.groupValues?.get(1)?.toIntOrNull()

    /** `am start -W` → TotalTime in ms (WaitTime as fallback). */
    fun amStartTotalTime(text: String): Int? =
        Regex("TotalTime:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("WaitTime:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()

    /** `am get-standby-bucket` (no package) prints "pkg: 10" lines on Android 11+. */
    fun standbyBuckets(text: String): Map<String, Int> = text.lineSequence().mapNotNull { l ->
        val m = Regex("^\\s*([\\w.]+):\\s*(\\d+)\\s*$").find(l) ?: return@mapNotNull null
        m.groupValues[1] to m.groupValues[2].toInt()
    }.toMap()

    fun bucketName(b: Int): String = when (b) {
        5 -> "exempted"; 10 -> "active"; 20 -> "working set"; 30 -> "frequent"; 40 -> "rare"; 45 -> "restricted"; 50 -> "never"
        else -> "bucket $b"
    }

    /** Lines of `dumpsys battery` that look Samsung-specific health/cycle fields. */
    fun samsungBatteryFields(text: String): Map<String, String> = text.lineSequence()
        .map { it.trim() }
        .filter { l -> listOf("Asoc", "asoc", "BatteryUsage", "battery_cycle", "Cycle", "FullCapNom", "LLB", "mSavedBattery").any { l.contains(it) } }
        .mapNotNull { l -> l.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
        .toMap()

    /** "/data f2fs rw,..." line from /proc/mounts. */
    fun dataFilesystem(mounts: String): String? = mounts.lineSequence()
        .map { it.split(' ') }
        .firstOrNull { it.size > 3 && it[1] == "/data" }
        ?.let { "${it[2]} (${it[3].split(',').take(6).joinToString(",")})" }

    /** One UI version from ro.build.version.oneui (e.g. 60101 → "6.1.1"). */
    fun oneUiVersion(prop: String?): String? {
        val v = prop?.trim()?.toIntOrNull() ?: return null
        val major = v / 10000
        val minor = (v / 100) % 100
        val patch = v % 100
        return if (patch == 0) "$major.$minor" else "$major.$minor.$patch"
    }

    // ------------------------------------------------------------------ crash / kill history

    /** ApplicationExitInfo reason codes (android.app.ApplicationExitInfo, API 30). */
    val EXIT_REASONS = mapOf(
        0 to "unknown", 1 to "exited itself", 2 to "signaled", 3 to "low memory (lmkd)", 4 to "crash (Java)",
        5 to "crash (native)", 6 to "ANR (not responding)", 7 to "init failure", 8 to "permission change",
        9 to "excessive resource use", 10 to "user requested", 11 to "user stopped", 12 to "dependency died",
        13 to "other system kill", 14 to "freezer", 15 to "package state change", 16 to "package updated",
    )
    const val REASON_SIGNALED = 2
    const val REASON_LOW_MEMORY = 3
    const val REASON_CRASH = 4
    const val REASON_CRASH_NATIVE = 5
    const val REASON_ANR = 6
    const val REASON_EXCESSIVE = 9
    const val REASON_OTHER = 13

    data class ExitRecord(
        val pkg: String,
        val process: String,
        val timestamp: Long?,   // epoch ms (device local time), null if unparseable
        val reason: Int,
        val status: Int?,       // signal / exit status (9 = SIGKILL)
        val importance: Int?,   // 100 foreground, 125 fg service, 200 visible, 230 perceptible, 300 service, 400 cached
        val pssKb: Long?,
        val rssKb: Long?,
    ) {
        /** Reported lmkd kill. */
        val isMemoryKill get() = reason == REASON_LOW_MEMORY
        /** SIGKILL: on firmware without lmkd kill reporting, memory kills appear like this (ApplicationExitInfo docs). */
        val possibleMemoryKill get() = reason == REASON_SIGNALED && status == 9
        /** Memory kill, counting SIGKILLs only when the firmware cannot report lmkd kills (otherwise SIGKILL has other causes). */
        fun memKill(lmkReportSupported: Boolean) = isMemoryKill || (!lmkReportSupported && possibleMemoryKill)
        val isCrash get() = reason == REASON_CRASH || reason == REASON_CRASH_NATIVE
        val isAnr get() = reason == REASON_ANR
        /** The user was looking at it or it was doing user-noticeable work. */
        val userVisible get() = (importance ?: 1000) <= 230
    }

    private val tsFormat = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)

    private fun sizeKb(v: String?): Long? {
        if (v == null) return null
        val m = Regex("([\\d.]+)\\s*(KB|MB|GB|K|M|G)?", RegexOption.IGNORE_CASE).find(v) ?: return null
        val n = m.groupValues[1].toDoubleOrNull() ?: return null
        return when (m.groupValues[2].uppercase()) { "MB", "M" -> (n * 1024).toLong(); "GB", "G" -> (n * 1024 * 1024).toLong(); else -> n.toLong() }
    }

    /**
     * `dumpsys activity exit-info` (Android 11+). Each record is printed as
     *   ApplicationExitInfo #0:
     *     timestamp=2024-05-01 10:11:12.345 pid=1234 realUid=10234 packageUid=10234 definingUid=10234 user=0
     *     process=com.example reason=3 (LOW_MEMORY) subreason=0 (UNKNOWN) status=0
     *     importance=400 pss=120MB rss=200MB description=null state=empty trace=null
     * under a "package: <name>" header. Field order varies by release, so fields are matched individually.
     */
    fun exitInfo(text: String): List<ExitRecord> {
        val out = ArrayList<ExitRecord>()
        var pkg = ""
        val blocks = ArrayList<Pair<String, StringBuilder>>()
        for (line in text.lines()) {
            val t = line.trim()
            val pm = Regex("^package: ([\\w.]+)").find(t)
            if (pm != null) { pkg = pm.groupValues[1]; continue }
            if (t.startsWith("ApplicationExitInfo #")) { blocks += pkg to StringBuilder(); continue }
            blocks.lastOrNull()?.second?.append(' ')?.append(t)
        }
        for ((p, sb) in blocks) {
            val b = sb.toString()
            fun f(name: String) = Regex("(?:^|\\s)$name=(\\S+)").find(b)?.groupValues?.get(1)
            val reason = f("reason")?.toIntOrNull() ?: continue
            val ts = Regex("timestamp=(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})").find(b)?.groupValues?.get(1)
                ?.let { runCatching { synchronized(tsFormat) { tsFormat.parse(it)?.time } }.getOrNull() }
            out += ExitRecord(
                pkg = p, process = f("process") ?: p, timestamp = ts, reason = reason,
                status = f("status")?.toIntOrNull(), importance = f("importance")?.toIntOrNull(),
                pssKb = sizeKb(f("pss")), rssKb = sizeKb(f("rss")),
            )
        }
        return out
    }

    /** /proc/vmstat → counters (cumulative since boot). */
    fun vmstat(text: String): Map<String, Long> = text.lineSequence().mapNotNull { l ->
        val p = l.trim().split(' ')
        if (p.size == 2) p[1].toLongOrNull()?.let { p[0] to it } else null
    }.toMap()

    /** Direct-reclaim stalls: apps had to free memory themselves before allocating (sum over zones). */
    fun allocStalls(vm: Map<String, Long>): Long = vm.filterKeys { it == "allocstall" || it.startsWith("allocstall_") }.values.sum()

    /**
     * `dumpsys package dexopt` → package → compiler filter of its primary APK, e.g.
     *   [com.whatsapp]
     *     path: /data/app/~~x/com.whatsapp-y/base.apk
     *       arm64: [status=speed-profile] [reason=bg-dexopt] [primary-abi]
     */
    fun dexoptStatus(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var pkg: String? = null
        for (line in text.lines()) {
            Regex("^\\s*\\[([\\w.]+)\\]\\s*$").find(line)?.let { pkg = it.groupValues[1]; return@let }
            val st = Regex("\\[status=([\\w-]+)\\]").find(line)?.groupValues?.get(1) ?: Regex("status=([\\w-]+)").find(line)?.groupValues?.get(1)
            val p = pkg
            if (st != null && p != null && p !in out) out[p] = st
        }
        return out
    }

    /** Filters that mean "not ahead-of-time compiled": the app starts interpreted/JIT and opens more slowly. */
    fun isUncompiled(filter: String): Boolean = filter in setOf("verify", "quicken", "extract", "run-from-apk", "run-from-apk-fallback", "assume-verified", "error", "unknown")

    /** `am start -W` → LaunchState (COLD / WARM / HOT), Android 10+. */
    fun amLaunchState(text: String): String? = Regex("LaunchState:\\s*(\\w+)").find(text)?.groupValues?.get(1)
}
