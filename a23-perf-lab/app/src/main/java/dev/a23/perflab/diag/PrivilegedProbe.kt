package dev.a23.perflab.diag

import android.content.Context
import dev.a23.perflab.privileged.Privileged

/**
 * Read-only diagnostics that need ADB-shell privileges (via Shizuku). Nothing here changes state,
 * except `dumpsys gfxinfo <pkg> reset`, which only clears the launcher's frame counters.
 */
object PrivilegedProbe {
    const val LAUNCHER = "com.sec.android.app.launcher"

    private val UFS_PATHS = listOf(
        "/sys/devices/platform/soc/1d84000.ufshc/health_descriptor/life_time_estimation_a",
        "/sys/devices/platform/soc/1d84000.ufshc/health_descriptor/life_time_estimation_b",
        "/sys/devices/platform/soc/1d84000.ufshc/health_descriptor/eol_info",
        "/sys/devices/platform/soc/1d84000.ufshc/health/lt",
    )

    suspend fun collect(ctx: Context, cores: Int, launcherPkg: String?): PrivilegedData? {
        suspend fun sh(cmd: String, t: Long = 30) = Privileged.exec(ctx, cmd, t)?.out
        if (sh("echo ok", 10)?.trim() != "ok") return null

        val meminfo = sh("dumpsys meminfo", 60)
        val cpu = sh("dumpsys cpuinfo")
        val thermal = sh("dumpsys thermalservice")
        val gfx = sh("dumpsys gfxinfo ${launcherPkg ?: LAUNCHER}")
        val disk = sh("dumpsys diskstats")
        val swaps = sh("cat /proc/swaps 2>&1")
        val props = sh("getprop | grep -iE 'zram|swap|nandswap|ramplus|ram_plus|kernelmemory' | head -40")
        val battery = sh("dumpsys battery")
        val buckets = sh("am get-standby-bucket 2>/dev/null")
        val freqText = sh((0 until cores).joinToString("; ") { i ->
            val b = "/sys/devices/system/cpu/cpu$i/cpufreq"
            "echo $i \$(cat $b/scaling_cur_freq $b/cpuinfo_min_freq $b/cpuinfo_max_freq $b/scaling_max_freq $b/scaling_governor 2>/dev/null)"
        })
        val ufs = sh(UFS_PATHS.joinToString("; ") { "echo \"$it=\$(cat $it 2>/dev/null)\"" })
        val refresh = sh("settings get secure refresh_rate_mode")
        val adaptive = sh("settings get global adaptive_battery_management_enabled")
        val listeners = sh("settings get secure enabled_notification_listeners")
        val exitInfo = sh("dumpsys activity exit-info", 60)
        val vm = sh("cat /proc/vmstat")
        val dexopt = sh("dumpsys package dexopt", 60)
        val lmk = sh("getprop | grep -iE 'lmk|lowmem|low_ram|swappiness|minfree' | head -40")
        val psi = sh("cat /proc/pressure/memory 2>/dev/null")

        val freqs = freqText?.lines()?.mapNotNull { l ->
            val p = l.trim().split(Regex("\\s+"))
            if (p.size < 5) return@mapNotNull null
            CoreFreq(p[0].toIntOrNull() ?: return@mapNotNull null, p[1].toLongOrNull(), p[2].toLongOrNull(), p[3].toLongOrNull(), p[4].toLongOrNull(), p.getOrNull(5))
        } ?: emptyList()

        return PrivilegedData(
            topMemory = meminfo?.let { Parsers.meminfoProcesses(it, 40) } ?: emptyList(),
            memSummary = meminfo?.let { Parsers.meminfoSummary(it) },
            cpu = cpu?.let { Parsers.cpuinfo(it, 25) },
            thermal = thermal?.let { Parsers.thermalservice(it) },
            launcherGfx = gfx?.let { Parsers.gfxinfo(it) },
            diskLatencyMs = disk?.let { Parsers.diskstatsLatencyMs(it) },
            swapsRaw = swaps?.takeIf { it.contains("Filename") },
            memoryProps = props?.lines()?.filter { it.isNotBlank() } ?: emptyList(),
            samsungBattery = battery?.let { Parsers.samsungBatteryFields(it) } ?: emptyMap(),
            buckets = buckets?.let { Parsers.standbyBuckets(it) } ?: emptyMap(),
            coreFreqs = freqs,
            ufsHealth = ufs?.lines()?.mapNotNull { l ->
                val (k, v) = l.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
                if (v.isBlank()) null else k.substringAfterLast('/') to v.trim()
            }?.toMap() ?: emptyMap(),
            refreshRateMode = refresh?.trim()?.takeIf { it.isNotEmpty() && it != "null" }?.let {
                when (it) { "0" -> "0 (Standard 60 Hz)"; "1" -> "1 (Adaptive / high)"; "2" -> "2 (High, fixed)"; else -> it }
            },
            adaptiveBattery = adaptive?.trim()?.takeIf { it.isNotEmpty() && it != "null" }?.let { if (it == "1") "on" else if (it == "0") "off" else it },
            notificationListeners = listeners?.trim()?.takeIf { it.isNotEmpty() && it != "null" },
            exits = exitInfo?.let { Parsers.exitInfo(it) } ?: emptyList(),
            vmstat = vm?.let { Parsers.vmstat(it) } ?: emptyMap(),
            dexopt = dexopt?.let { Parsers.dexoptStatus(it) } ?: emptyMap(),
            lmkProps = lmk?.lines()?.filter { it.isNotBlank() } ?: emptyList(),
            psiShell = psi?.let { Parsers.psi(it) },
        )
    }

    /** Resets the launcher's frame statistics so a fresh measurement window can be recorded. */
    suspend fun resetLauncherGfx(ctx: Context, pkg: String?) = Privileged.exec(ctx, "dumpsys gfxinfo ${pkg ?: LAUNCHER} reset")

    suspend fun readLauncherGfx(ctx: Context, pkg: String?): Parsers.GfxStats? =
        Privileged.exec(ctx, "dumpsys gfxinfo ${pkg ?: LAUNCHER}")?.out?.let { Parsers.gfxinfo(it) }
}
