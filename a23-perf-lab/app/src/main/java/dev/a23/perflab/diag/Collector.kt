package dev.a23.perflab.diag

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.WallpaperManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityManager
import dev.a23.perflab.model.Kind
import dev.a23.perflab.model.Metric
import dev.a23.perflab.model.Section
import dev.a23.perflab.util.Shell

/** Collects everything an ordinary app is allowed to read. Runs on a background thread. */
class Collector(private val ctx: Context) {

    private val pm = ctx.packageManager

    fun hasUsageAccess(): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun coreFreqs(cores: Int): List<CoreFreq> = (0 until cores).map { i ->
        val base = "/sys/devices/system/cpu/cpu$i/cpufreq"
        CoreFreq(
            cpu = i,
            curKhz = Shell.readLong("$base/scaling_cur_freq"),
            minKhz = Shell.readLong("$base/cpuinfo_min_freq"),
            maxKhz = Shell.readLong("$base/cpuinfo_max_freq"),
            scalingMaxKhz = Shell.readLong("$base/scaling_max_freq"),
            governor = Shell.readFile("$base/scaling_governor", 64),
        )
    }

    data class BatterySnapshot(
        val tempC: Double?, val level: Int?, val charging: Boolean, val plugged: Int, val health: Int?,
        val voltageMv: Int?, val tech: String?, val cycleCount: Int?, val chargeCounterUah: Long?,
        val currentNowUa: Long?, val estFullMah: Double?,
    )

    fun battery(): BatterySnapshot {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val level = i?.let { val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100); if (l >= 0) l * 100 / s else null }
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val temp = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.div(10.0)
        val cycles = if (Build.VERSION.SDK_INT >= 34) i?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1)?.takeIf { it > 0 } else null
        val counter = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).takeIf { it > 0 && it != Long.MIN_VALUE }
        val current = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).takeIf { it != Long.MIN_VALUE && it != 0L }
        // Full-charge capacity estimate = remaining charge / state of charge. Only meaningful in the 15–100 % range.
        val est = if (counter != null && level != null && level in 15..100) counter / 1000.0 / (level / 100.0) else null
        return BatterySnapshot(
            tempC = temp, level = level,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            plugged = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0,
            health = i?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)?.takeIf { it > 0 },
            voltageMv = i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 },
            tech = i?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY),
            cycleCount = cycles, chargeCounterUah = counter, currentNowUa = current,
            estFullMah = est?.takeIf { it in 1000.0..7000.0 },
        )
    }

    fun thermalStatus(): Int? = try { ctx.getSystemService(PowerManager::class.java).currentThermalStatus } catch (_: Throwable) { null }

    fun thermalHeadroom(): Float? = try {
        ctx.getSystemService(PowerManager::class.java).getThermalHeadroom(10).takeUnless { it.isNaN() }
    } catch (_: Throwable) { null }

    private fun globalFloat(key: String): Float? = try { Settings.Global.getFloat(ctx.contentResolver, key) } catch (_: Throwable) { null }

    fun animationScales(): Triple<Float?, Float?, Float?> = Triple(
        globalFloat(Settings.Global.WINDOW_ANIMATION_SCALE) ?: 1f,
        globalFloat(Settings.Global.TRANSITION_ANIMATION_SCALE) ?: 1f,
        globalFloat(Settings.Global.ANIMATOR_DURATION_SCALE) ?: 1f,
    )

    private fun display(): Display? = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

    fun collectApps(usageAccess: Boolean): List<AppRow> {
        val now = System.currentTimeMillis()
        val pmFlags = PackageManager.GET_PERMISSIONS
        val packages: List<PackageInfo> = try {
            pm.installedPackagesCompat(pmFlags)
        } catch (_: Throwable) { emptyList() }

        val bootReceivers = pm.receiversCompat(Intent(Intent.ACTION_BOOT_COMPLETED), 0)
            .map { it.activityInfo.packageName }.toSet()
        val launcherPkgs = pm.activitiesCompat(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }.toSet()
        val power = ctx.getSystemService(PowerManager::class.java)

        val roles = HashMap<String, MutableList<String>>()
        fun addRole(pkg: String?, role: String) { if (pkg != null) roles.getOrPut(pkg) { mutableListOf() } += role }
        pm.resolveCompat(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName?.let { addRole(it, "default launcher") }
        pm.activitiesCompat(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com")), PackageManager.MATCH_ALL)
            .forEach { addRole(it.activityInfo.packageName, "browser") }
        pm.activitiesCompat(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_ALL)
            .forEach { addRole(it.activityInfo.packageName, "launcher") }
        try {
            ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java).inputMethodList.forEach { addRole(it.packageName, "keyboard") }
        } catch (_: Throwable) {}

        var usage: Map<String, android.app.usage.UsageStats> = emptyMap()
        val fgsStarts = HashMap<String, Int>()
        if (usageAccess) {
            val usm = ctx.getSystemService(UsageStatsManager::class.java)
            usage = try { usm.queryAndAggregateUsageStats(now - 30L * 86_400_000, now) } catch (_: Throwable) { emptyMap() }
            try {
                val ev = usm.queryEvents(now - 7L * 86_400_000, now)
                val e = UsageEvents.Event()
                while (ev.hasNextEvent()) {
                    ev.getNextEvent(e)
                    if (e.eventType == UsageEvents.Event.FOREGROUND_SERVICE_START) fgsStarts.merge(e.packageName, 1, Int::plus)
                }
            } catch (_: Throwable) {}
        }
        val ssm = ctx.getSystemService(StorageStatsManager::class.java)
        val user = Process.myUserHandle()

        return packages.mapNotNull { p ->
            val ai = p.applicationInfo ?: return@mapNotNull null
            val system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
            val updated = ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
            val dangerous = ArrayList<String>()
            p.requestedPermissions?.forEachIndexed { idx, perm ->
                val granted = (p.requestedPermissionsFlags?.getOrNull(idx) ?: 0) and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
                if (granted && perm in SENSITIVE) dangerous += perm.substringAfterLast('.')
            }
            val st = if (usageAccess) try { ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, p.packageName, user) } catch (_: Throwable) { null } else null
            val u = usage[p.packageName]
            AppRow(
                pkg = p.packageName,
                label = try { ai.loadLabel(pm).toString() } catch (_: Throwable) { p.packageName },
                system = system, updatedSystem = updated, enabled = ai.enabled,
                installedAt = p.firstInstallTime, updatedAt = p.lastUpdateTime,
                lastUsed = if (usageAccess) u?.lastTimeUsed?.takeIf { it > 0 } ?: 0L else null,
                foregroundMs30d = if (usageAccess) u?.totalTimeInForeground ?: 0L else null,
                fgsMs30d = if (usageAccess) u?.totalTimeForegroundServiceUsed ?: 0L else null,
                fgsStarts7d = if (usageAccess) fgsStarts[p.packageName] ?: 0 else null,
                appBytes = st?.appBytes, dataBytes = st?.dataBytes, cacheBytes = st?.cacheBytes,
                batteryOptExempt = try { power.isIgnoringBatteryOptimizations(p.packageName) } catch (_: Throwable) { false },
                startsAtBoot = p.packageName in bootReceivers,
                grantedDangerous = dangerous,
                roles = roles[p.packageName]?.distinct() ?: emptyList(),
                hasLauncherIcon = p.packageName in launcherPkgs,
            )
        }.sortedBy { it.label.lowercase() }
    }

    /** Collects facts plus the human-readable sections shown in the Diagnostics tab. */
    fun collect(privileged: PrivilegedData?, shizuku: Boolean): Pair<Facts, List<Section>> {
        val usageAccess = hasUsageAccess()
        val cores = Runtime.getRuntime().availableProcessors()
        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val meminfo = Shell.readFile("/proc/meminfo")?.let { Parsers.meminfo(it) } ?: emptyMap()
        val psi = Shell.readFile("/proc/pressure/memory")?.let { Parsers.psi(it) }
        val stat = StatFs(Environment.getDataDirectory().path)
        val ssm = ctx.getSystemService(StorageStatsManager::class.java)
        val physTotal = try { ssm.getTotalBytes(StorageManager.UUID_DEFAULT) } catch (_: Throwable) { stat.totalBytes }
        val bat = battery()
        val power = ctx.getSystemService(PowerManager::class.java)
        val (wa, ta, aa) = animationScales()
        val disp = display()
        val maxHz = disp?.supportedModes?.maxOfOrNull { it.refreshRate } ?: disp?.refreshRate ?: 60f
        val wallpaper = try { WallpaperManager.getInstance(ctx).wallpaperInfo?.let { it.loadLabel(pm).toString() } } catch (_: Throwable) { null }
        val a11y = try {
            ctx.getSystemService(AccessibilityManager::class.java)
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .map { it.resolveInfo.serviceInfo.packageName }.distinct()
        } catch (_: Throwable) { emptyList() }
        val launcher = pm.resolveCompat(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val freqs = coreFreqs(cores).let { own -> if (own.all { it.maxKhz == null } && privileged != null && privileged.coreFreqs.isNotEmpty()) privileged.coreFreqs else own }
        var apps = collectApps(usageAccess)
        if (privileged != null) {
            val mem = privileged.topMemory.associateBy { it.name }
            val cpu = privileged.cpu?.processes?.groupBy { it.name }?.mapValues { e -> e.value.sumOf { it.percent } } ?: emptyMap()
            apps = apps.map { a -> a.copy(standbyBucket = privileged.buckets[a.pkg], residentPssKb = mem[a.pkg]?.pssKb, cpuPercent = cpu[a.pkg]) }
        }
        val oneUi = Parsers.oneUiVersion(Shell.getprop("ro.build.version.oneui"))
        val variant = DeviceCatalog.identify(Build.MODEL)

        val facts = Facts(
            timestamp = System.currentTimeMillis(),
            model = Build.MODEL, variant = variant, androidRelease = Build.VERSION.RELEASE, sdk = Build.VERSION.SDK_INT,
            oneUi = oneUi, securityPatch = Build.VERSION.SECURITY_PATCH, uptimeMs = SystemClock.elapsedRealtime(),
            cores = cores, coreFreqs = freqs,
            totalRam = mi.totalMem, availRam = mi.availMem, lowMemThreshold = mi.threshold, lowMemory = mi.lowMemory,
            swapTotalKb = meminfo["SwapTotal"] ?: privileged?.memSummary?.swapTotalKb,
            swapFreeKb = meminfo["SwapFree"] ?: privileged?.memSummary?.let { s -> s.swapTotalKb?.let { t -> t - (s.swapUsedKb ?: 0) } },
            psi = psi,
            dataTotal = stat.totalBytes, dataFree = stat.availableBytes,
            batteryTempC = bat.tempC, batteryLevel = bat.level, charging = bat.charging, batteryHealthCode = bat.health,
            estFullCapacityMah = bat.estFullMah, cycleCount = bat.cycleCount,
            thermalStatus = thermalStatus(), thermalHeadroom = thermalHeadroom(),
            powerSave = power.isPowerSaveMode, windowAnim = wa, transitionAnim = ta, animatorAnim = aa,
            alwaysFinishActivities = try { Settings.Global.getInt(ctx.contentResolver, Settings.Global.ALWAYS_FINISH_ACTIVITIES, 0) == 1 } catch (_: Throwable) { false },
            devOptions = try { Settings.Global.getInt(ctx.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1 } catch (_: Throwable) { false },
            refreshHz = disp?.refreshRate ?: 60f, maxRefreshHz = maxHz,
            liveWallpaper = wallpaper, accessibilityServices = a11y, defaultLauncher = launcher,
            usageAccess = usageAccess, apps = apps, shizuku = shizuku, privileged = privileged,
            lmkReportSupported = ActivityManager.isLowMemoryKillReportSupported(),
            lowRamDevice = am.isLowRamDevice,
        )
        return facts to buildSections(facts, meminfo, bat, physTotal, disp)
    }

    private fun buildSections(f: Facts, meminfo: Map<String, Long>, bat: BatterySnapshot, physTotal: Long, disp: Display?): List<Section> {
        val S = SectionBuilder
        val device = listOf(
            Metric("Model", "${Build.MANUFACTURER} ${Build.MODEL}", Kind.REPORTED),
            Metric("Identified as", f.variant?.marketingName ?: "Unknown – not a Galaxy A23-family model", if (f.variant != null) Kind.REPORTED else Kind.UNAVAILABLE,
                if (f.variant == null) "Model-specific reference values are disabled." else null),
            Metric("Device / board", "${Build.DEVICE} / ${Build.BOARD} / ${Build.HARDWARE}"),
            Metric("SoC (reported)", if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else "–"),
            Metric("SoC (catalogue)", f.variant?.soc ?: "–", Kind.ESTIMATED, "From public spec sheets for this model number"),
            Metric("GPU (catalogue)", f.variant?.gpu ?: "–", Kind.ESTIMATED),
            Metric("Android", "${f.androidRelease} (API ${f.sdk})"),
            Metric("One UI", f.oneUi ?: "not exposed", if (f.oneUi != null) Kind.REPORTED else Kind.UNAVAILABLE),
            Metric("Build", Build.DISPLAY),
            Metric("Security patch", f.securityPatch),
            Metric("Kernel", System.getProperty("os.version") ?: "–"),
            Metric("CSC / region", Shell.getprop("ro.csc.sales_code") ?: "–"),
            Metric("Uptime since boot", dev.a23.perflab.util.Fmt.duration(f.uptimeMs), Kind.MEASURED),
        )
        val parts = Shell.readFile("/proc/cpuinfo")?.let { Parsers.cpuParts(it) } ?: emptyList()
        val cpu = mutableListOf(
            Metric("Cores", f.cores.toString()),
            Metric("Core types (/proc/cpuinfo)", if (parts.isEmpty()) "not exposed" else parts.groupingBy { it }.eachCount().entries.joinToString { "${it.value}× ${it.key}" },
                if (parts.isEmpty()) Kind.UNAVAILABLE else Kind.REPORTED),
            Metric("Layout (catalogue)", f.variant?.cpuLayout ?: "–", Kind.ESTIMATED),
        )
        f.coreFreqs.forEach { c ->
            cpu += if (c.maxKhz == null) Metric("CPU${c.cpu}", "frequency files not readable", Kind.UNAVAILABLE)
            else Metric("CPU${c.cpu}", "now ${S.mhz(c.curKhz)} · max ${S.mhz(c.maxKhz)} · cap ${S.mhz(c.scalingMaxKhz)}", Kind.MEASURED, c.governor?.let { "governor: $it" })
        }
        val mem = listOf(
            Metric("Total RAM (kernel)", S.bytes(f.totalRam), Kind.REPORTED, "≈ ${DeviceCatalog.ramTierGb(f.totalRam)} GB model"),
            Metric("Available now", "${S.bytes(f.availRam)} (${S.pct(100.0 * f.availRam / f.totalRam)})", Kind.MEASURED),
            Metric("Low-memory threshold", S.bytes(f.lowMemThreshold), Kind.REPORTED),
            Metric("System in low-memory state", if (f.lowMemory) "YES" else "no", Kind.MEASURED),
            Metric("Cached (page cache)", meminfo["Cached"]?.let { S.bytes(it * 1024) } ?: "–", if (meminfo.isEmpty()) Kind.UNAVAILABLE else Kind.MEASURED),
            Metric("Swap (zRAM + RAM Plus)", f.swapTotalKb?.let { "${S.bytes((it - (f.swapFreeKb ?: 0)) * 1024)} used of ${S.bytes(it * 1024)}" } ?: "not exposed",
                if (f.swapTotalKb == null) Kind.UNAVAILABLE else Kind.MEASURED),
            Metric("Memory pressure (PSI some avg60)", f.memoryPsi?.let { "${S.d2(it.someAvg60)} % (avg10 ${S.d2(it.someAvg10)} %)" } ?: "not exposed (Shizuku may read it)", if (f.memoryPsi == null) Kind.UNAVAILABLE else Kind.MEASURED,
                "share of time at least one task was stalled waiting for memory"),
            Metric("Direct-reclaim stalls since boot", f.privileged?.vmstat?.takeIf { it.isNotEmpty() }?.let { vm ->
                val st = Parsers.allocStalls(vm); "$st (${S.d1(st / (f.uptimeMs / 3_600_000.0).coerceAtLeast(0.1))}/hour)" } ?: "readable with Shizuku",
                if (f.privileged?.vmstat.isNullOrEmpty()) Kind.UNAVAILABLE else Kind.MEASURED, "times an app had to wait while the kernel freed memory"),
            Metric("Swap-ins since boot (pswpin)", f.privileged?.vmstat?.get("pswpin")?.toString() ?: "readable with Shizuku",
                if (f.privileged?.vmstat?.get("pswpin") == null) Kind.UNAVAILABLE else Kind.MEASURED),
            Metric("Low-memory kills reported by Android", if (f.lmkReportSupported) "supported (REASON_LOW_MEMORY)" else "not supported – kills appear as SIGKILL", Kind.REPORTED),
            Metric("Android low-RAM device mode", if (f.lowRamDevice) "yes" else "no", Kind.REPORTED),
            Metric("This app's own memory (PSS)", S.bytes(android.os.Debug.getPss() * 1024), Kind.MEASURED),
        )
        val fs = Shell.readFile("/proc/mounts")?.let { Parsers.dataFilesystem(it) }
        val storage = listOf(
            Metric("Physical capacity", S.bytes(physTotal), Kind.REPORTED),
            Metric("/data size", S.bytes(f.dataTotal), Kind.REPORTED),
            Metric("Free", "${S.bytes(f.dataFree)} (${S.pct(100.0 * f.dataFree / f.dataTotal)})", Kind.MEASURED),
            Metric("Filesystem", fs ?: "not exposed", if (fs == null) Kind.UNAVAILABLE else Kind.REPORTED),
            Metric("Storage type (catalogue)", f.variant?.storageType ?: "–", Kind.ESTIMATED),
            Metric("Flash wear / health", f.privileged?.ufsHealth?.takeIf { it.isNotEmpty() }?.entries?.joinToString { "${it.key}=${it.value}" }
                ?: "Not exposed to apps; Android provides no public flash-health API", if (f.privileged?.ufsHealth.isNullOrEmpty()) Kind.UNAVAILABLE else Kind.REPORTED),
        )
        val healthNames = mapOf(1 to "unknown", 2 to "good", 3 to "overheat", 4 to "dead", 5 to "over-voltage", 6 to "failure", 7 to "cold")
        val battery = mutableListOf(
            Metric("Level", f.batteryLevel?.let { "$it %" } ?: "–", Kind.MEASURED),
            Metric("Status", if (f.charging) "charging / full" else "discharging", Kind.MEASURED),
            Metric("Temperature", bat.tempC?.let { "${S.d1(it)} °C" } ?: "–", Kind.MEASURED),
            Metric("Voltage", bat.voltageMv?.let { "$it mV" } ?: "–", Kind.MEASURED),
            Metric("Current now", bat.currentNowUa?.let { "${it / 1000} mA" } ?: "not exposed", if (bat.currentNowUa == null) Kind.UNAVAILABLE else Kind.MEASURED,
                "Sign and units vary between OEM fuel gauges"),
            Metric("Health flag", bat.health?.let { healthNames[it] ?: it.toString() } ?: "–", Kind.REPORTED, "Coarse Android flag; 'good' does not mean full capacity"),
            Metric("Charge counter", bat.chargeCounterUah?.let { "${it / 1000} mAh" } ?: "not exposed", if (bat.chargeCounterUah == null) Kind.UNAVAILABLE else Kind.MEASURED),
            Metric("Estimated full-charge capacity", f.estFullCapacityMah?.let { est ->
                val design = f.variant?.designCapacityMah
                if (design != null) "${est.toInt()} mAh ≈ ${S.pct(100 * est / design)} of $design mAh design" else "${est.toInt()} mAh"
            } ?: "needs 15–100 % charge and a readable charge counter", Kind.ESTIMATED,
                "charge counter ÷ state of charge; fuel-gauge accuracy is typically ±5–10 %. Repeat at different levels."),
            Metric("Cycle count (Android 14 API)", f.cycleCount?.toString() ?: "not reported by this firmware", if (f.cycleCount == null) Kind.UNAVAILABLE else Kind.REPORTED),
        )
        f.privileged?.samsungBattery?.forEach { (k, v) -> battery += Metric("Samsung: $k", v, Kind.REPORTED, "from dumpsys battery via Shizuku") }
        val thermalNames = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")
        val thermal = mutableListOf(
            Metric("Thermal status (PowerManager)", f.thermalStatus?.let { thermalNames.getOrElse(it) { it.toString() } } ?: "–", Kind.REPORTED),
            Metric("Thermal headroom (10 s forecast)", f.thermalHeadroom?.let { S.d2(it.toDouble()) + " (1.0 = severe throttling)" } ?: "not supported by this HAL", if (f.thermalHeadroom == null) Kind.UNAVAILABLE else Kind.REPORTED),
        )
        f.privileged?.thermal?.sensors?.take(16)?.forEach { thermal += Metric("Sensor ${it.name}", "${S.d1(it.celsius)} °C" + if (it.status > 0) " · throttling ${it.status}" else "", Kind.MEASURED) }
        val config = listOf(
            Metric("Power saving mode", if (f.powerSave) "ON" else "off", Kind.REPORTED),
            Metric("Animation scales (window/transition/animator)", "${f.windowAnim} / ${f.transitionAnim} / ${f.animatorAnim}", Kind.REPORTED),
            Metric("Refresh rate now / max", "${f.refreshHz.toInt()} Hz / ${f.maxRefreshHz.toInt()} Hz", Kind.MEASURED,
                disp?.supportedModes?.joinToString { "${it.refreshRate.toInt()}Hz" }?.let { "modes: $it" }),
            Metric("Samsung motion smoothness setting", f.privileged?.refreshRateMode ?: "readable with Shizuku", if (f.privileged?.refreshRateMode == null) Kind.UNAVAILABLE else Kind.REPORTED),
            Metric("Adaptive battery", f.privileged?.adaptiveBattery ?: "readable with Shizuku", if (f.privileged?.adaptiveBattery == null) Kind.UNAVAILABLE else Kind.REPORTED),
            Metric("Developer options", if (f.devOptions) "enabled" else "disabled"),
            Metric("\"Don't keep activities\"", if (f.alwaysFinishActivities) "ON (harmful)" else "off"),
            Metric("Live wallpaper", f.liveWallpaper ?: "none (static)"),
            Metric("Enabled accessibility services", f.accessibilityServices.ifEmpty { listOf("none") }.joinToString()),
            Metric("Default launcher", f.defaultLauncher ?: "–"),
            Metric("Usage Access granted", if (f.usageAccess) "yes" else "no – per-app usage and storage hidden"),
            Metric("Shizuku", if (f.shizuku) "connected" else "not connected – advanced diagnostics hidden"),
        )
        return listOf(
            Section("device", "Device & firmware", device),
            Section("cpu", "Processor", cpu),
            Section("memory", "Memory", mem),
            Section("storage", "Storage", storage),
            Section("battery", "Battery", battery),
            Section("thermal", "Thermal", thermal),
            Section("config", "Configuration", config),
        )
    }

    companion object {
        val SENSITIVE = setOf(
            "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.CAMERA", "android.permission.RECORD_AUDIO", "android.permission.READ_CONTACTS",
            "android.permission.READ_SMS", "android.permission.READ_CALL_LOG", "android.permission.BODY_SENSORS",
            "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_EXTERNAL_STORAGE", "android.permission.ACTIVITY_RECOGNITION",
        )
    }
}

private object SectionBuilder {
    fun bytes(b: Long?) = dev.a23.perflab.util.Fmt.bytes(b)
    fun pct(v: Double?) = dev.a23.perflab.util.Fmt.pct(v)
    fun mhz(k: Long?) = dev.a23.perflab.util.Fmt.mhz(k)
    fun d1(v: Double?) = dev.a23.perflab.util.Fmt.d1(v)
    fun d2(v: Double?) = dev.a23.perflab.util.Fmt.d2(v)
}

// Int-flag PackageManager overloads: deprecated on API 33+ but the only ones available on Android 11/12 (minSdk 30).
@Suppress("DEPRECATION")
private fun PackageManager.installedPackagesCompat(flags: Int): List<PackageInfo> = getInstalledPackages(flags)

@Suppress("DEPRECATION")
private fun PackageManager.receiversCompat(i: Intent, flags: Int) = queryBroadcastReceivers(i, flags)

@Suppress("DEPRECATION")
private fun PackageManager.activitiesCompat(i: Intent, flags: Int) = queryIntentActivities(i, flags)

@Suppress("DEPRECATION")
private fun PackageManager.resolveCompat(i: Intent, flags: Int) = resolveActivity(i, flags)
