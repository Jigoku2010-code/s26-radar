package dev.a52s.perflab.diag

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
}
