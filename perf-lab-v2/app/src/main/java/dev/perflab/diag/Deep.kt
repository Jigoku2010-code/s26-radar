package dev.perflab.diag

import android.content.Context
import dev.perflab.privileged.Privileged
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * v2 "deep" data: things Android and One UI do not show in Settings. All read-only, all via the
 * ADB-shell user (Shizuku). Formats follow AOSP sources (BatteryStats.java dumpCheckinLocked,
 * kernel f2fs/UFS sysfs ABI); every parser tolerates missing or changed fields.
 */
data class UidUsage(
    val uid: Int,
    val packages: List<String>,
    val cpuUserMs: Long = 0,
    val cpuSysMs: Long = 0,
    /** CPU time split by process state from the per-state frequency tables; null if the kernel does not track it. */
    val cpuByStateMs: Map<String, Long> = emptyMap(),
    /** Process-state residency: Top, Fg Service, Foreground, Background, Top Sleeping, Heavy Weight, Cached. */
    val stateMs: List<Long> = emptyList(),
    val wakelockMs: Long = 0,
    val wakelockBgMs: Long = 0,
    val jobMs: Long = 0,
    val jobCount: Int = 0,
    val syncMs: Long = 0,
    val syncCount: Int = 0,
    val alarmWakeups: Int = 0,
    val fgServiceMs: Long = 0,
    val processStarts: Int = 0,
    val crashes: Int = 0,
    val anrs: Int = 0,
) {
    val cpuMs get() = cpuUserMs + cpuSysMs
    val topMs get() = stateMs.getOrElse(0) { 0 }
    /** CPU spent while the app was NOT on screen. Exact when per-state tables exist, otherwise null. */
    val bgCpuMs: Long? get() = if (cpuByStateMs.isEmpty()) null else cpuByStateMs.filterKeys { it != "T" }.values.sum()
    /** Best available "background CPU" figure: exact per-state value, or total CPU if the app was never on screen. */
    val bgCpuBestMs: Long? get() = bgCpuMs ?: if (topMs == 0L) cpuMs else null
}

data class KernelWakelock(val name: String, val ms: Long, val count: Int)

data class BatteryStatsData(
    val sinceChargeMs: Long,
    val screenOffMs: Long?,
    val startClock: Long?,
    val estimatedCapacityMah: Int?,
    val learnedMinMah: Int?,
    val learnedMaxMah: Int?,
    val uids: List<UidUsage>,
    val kernelWakelocks: List<KernelWakelock>,
    val dischargeMah: Double? = null,
)

data class F2fsStats(val device: String, val dirtySegments: Long?, val freeSegments: Long?, val lifetimeWriteKb: Long?) {
    /** Fragmentation level as defined by Kim et al. (FAST '26): dirty / (dirty + free) segments. */
    val fragmentation: Double? get() {
        val d = dirtySegments ?: return null; val f = freeSegments ?: return null
        return if (d + f == 0L) null else d.toDouble() / (d + f)
    }
}

data class FlashHealth(val lifeA: Int?, val lifeB: Int?, val preEol: Int?, val source: String) {
    /** JEDEC: 0x01 = 0–10 % of rated life used … 0x0A = 90–100 %, 0x0B = exceeded. */
    fun usedRange(v: Int?): String? = when (v) {
        null, 0 -> null
        in 1..10 -> "${(v - 1) * 10}–${v * 10} %"
        11 -> "rated life exceeded"
        else -> null
    }
    val worst: Int? get() = listOfNotNull(lifeA, lifeB).filter { it in 1..11 }.maxOrNull()
}

data class CoolingDevice(val type: String, val cur: Int, val max: Int) {
    val active get() = cur > 0
}

data class ProcCpu(val pid: Int, val uid: String, val cpuSec: Long, val rssKb: Long, val name: String)

data class DeepData(
    val battery: BatteryStatsData?,
    val lastIdleMaintenance: Long?,        // ms epoch; 0 = never since this data was created; null = not readable
    val freezer: Boolean?,                 // cached-apps freezer actually in use
    val freezerSetting: String?,           // Developer options value: enabled / disabled / device_default / null
    val f2fs: F2fsStats?,
    val flash: FlashHealth?,
    val powerSupply: Map<String, String>,
    val cooling: List<CoolingDevice>,
    val processes: List<ProcCpu>,
    val props: Map<String, String>,
    val devLeftovers: Map<String, String>,
    val hwcDisabled: Boolean?,
    val ramPlusLines: List<String>,
    val zramBdStat: String? = null,
    /** Apps set to "Restricted" battery use (AOSP background restriction: app-op RUN_ANY_IN_BACKGROUND = ignore). */
    val bgRestricted: Set<String> = emptySet(),
)

object DeepParsers {
    private val PKG = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    /** Output of `cmd appops query-op`: one package name per line (anything else ignored). */
    fun packageList(text: String): Set<String> = text.lineSequence().map { it.trim() }.filter { PKG.matches(it) }.toSet()

    // ------------------------------------------------------------------ batterystats -c
    private fun splitCsv(line: String): List<String> {
        // Names can be quoted and contain commas only inside quotes.
        val out = ArrayList<String>(); val sb = StringBuilder(); var q = false
        for (c in line) {
            when {
                c == '"' -> q = !q
                c == ',' && !q -> { out += sb.toString(); sb.setLength(0) }
                else -> sb.append(c)
            }
        }
        out += sb.toString()
        return out
    }

    fun batteryStats(text: String): BatteryStatsData? {
        val pkgs = HashMap<Int, MutableList<String>>()
        val acc = HashMap<Int, UidUsage>()
        val kwl = ArrayList<KernelWakelock>()
        var since = 0L; var screenOff: Long? = null; var clock: Long? = null
        var est: Int? = null; var lmin: Int? = null; var lmax: Int? = null
        var discharge: Double? = null
        var sawBt = false
        val awlSeen = HashSet<Int>(); val wlSum = HashMap<Int, Long>()
        fun u(uid: Int) = acc.getOrPut(uid) { UidUsage(uid, emptyList()) }
        for (raw in text.lineSequence()) {
            val p = splitCsv(raw.trim())
            if (p.size < 4) continue
            val uid = p[1].toIntOrNull() ?: continue
            val cat = p[2]; val type = p[3]
            if (cat == "i" && type == "uid" && p.size >= 6) {
                val id = p[4].toIntOrNull() ?: continue
                pkgs.getOrPut(id) { ArrayList() } += p[5]; continue
            }
            if (cat != "l") continue
            fun l(i: Int) = p.getOrNull(i)?.toLongOrNull() ?: 0L
            when (type) {
                "bt" -> {
                    sawBt = true
                    since = l(5); clock = p.getOrNull(9)?.toLongOrNull(); screenOff = p.getOrNull(10)?.toLongOrNull()
                    est = p.getOrNull(12)?.toIntOrNull()?.takeIf { it > 0 }
                    fun mah(v: String?) = v?.toLongOrNull()?.takeIf { it > 0 }?.let { if (it > 100_000) (it / 1000).toInt() else it.toInt() }
                    lmin = mah(p.getOrNull(13)); lmax = mah(p.getOrNull(14))
                }
                "dc" -> discharge = p.getOrNull(8)?.toDoubleOrNull()?.takeIf { it > 0 } ?: discharge
                "cpu" -> acc[uid] = u(uid).copy(cpuUserMs = u(uid).cpuUserMs + l(4), cpuSysMs = u(uid).cpuSysMs + l(5))
                "ctf" -> {
                    val st = p.getOrNull(4) ?: continue
                    val n = p.getOrNull(5)?.toIntOrNull() ?: continue
                    if (st == "A") continue
                    val sum = (0 until n).sumOf { l(6 + it) }
                    val cur = u(uid)
                    acc[uid] = cur.copy(cpuByStateMs = cur.cpuByStateMs + (st to (cur.cpuByStateMs[st] ?: 0) + sum))
                }
                "st" -> acc[uid] = u(uid).copy(stateMs = (4 until p.size).map { l(it) })
                "awl" -> { awlSeen += uid; acc[uid] = u(uid).copy(wakelockMs = l(4), wakelockBgMs = l(5)) }
                "wl" -> { val i = p.indexOf("p"); if (i > 4) wlSum[uid] = (wlSum[uid] ?: 0) + l(i - 1) }
                "jb" -> acc[uid] = u(uid).copy(jobMs = u(uid).jobMs + l(5), jobCount = u(uid).jobCount + l(6).toInt())
                "sy" -> acc[uid] = u(uid).copy(syncMs = u(uid).syncMs + l(5), syncCount = u(uid).syncCount + l(6).toInt())
                "wua" -> acc[uid] = u(uid).copy(alarmWakeups = u(uid).alarmWakeups + l(5).toInt())
                "fgs" -> acc[uid] = u(uid).copy(fgServiceMs = l(4))
                "pr" -> acc[uid] = u(uid).copy(processStarts = u(uid).processStarts + l(8).toInt(), anrs = u(uid).anrs + l(9).toInt(), crashes = u(uid).crashes + l(10).toInt())
                "kwl" -> p.getOrNull(4)?.let { kwl += KernelWakelock(it, l(5), l(6).toInt()) }
            }
        }
        if (!sawBt && acc.isEmpty()) return null
        for ((uid, ms) in wlSum) if (uid !in awlSeen) acc[uid] = u(uid).copy(wakelockMs = ms)
        val uids = acc.values.map { it.copy(packages = pkgs[it.uid % 100_000] ?: emptyList()) }
        return BatteryStatsData(since, screenOff, clock, est, lmin, lmax, uids, kwl.sortedByDescending { it.ms }.take(15), discharge)
    }

    // ------------------------------------------------------------------ dumpsys mount
    private val maintFormats = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm:ss.SSS")

    /** StorageManagerService prints "Last maintenance: <date>" (TimeUtils.formatForLogging). 1970 = never. */
    fun lastMaintenance(text: String): Long? {
        val m = Regex("Last maintenance:\\s*(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}(?:\\.\\d{3})?)").find(text) ?: return null
        val s = m.groupValues[1]
        for (f in maintFormats) {
            val t = runCatching { SimpleDateFormat(f, Locale.US).parse(s)?.time }.getOrNull()
            if (t != null) return if (t < 86_400_000L * 365) 0L else t
        }
        return null
    }

    // ------------------------------------------------------------------ freezer
    fun freezerInUse(activitySettings: String): Boolean? =
        Regex("use_freezer\\s*=\\s*(true|false)").find(activitySettings)?.groupValues?.get(1)?.toBooleanStrictOrNull()

    // ------------------------------------------------------------------ key=value blocks
    fun keyValues(text: String): Map<String, String> = text.lineSequence().mapNotNull { l ->
        val i = l.indexOf('=')
        if (i <= 0) null else l.substring(0, i).trim() to l.substring(i + 1).trim()
    }.filter { it.second.isNotEmpty() && it.second != "null" }.toMap()

    fun f2fs(text: String, dataDevice: String?): F2fsStats? {
        val blocks = LinkedHashMap<String, MutableMap<String, String>>()
        var cur: String? = null
        for (l in text.lines()) {
            val h = Regex("^== (\\S+)").find(l.trim())
            if (h != null) { cur = h.groupValues[1].trimEnd('/').substringAfterLast('/'); blocks[cur] = HashMap(); continue }
            val c = cur ?: continue
            val i = l.indexOf('='); if (i > 0) l.substring(i + 1).trim().takeIf { it.isNotEmpty() }?.let { blocks[c]!![l.substring(0, i).trim()] = it }
        }
        val pick = blocks.entries.firstOrNull { dataDevice != null && it.key == dataDevice }
            ?: blocks.entries.maxByOrNull { (it.value["free_segments"]?.toLongOrNull() ?: 0) + (it.value["dirty_segments"]?.toLongOrNull() ?: 0) }
            ?: return null
        val v = pick.value
        if (v.isEmpty()) return null
        return F2fsStats(pick.key, v["dirty_segments"]?.toLongOrNull(), v["free_segments"]?.toLongOrNull(), v["lifetime_write_kbytes"]?.toLongOrNull())
    }

    /** "/dev/block/dm-12 /data f2fs rw,..." → "dm-12" */
    fun dataDevice(mounts: String): String? = mounts.lines().firstOrNull { it.split(' ').getOrNull(1) == "/data" }
        ?.split(' ')?.firstOrNull()?.substringAfterLast('/')

    private fun hexOrDec(v: String?): Int? {
        val s = v?.trim()?.lowercase() ?: return null
        return if (s.startsWith("0x")) s.removePrefix("0x").toIntOrNull(16) else s.split(Regex("\\s+")).firstOrNull()?.let { it.toIntOrNull() ?: it.toIntOrNull(16) }
    }

    fun flash(kv: Map<String, String>): FlashHealth? {
        val ufsA = kv.entries.firstOrNull { it.key.endsWith("life_time_estimation_a") }?.value
        val ufsB = kv.entries.firstOrNull { it.key.endsWith("life_time_estimation_b") }?.value
        val ufsEol = kv.entries.firstOrNull { it.key.endsWith("eol_info") && it.key.contains("ufs") }?.value
        if (ufsA != null || ufsB != null) return FlashHealth(hexOrDec(ufsA), hexOrDec(ufsB), hexOrDec(ufsEol), "UFS health descriptor")
        val emmcLife = kv.entries.firstOrNull { it.key.endsWith("/life_time") }?.value // "0x01 0x02"
        val emmcEol = kv.entries.firstOrNull { it.key.endsWith("pre_eol_info") }?.value
        if (emmcLife != null) {
            val p = emmcLife.trim().split(Regex("\\s+"))
            return FlashHealth(hexOrDec(p.getOrNull(0)), hexOrDec(p.getOrNull(1)), hexOrDec(emmcEol), "eMMC EXT_CSD")
        }
        return null
    }

    fun cooling(text: String): List<CoolingDevice> = text.lines().mapNotNull { l ->
        val p = l.trim().split('|')
        if (p.size < 3 || p[0].isBlank()) null else CoolingDevice(p[0], p[1].trim().toIntOrNull() ?: return@mapNotNull null, p[2].trim().toIntOrNull() ?: 0)
    }

    /** `ps -A -o PID,UID,TIME,RSS,NAME`; TIME is [DD-]HH:MM:SS of CPU since the process started. */
    fun processes(text: String): List<ProcCpu> = text.lines().drop(1).mapNotNull { l ->
        val p = l.trim().split(Regex("\\s+"), limit = 5)
        if (p.size < 5) return@mapNotNull null
        ProcCpu(p[0].toIntOrNull() ?: return@mapNotNull null, p[1], cpuTimeSec(p[2]) ?: return@mapNotNull null, p[3].toLongOrNull() ?: 0, p[4])
    }

    fun cpuTimeSec(t: String): Long? {
        val days = if (t.contains('-')) t.substringBefore('-').toLongOrNull() ?: return null else 0
        val hms = t.substringAfter('-').split(':').map { it.toLongOrNull() ?: return null }
        val sec = when (hms.size) { 3 -> hms[0] * 3600 + hms[1] * 60 + hms[2]; 2 -> hms[0] * 60 + hms[1]; else -> return null }
        return days * 86400 + sec
    }

    fun hwcDisabled(sf: String): Boolean? =
        Regex("h/w composer state:\\s*(\\w+)", RegexOption.IGNORE_CASE).find(sf)?.groupValues?.get(1)?.let { it.equals("disabled", true) }
}

object DeepProbe {
    private const val DEV_KEYS = "debug.egl.force_msaa debug.hwui.profile debug.hwui.overdraw debug.hwui.show_dirty_regions debug.layout persist.logd.size persist.sys.strictmode.visual debug.hwui.renderer"
    private const val PROPS = "ro.product.first_api_level ro.build.version.release ro.build.date.utc ro.vendor.build.date.utc ro.build.version.incremental ro.build.version.security_patch ro.bootloader ro.boot.warranty_bit ro.config.low_ram ro.lmk.use_minfree_levels ro.lmk.swap_free_low_percentage ro.lmk.thrashing_limit ro.zram.mark_idle_delay_mins persist.sys.zram_enabled"

    suspend fun collect(ctx: Context): DeepData? {
        suspend fun sh(cmd: String, t: Long = 30) = Privileged.exec(ctx, cmd, t)?.out
        if (sh("echo ok", 10)?.trim() != "ok") return null
        val bs = sh("dumpsys batterystats -c", 120)
        val mount = sh("dumpsys mount", 30)
        val amSettings = sh("dumpsys activity settings", 30)
        val freezerSetting = sh("settings get global cached_apps_freezer")?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
        val mounts = sh("cat /proc/mounts")
        val f2fs = sh("for d in /sys/fs/f2fs/*/; do echo \"== \$d\"; for f in dirty_segments free_segments lifetime_write_kbytes; do echo \"\$f=\$(cat \$d\$f 2>/dev/null)\"; done; done")
        val flash = sh("for f in /sys/devices/platform/soc/*ufs*/health_descriptor/life_time_estimation_a /sys/devices/platform/soc/*ufs*/health_descriptor/life_time_estimation_b /sys/devices/platform/soc/*ufs*/health_descriptor/eol_info /sys/class/mmc_host/mmc0/mmc0:*/life_time /sys/class/mmc_host/mmc0/mmc0:*/pre_eol_info; do [ -e \"\$f\" ] && echo \"\$f=\$(cat \"\$f\" 2>/dev/null)\"; done")
        val ps = sh("for f in /sys/class/power_supply/battery/*; do [ -f \"\$f\" ] && echo \"\${f##*/}=\$(head -c 120 \"\$f\" 2>/dev/null | tr '\\n' ' ')\"; done")
        val cooling = sh("for d in /sys/class/thermal/cooling_device*; do echo \"\$(cat \$d/type 2>/dev/null)|\$(cat \$d/cur_state 2>/dev/null)|\$(cat \$d/max_state 2>/dev/null)\"; done")
        val procs = sh("ps -A -o PID,UID,TIME,RSS,NAME", 30)
        val props = sh(PROPS.split(' ').joinToString("; ") { "echo \"$it=\$(getprop $it)\"" })
        val dev = sh(DEV_KEYS.split(' ').joinToString("; ") { "echo \"$it=\$(getprop $it)\"" } +
            "; for k in debug_view_attributes mobile_data_always_on wifi_scan_always_enabled ble_scan_always_enabled always_finish_activities; do echo \"global/\$k=\$(settings get global \$k)\"; done" +
            "; for k in show_touches pointer_location; do echo \"system/\$k=\$(settings get system \$k)\"; done")
        val sf = sh("dumpsys SurfaceFlinger 2>/dev/null | grep -i 'composer state' | head -2")
        val ramPlus = sh("(settings list global; settings list system) 2>/dev/null | grep -iE 'ram_expand|nandswap|ramplus' | head -10")
        val bd = sh("cat /sys/block/zram0/bd_stat 2>/dev/null")
        val restricted = sh("cmd appops query-op --user 0 RUN_ANY_IN_BACKGROUND ignore 2>/dev/null")
        return DeepData(
            battery = bs?.let { DeepParsers.batteryStats(it) },
            lastIdleMaintenance = mount?.let { DeepParsers.lastMaintenance(it) },
            freezer = amSettings?.let { DeepParsers.freezerInUse(it) },
            freezerSetting = freezerSetting,
            f2fs = f2fs?.let { DeepParsers.f2fs(it, mounts?.let { m -> DeepParsers.dataDevice(m) }) },
            flash = flash?.let { DeepParsers.flash(DeepParsers.keyValues(it)) },
            powerSupply = ps?.let { DeepParsers.keyValues(it) } ?: emptyMap(),
            cooling = cooling?.let { DeepParsers.cooling(it) } ?: emptyList(),
            processes = procs?.let { DeepParsers.processes(it) } ?: emptyList(),
            props = props?.let { DeepParsers.keyValues(it) } ?: emptyMap(),
            devLeftovers = dev?.let { DeepParsers.keyValues(it) } ?: emptyMap(),
            hwcDisabled = sf?.let { DeepParsers.hwcDisabled(it) },
            ramPlusLines = ramPlus?.lines()?.filter { it.isNotBlank() } ?: emptyList(),
            zramBdStat = bd?.trim()?.takeIf { it.isNotEmpty() },
            bgRestricted = restricted?.let { DeepParsers.packageList(it) } ?: emptySet(),
        )
    }

    /** Snapshot of throttling devices (e.g. during a benchmark): which cooling devices are active right now. */
    suspend fun coolingNow(ctx: Context): List<CoolingDevice>? =
        Privileged.exec(ctx, "for d in /sys/class/thermal/cooling_device*; do echo \"\$(cat \$d/type 2>/dev/null)|\$(cat \$d/cur_state 2>/dev/null)|\$(cat \$d/max_state 2>/dev/null)\"; done")?.out?.let { DeepParsers.cooling(it) }
}
