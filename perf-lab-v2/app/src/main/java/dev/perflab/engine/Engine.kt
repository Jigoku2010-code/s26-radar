package dev.perflab.engine

import android.provider.Settings
import dev.perflab.bench.BenchCompare
import dev.perflab.bench.BenchRun
import dev.perflab.diag.DeviceCatalog
import dev.perflab.diag.Facts
import dev.perflab.model.BenefitType
import dev.perflab.model.Category
import dev.perflab.model.OptAction
import dev.perflab.model.Recommendation
import dev.perflab.model.Requirement
import dev.perflab.model.SettingsTarget
import dev.perflab.model.Severity
import dev.perflab.model.Tab
import dev.perflab.diag.Parsers
import dev.perflab.util.Fmt

/**
 * Turns measured facts into an individual plan. Every rule fires only on an observation from
 * this device; thresholds and their rationale are documented next to each rule and in
 * docs/RESEARCH.md. Nothing generic is recommended "just because".
 */
object Engine {
    private const val DAY = 86_400_000L

    object T {
        val appDetails = { pkg: String -> SettingsTarget("App info", "android.settings.APPLICATION_DETAILS_SETTINGS", "package:$pkg") }
        val uninstall = { pkg: String -> SettingsTarget("Uninstall", "android.intent.action.DELETE", "package:$pkg") }
        val storage = SettingsTarget("Storage settings", "android.settings.INTERNAL_STORAGE_SETTINGS")
        val deviceCare = SettingsTarget("Device care", launchPackage = "com.samsung.android.lool")
        val batteryOpt = SettingsTarget("Battery optimisation list", "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS")
        val batterySaver = SettingsTarget("Power saving", "android.settings.BATTERY_SAVER_SETTINGS")
        val devOptions = SettingsTarget("Developer options", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS")
        val display = SettingsTarget("Display settings", "android.settings.DISPLAY_SETTINGS")
        val accessibility = SettingsTarget("Accessibility", "android.settings.ACCESSIBILITY_SETTINGS")
        val wallpaper = SettingsTarget("Wallpaper", "android.intent.action.SET_WALLPAPER")
        val usageAccess = SettingsTarget("Usage access", "android.settings.USAGE_ACCESS_SETTINGS")
        val defaultApps = SettingsTarget("Default apps", "android.settings.MANAGE_DEFAULT_APPS_SETTINGS")
        val shizukuApp = SettingsTarget("Open Shizuku", launchPackage = "moe.shizuku.privileged.api")
        val gameBooster = SettingsTarget("Game Launcher", launchPackage = "com.samsung.android.game.gamehome")
        val updates = SettingsTarget("Software update", "android.settings.SYSTEM_UPDATE_SETTINGS", fallbackAction = "android.settings.DEVICE_INFO_SETTINGS")
    }

    fun analyse(f: Facts, benchmarks: List<BenchRun> = emptyList()): List<Recommendation> {
        val r = ArrayList<Recommendation>()
        storage(f, r); memory(f, r); stability(f, r); launches(f, r, benchmarks); thermal(f, r, benchmarks); cpu(f, r); battery(f, r)
        configuration(f, r); apps(f, r); system(f, r); advanced(f, r); access(f, r)
        return r.sortedWith(compareBy({ it.severity.rank }, { it.title }))
    }

    // ---------------------------------------------------------------- storage
    private fun storage(f: Facts, r: MutableList<Recommendation>) {
        val freePct = 100.0 * f.dataFree / f.dataTotal
        // Rationale: f2fs needs free segments for garbage collection; when /data is nearly full, foreground GC and
        // fragmentation raise write latency. Android itself flags "low storage" at 5 % / 500 MB. RAM Plus swap also lives here.
        val sev = when {
            freePct < 5 || f.dataFree < 2L shl 30 -> Severity.CRITICAL
            freePct < 10 -> Severity.HIGH
            freePct < 15 -> Severity.MODERATE
            else -> null
        }
        if (sev != null) {
            val big = f.apps.filter { (it.totalBytes ?: 0) > 0 }.sortedByDescending { it.totalBytes }.take(5)
            r += Recommendation(
                "storage_low", "Free up internal storage", sev, Category.GUIDED,
                "Only ${Fmt.pct(freePct)} (${Fmt.bytes(f.dataFree)}) of internal storage is free.",
                listOf("Free: ${Fmt.bytes(f.dataFree)} of ${Fmt.bytes(f.dataTotal)}") +
                    big.map { "${it.label}: ${Fmt.bytes(it.totalBytes)}" }.ifEmpty { listOf("Grant Usage Access to see which apps use the space") },
                "Move photos/videos off the phone, uninstall unused apps, clear large app caches. Target ≥ 15–20 % free.",
                "Lower write latency during app installs/updates and database writes; room for RAM Plus swap and f2fs garbage collection.",
                BenefitType.MEASURABLE, "None if you back up media first. Never delete what you have not backed up.",
                "Yes – deleted files are only recoverable from your backup.",
                listOf("Open Storage settings and review the largest categories.", "Back up Camera/DCIM to a PC or cloud, then delete local copies.",
                    "Use the Apps tab ▸ sort by size to remove unused large apps.", "Run the storage benchmark again to compare sync-write latency."),
                Requirement.MANUAL, listOf(OptAction.Open(T.storage), OptAction.Navigate(Tab.APPS, "Show apps by size")),
            )
        }
        val lat = f.privileged?.diskLatencyMs
        if (lat != null && lat >= 20) {
            r += Recommendation(
                "storage_latency", "Storage write latency is high", if (lat >= 50) Severity.HIGH else Severity.MODERATE, Category.GUIDED,
                "Android's own disk probe reports $lat ms for a small synchronous write.",
                listOf("dumpsys diskstats latency: $lat ms (healthy UFS 2.x is typically single-digit ms)", "Free storage: ${Fmt.pct(freePct)}"),
                "Check free space first; then run the storage benchmark twice (idle, unplugged). Persistently high sync-write latency with plenty of free space can indicate flash ageing, which no app can repair.",
                "Identifies whether storage is a real bottleneck before you spend effort elsewhere.",
                BenefitType.DIAGNOSTIC, "None.", "N/A – measurement only.",
                listOf("Tests tab ▸ run with Storage enabled.", "Compare sync-write p99 with later runs."), Requirement.SHIZUKU,
                listOf(OptAction.Navigate(Tab.BENCHMARK, "Open Benchmark")),
            )
        }
    }

    // ---------------------------------------------------------------- memory
    private fun memory(f: Facts, r: MutableList<Recommendation>) {
        val availPct = 100.0 * f.availRam / f.totalRam
        val tier = DeviceCatalog.ramTierGb(f.totalRam)
        val swapUsedPct = if (f.swapTotalKb != null && f.swapTotalKb > 0) 100.0 * (f.swapTotalKb - (f.swapFreeKb ?: 0)) / f.swapTotalKb else null
        val psi = f.memoryPsi?.someAvg60
        val evidence = mutableListOf(
            "Available RAM: ${Fmt.bytes(f.availRam)} (${Fmt.pct(availPct)}) of ${Fmt.bytes(f.totalRam)} (≈$tier GB model)",
            "Low-memory flag: ${f.lowMemory}",
        )
        swapUsedPct?.let { evidence += "Swap in use: ${Fmt.pct(it)} of ${Fmt.bytes(f.swapTotalKb!! * 1024)}" }
        psi?.let { evidence += "Memory PSI (some, 60 s): ${Fmt.d2(it)} %" }
        f.privileged?.memSummary?.lostRamKb?.let { evidence += "Lost RAM (dumpsys): ${Fmt.bytes(it * 1024)}" }
        // Rationale: when availMem nears the low-memory threshold, lmkd kills cached apps → more cold starts; heavy swap
        // means zRAM compression work on every app switch. PSI "some" > 10 % means tasks regularly stall on memory.
        val pressured = f.lowMemory || availPct < 12 || (psi != null && psi > 10) || (swapUsedPct != null && swapUsedPct > 80)
        if (pressured) {
            val top = f.privileged?.topMemory?.filterNot { it.name.startsWith("system") || it.name.contains("surfaceflinger") }?.take(6)
            r += Recommendation(
                "memory_pressure", "Memory pressure is limiting multitasking", if (f.lowMemory || (psi ?: 0.0) > 20) Severity.HIGH else Severity.MODERATE, Category.GUIDED,
                "The system is short of free memory, so apps are killed and restarted (cold starts) and zRAM works harder.",
                evidence + (top?.map { "Resident: ${it.name} ${Fmt.bytes(it.pssKb * 1024)}" } ?: listOf("Connect Shizuku to see which processes hold the memory")),
                "Find which apps stay resident (Apps tab, Shizuku), uninstall or put to deep sleep the ones you do not need, remove heavy widgets/live wallpaper. Then decide RAM Plus with an A/B benchmark (see the RAM Plus item).",
                "Fewer app reloads when switching apps; less zRAM CPU overhead.", BenefitType.MEASURABLE,
                "Deep-sleeping an app delays its notifications.", "Yes – undo in Device care ▸ Battery ▸ Background usage limits.",
                listOf("Apps tab ▸ check \"resident memory\" and \"background\" columns.", "Device care ▸ Battery ▸ Background usage limits ▸ Deep sleeping apps: add apps you rarely use.",
                    "Restart the phone, wait 5 min, run Diagnostics again and compare available RAM."),
                Requirement.MANUAL, listOf(OptAction.Open(T.deviceCare), OptAction.Navigate(Tab.APPS, "Show apps")),
            )
        }
        // RAM Plus: evidence is mixed (see research). Recommend an experiment, not a verdict.
        if (f.swapTotalKb != null && f.swapTotalKb > 0) {
            r += Recommendation(
                "ram_plus_ab", "Decide RAM Plus with a measured A/B test", Severity.LOW, Category.GUIDED,
                "RAM Plus adds storage-backed virtual memory. Public evidence is mixed: it can keep more apps cached on a ${tier} GB phone but adds flash writes and swap latency.",
                evidence + listOf("Free storage: ${Fmt.bytes(f.dataFree)} (RAM Plus swap needs space here)"),
                "Run a baseline benchmark with app-switch notes, switch RAM Plus off (or to the smallest size), reboot, use the phone normally for a day, benchmark again. Keep whichever setting measures and feels better.",
                if (tier <= 4) "On a ${tier} GB phone RAM Plus is usually what keeps a few apps alive in the background – keep it ON unless storage is nearly full; test a larger size if apps keep reloading."
                else if (tier <= 6) "On ${tier} GB, RAM Plus usually helps keep apps in memory; turning it off mainly helps if storage is slow or nearly full."
                else "On $tier GB, RAM Plus rarely helps; turning it off can reduce flash writes.",
                BenefitType.MEASURABLE, "A reboot is required after each change.", "Yes – toggle back in Device care ▸ Memory ▸ RAM Plus.",
                listOf("Tests tab ▸ run full benchmark ▸ mark as baseline.", "Device care ▸ Memory ▸ RAM Plus ▸ Off (or 2 GB) ▸ Restart.",
                    "After a day of normal use, run the benchmark again and compare.", "Also note how often apps reload when you switch back to them."),
                Requirement.MANUAL, listOf(OptAction.Open(T.deviceCare)), "Mixed public evidence – decided by your own measurements",
            )
        }
        // Long uptime: process leaks/fragmentation accumulate; a restart is measurable and free.
        if (f.uptimeMs > 7 * DAY) {
            r += Recommendation(
                "restart", "Restart the phone (and consider auto-restart)", Severity.LOW, Category.GUIDED,
                "The phone has been running for ${Fmt.duration(f.uptimeMs)} without a reboot.",
                listOf("Uptime: ${Fmt.duration(f.uptimeMs)}", "Available RAM now: ${Fmt.pct(availPct)}"),
                "Restart now; optionally enable Device care ▸ Auto optimisation ▸ Auto restart (weekly, at night).",
                "Clears leaked memory, stuck wakelocks and fragmented RAM. Compare available RAM before/after.",
                BenefitType.STABILITY, "None.", "N/A", listOf("Hold power ▸ Restart.", "Run Diagnostics again after 5 minutes."), Requirement.MANUAL,
                listOf(OptAction.Open(T.deviceCare)),
            )
        }
    }

    // ---------------------------------------------------------------- thermal
    private fun thermal(f: Facts, r: MutableList<Recommendation>, benchmarks: List<BenchRun>) {
        val idleHot = (f.batteryTempC ?: 0.0) >= 40 && !f.charging
        val status = f.thermalStatus ?: 0
        val headroom = f.thermalHeadroom
        if (status >= 2 || idleHot || (headroom != null && headroom >= 0.85f)) {
            val ev = mutableListOf("Battery temperature: ${f.batteryTempC} °C (charging: ${f.charging})", "Thermal status: $status", "Headroom: ${headroom ?: "n/a"}")
            f.privileged?.cpu?.processes?.take(5)?.forEach { ev += "CPU: ${it.name} ${Fmt.d1(it.percent)} %" }
            f.privileged?.thermal?.sensors?.filter { it.status > 0 }?.forEach { ev += "Throttling sensor: ${it.name} ${it.celsius} °C" }
            r += Recommendation(
                "thermal_now", "The phone is running hot right now", if (status >= 3) Severity.CRITICAL else Severity.HIGH, Category.GUIDED,
                "Heat makes the firmware lower CPU/GPU frequency, which feels exactly like an old slow phone.",
                ev, "Find the heat source: an app using CPU in the background, charging while gaming/navigating, a thick case, sun. Do not use apps that 'disable throttling'.",
                "Restores full clock speeds once temperature drops.", BenefitType.STABILITY,
                "None.", "N/A", listOf("Close or deep-sleep the app at the top of the CPU list (Shizuku).", "Avoid heavy use while fast-charging.", "Remove the case during long gaming/navigation sessions."),
                Requirement.MANUAL, listOf(OptAction.Navigate(Tab.CPU_RAM, "Show CPU & thermal")),
            )
        }
        val latest = benchmarks.lastOrNull { it.sustained.isNotEmpty() }
        val ratio = latest?.let { BenchCompare.sustainedRatio(it.sustained) }
        if (ratio != null && ratio < 0.75) {
            r += Recommendation(
                "sustained_throttle", "Strong throttling under sustained load", if (ratio < 0.6) Severity.HIGH else Severity.MODERATE, Category.GUIDED,
                "In the sustained test, performance fell to ${Fmt.pct(ratio * 100)} of the starting value.",
                listOf("Sustained ratio: ${Fmt.pct(ratio * 100)}", "Peak battery temperature: ${latest.sustained.maxOfOrNull { it.batteryTempC ?: 0.0 }} °C",
                    "Test conditions: ${latest.conditions}"),
                "Expected on a passively-cooled phone, but a big drop at moderate temperature suggests background load or poor heat dissipation (case). Re-test unplugged, without case, at room temperature.",
                "Knowing whether heat (not age) is your limit tells you where to focus.", BenefitType.DIAGNOSTIC,
                "None.", "N/A", listOf("Tests ▸ Sustained 10 min, unplugged, case off.", "Compare with the previous run."), Requirement.NONE,
                listOf(OptAction.Navigate(Tab.BENCHMARK, "Open Benchmark")),
            )
        }
    }

    // ---------------------------------------------------------------- cpu
    private fun cpu(f: Facts, r: MutableList<Recommendation>) {
        val capped = f.coreFreqs.filter { it.maxKhz != null && it.scalingMaxKhz != null && it.scalingMaxKhz < it.maxKhz * 0.95 }
        if (capped.isNotEmpty()) {
            r += Recommendation(
                "cpu_capped", "CPU frequency is capped right now", if (capped.size >= f.cores / 2) Severity.HIGH else Severity.MODERATE, Category.GUIDED,
                "${capped.size} of ${f.cores} cores have a current frequency limit below their hardware maximum.",
                capped.map { "CPU${it.cpu}: limit ${Fmt.mhz(it.scalingMaxKhz)} of ${Fmt.mhz(it.maxKhz)}" } +
                    listOf("Power saving: ${f.powerSave}", "Thermal status: ${f.thermalStatus}", "Battery: ${f.batteryTempC} °C"),
                "If power saving is on, it is the cause. Otherwise the cap is thermal or a Samsung performance policy; let the phone cool and re-check.",
                "Caps directly reduce CPU speed; removing their cause restores it.", BenefitType.MEASURABLE,
                "None.", "N/A", listOf("Disable power saving if it is on.", "Let the phone cool for 10 minutes, then run Diagnostics again."), Requirement.NONE,
                listOf(OptAction.Open(T.batterySaver)),
            )
        }
        val v = f.variant
        if (v != null) {
            val maxes = f.coreFreqs.mapNotNull { it.maxKhz }.distinct().sortedDescending()
            if (maxes.isNotEmpty() && maxes.first() < v.expectedMaxFreqKhz.first() * 0.9) {
                r += Recommendation(
                    "cpu_lower_max", "CPU maximum frequency below the chip's specification", Severity.INFO, Category.GUIDED,
                    "The fastest core reports ${Fmt.mhz(maxes.first())}, the specification is ${Fmt.mhz(v.expectedMaxFreqKhz.first())}.",
                    listOf("Reported max per cluster: ${maxes.joinToString { Fmt.mhz(it) }}"),
                    "Usually firmware policy (Samsung binning/thermal tables) and not fixable without root. Informational.",
                    "Explains a lower ceiling.", BenefitType.DIAGNOSTIC, "–", "–", listOf("No action needed."), Requirement.NONE,
                    confidence = "Measured; cause not determinable without root",
                )
            }
        }
        if (f.powerSave) {
            r += Recommendation(
                "power_save_on", "Power saving mode is on", Severity.HIGH, Category.GUIDED,
                "Power saving limits CPU speed, background data and (on One UI) refresh rate.",
                listOf("PowerManager.isPowerSaveMode = true", "Battery: ${f.batteryLevel} %"),
                "Turn it off when you need speed; check that it is not set to switch on automatically at a high battery level.",
                "Full CPU frequency and 120 Hz again.", BenefitType.MEASURABLE, "Shorter battery life while off.", "Yes",
                listOf("Settings ▸ Battery ▸ Power saving ▸ Off.", "Check 'Turn on automatically' threshold."), Requirement.MANUAL,
                listOf(OptAction.Open(T.batterySaver)),
            )
        }
    }

    // ---------------------------------------------------------------- battery
    private fun battery(f: Facts, r: MutableList<Recommendation>) {
        val design = f.variant?.designCapacityMah ?: return
        val est = f.estFullCapacityMah ?: return
        val pct = 100 * est / design
        if (pct < 80) {
            r += Recommendation(
                "battery_worn", "Battery capacity appears degraded", if (pct < 70) Severity.HIGH else Severity.MODERATE, Category.GUIDED,
                "Estimated full-charge capacity is ${est.toInt()} mAh, about ${Fmt.pct(pct)} of the $design mAh design.",
                listOf("Estimate = charge counter ÷ charge level (±5–10 %). Repeat at different levels to confirm.") +
                    (f.cycleCount?.let { listOf("Cycle count: $it") } ?: emptyList()) +
                    f.privileged?.samsungBattery?.map { "${it.key}: ${it.value}" }.orEmpty(),
                "Confirm with Samsung Members ▸ Diagnostics ▸ Battery status. A worn battery mainly costs runtime; under high load an aged cell sags in voltage and runs warmer. There is no documented Samsung equivalent of age-based CPU throttling, so expect mainly endurance and heat benefits from a replacement.",
                "Longer runtime, less heat and fewer voltage-sag shutdowns after a battery replacement.", BenefitType.BATTERY,
                "Replacement requires opening the phone – use an authorised service centre.", "N/A",
                listOf("Samsung Members ▸ Support ▸ Phone diagnostics ▸ Battery status.", "Get a quote for a battery replacement if it shows 'Weak' or 'Bad'."),
                Requirement.MANUAL, confidence = "Estimate – verify with Samsung diagnostics",
            )
        }
    }

    // ---------------------------------------------------------------- configuration / UI
    private fun configuration(f: Facts, r: MutableList<Recommendation>) {
        if (f.alwaysFinishActivities) {
            r += Recommendation(
                "dont_keep_activities", "\"Don't keep activities\" is enabled", Severity.CRITICAL, Category.INTERFACE,
                "This developer option destroys every app screen as soon as you leave it, so every return is a slow reload.",
                listOf("Settings.Global.always_finish_activities = 1"),
                "Turn it off in Developer options.", "Much faster app switching.", BenefitType.MEASURABLE, "None.", "Yes",
                listOf("Developer options ▸ Apps ▸ Don't keep activities ▸ Off."), Requirement.MANUAL, listOf(OptAction.Open(T.devOptions)),
            )
        }
        val wa = f.windowAnim ?: 1f; val ta = f.transitionAnim ?: 1f; val aa = f.animatorAnim ?: 1f
        if (wa > 0.5f || ta > 0.5f || aa > 0.5f) {
            r += Recommendation(
                "animations", "Shorten system animations to 0.5×", Severity.LOW, Category.INTERFACE,
                "Animation scales are $wa / $ta / $aa. Every app open, close and transition waits for these animations.",
                listOf("window=$wa, transition=$ta, animator=$aa"),
                "Set window, transition and animator scales to 0.5×. (0× is not recommended: some apps rely on animator callbacks and One UI looks abrupt.)",
                "Transitions finish in half the time. This improves PERCEIVED responsiveness only – the CPU does not get faster.",
                BenefitType.PERCEIVED, "None. Some animations look faster.", "Yes – one tap rollback in the Reports ▸ Change log.",
                listOf("With Shizuku or WRITE_SECURE_SETTINGS: tap 'Apply 0.5×' below.", "Manually: Developer options ▸ Drawing ▸ the three animation scales ▸ 0.5×."),
                Requirement.MANUAL,
                listOf(
                    OptAction.SetGlobalSetting(Settings.Global.WINDOW_ANIMATION_SCALE, "0.5", "Window animation 0.5×"),
                    OptAction.SetGlobalSetting(Settings.Global.TRANSITION_ANIMATION_SCALE, "0.5", "Transition animation 0.5×"),
                    OptAction.SetGlobalSetting(Settings.Global.ANIMATOR_DURATION_SCALE, "0.5", "Animator duration 0.5×"),
                    OptAction.Open(T.devOptions),
                ),
            )
        }
        if (f.maxRefreshHz >= 100 && f.refreshHz < 70 && !f.powerSave) {
            r += Recommendation(
                "refresh", "Display is running at ${f.refreshHz.toInt()} Hz although ${f.maxRefreshHz.toInt()} Hz is available", Severity.LOW, Category.INTERFACE,
                "Motion smoothness appears set to Standard (or the display is idling).",
                listOf("Current mode: ${f.refreshHz} Hz, max ${f.maxRefreshHz} Hz", "Samsung setting: ${f.privileged?.refreshRateMode ?: "n/a"}"),
                "Settings ▸ Display ▸ Motion smoothness ▸ Adaptive.", "Scrolling looks twice as smooth. Perceived only – apps do not compute faster; costs some battery.",
                BenefitType.PERCEIVED, "Higher battery use (roughly 5–10 % in typical reports).", "Yes",
                listOf("Display ▸ Motion smoothness ▸ Adaptive."), Requirement.MANUAL, listOf(OptAction.Open(T.display)),
                "Measured now; the display may also drop to 60 Hz when idle",
            )
        }
        if (f.liveWallpaper != null) {
            r += Recommendation(
                "live_wallpaper", "Live wallpaper in use", Severity.LOW, Category.INTERFACE,
                "\"${f.liveWallpaper}\" renders continuously behind the launcher.",
                listOf("WallpaperManager.getWallpaperInfo = ${f.liveWallpaper}"),
                "Use a static wallpaper.", "Less GPU/CPU work on the home screen; smoother launcher on a warm phone.",
                BenefitType.MEASURABLE, "Cosmetic only.", "Yes", listOf("Long-press home ▸ Wallpapers ▸ pick a static image."), Requirement.MANUAL,
                listOf(OptAction.Open(T.wallpaper)),
            )
        }
        val thirdPartyA11y = f.accessibilityServices.filter { pkg -> f.apps.firstOrNull { it.pkg == pkg }?.system == false }
        if (thirdPartyA11y.isNotEmpty()) {
            r += Recommendation(
                "accessibility", "Third-party accessibility services are active", Severity.MODERATE, Category.GUIDED,
                "Accessibility services receive events for every screen change; heavy ones are a known cause of system-wide UI lag.",
                thirdPartyA11y.map { pkg -> "Active: ${f.apps.firstOrNull { it.pkg == pkg }?.label ?: pkg}" },
                "Keep only services you actively need (password managers, automation you use). Disable the others.",
                "Less work on every UI event.", BenefitType.MEASURABLE, "The disabled app's accessibility feature stops.", "Yes – re-enable in Accessibility.",
                listOf("Settings ▸ Accessibility ▸ Installed apps ▸ turn off unneeded services."), Requirement.MANUAL, listOf(OptAction.Open(T.accessibility)),
            )
        }
        val launcherGfx = f.privileged?.launcherGfx
        if (launcherGfx != null && launcherGfx.totalFrames > 300 && launcherGfx.jankyPercent > 15) {
            r += Recommendation(
                "launcher_jank", "Home screen drops many frames", if (launcherGfx.jankyPercent > 30) Severity.HIGH else Severity.MODERATE, Category.INTERFACE,
                "${Fmt.d1(launcherGfx.jankyPercent)} % of ${launcherGfx.totalFrames} launcher frames were janky.",
                listOf("90th percentile frame: ${launcherGfx.p90} ms, 99th: ${launcherGfx.p99} ms", "Default launcher: ${f.defaultLauncher}"),
                "Reduce widgets (especially ones that refresh often), use a static wallpaper, clear One UI Home's cache (not data), then re-measure with the launcher test.",
                "Smoother home screen and app drawer.", BenefitType.MEASURABLE, "Clearing cache is safe; clearing DATA would reset your layout – do not.", "Yes",
                listOf("Tests ▸ Launcher smoothness test to get a clean number.", "App info ▸ One UI Home ▸ Storage ▸ Clear cache."),
                Requirement.SHIZUKU, listOf(OptAction.Open(T.appDetails(f.defaultLauncher ?: "com.sec.android.app.launcher"))),
            )
        }
    }

    // ---------------------------------------------------------------- apps
    private fun apps(f: Facts, r: MutableList<Recommendation>) {
        val now = f.timestamp
        val user = f.apps.filter { !it.system || it.updatedSystem }
        val boosters = user.filter { a -> !a.system && KnownPackages.boosterPatterns.any { a.pkg.lowercase().contains(it) || a.label.lowercase().replace(" ", "").contains(it) } }
        if (boosters.isNotEmpty()) {
            r += Recommendation(
                "boosters", "Remove cleaner / booster / task-killer apps", Severity.HIGH, Category.GUIDED,
                "These apps kill background processes, forcing slow cold starts, and often run their own background services and ads.",
                boosters.map { "${it.label} (${it.pkg})" + (it.fgsMs30d?.let { ms -> " · background service ${ms / 60000} min in 30 d" } ?: "") },
                "Uninstall them. Android's low-memory killer already manages memory; Samsung Device care covers storage cleanup.",
                "Fewer cold starts and less background CPU.", BenefitType.MEASURABLE, "None.", "Yes – reinstall from the store.",
                listOf("Tap Uninstall for each."), Requirement.MANUAL, boosters.take(3).map { OptAction.Open(T.uninstall(it.pkg)) },
            )
        }
        if (f.usageAccess) {
            // Background activity: foreground-service time far above actual use.
            val bg = user.filter { (it.fgsMs30d ?: 0) > 3 * 3_600_000L && (it.fgsMs30d ?: 0) > 4 * (it.foregroundMs30d ?: 0) }
                .sortedByDescending { it.fgsMs30d }.take(6)
            if (bg.isNotEmpty()) {
                r += Recommendation(
                    "background_services", "Apps running long background services", Severity.MODERATE, Category.GUIDED,
                    "These apps ran a foreground service (persistent background work) much longer than you used them.",
                    bg.map { "${it.label}: service ${it.fgsMs30d!! / 3_600_000} h vs. used ${it.foregroundMs30d!! / 60_000} min (30 d)" + if (it.batteryOptExempt) " · exempt from battery optimisation" else "" },
                    "For each: disable features you do not need (e.g. continuous location, sync), set battery usage to Optimised, or uninstall. Expected for music, navigation, fitness trackers and VPNs you rely on.",
                    "Less background CPU, RAM and heat.", BenefitType.MEASURABLE, "Notifications from restricted apps may be delayed.", "Yes",
                    listOf("Open App info ▸ Battery ▸ Optimised (or Restricted).", "Check the app's own settings for background sync/location."),
                    Requirement.USAGE_ACCESS, bg.take(3).map { OptAction.Open(T.appDetails(it.pkg)) },
                )
            }
            val unused = user.filter { !it.system && (it.lastUsed ?: 0) < now - 60 * DAY && now - it.installedAt > 60 * DAY && "keyboard" !in it.roles && "default launcher" !in it.roles }
                .sortedByDescending { it.totalBytes ?: 0 }
            if (unused.size >= 3) {
                r += Recommendation(
                    "unused_apps", "${unused.size} apps not opened for 60+ days", Severity.LOW, Category.GUIDED,
                    "Unused apps still update, may run background jobs at boot, and take storage.",
                    unused.take(8).map { "${it.label} · ${Fmt.bytes(it.totalBytes)}" + if (it.startsAtBoot) " · starts at boot" else "" },
                    "Uninstall the ones you do not need. Benefit is mostly storage and background jobs; an unused app that never runs costs no RAM.",
                    "Storage space; fewer update/boot jobs.", BenefitType.STORAGE, "None.", "Yes – reinstall from the store.",
                    listOf("Apps tab ▸ filter 'Unused 60 d' ▸ Uninstall."), Requirement.USAGE_ACCESS, listOf(OptAction.Navigate(Tab.APPS, "Show unused apps")),
                )
            }
            val bigCache = f.apps.filter { (it.cacheBytes ?: 0) > 500L shl 20 }.sortedByDescending { it.cacheBytes }
            if (bigCache.isNotEmpty()) {
                r += Recommendation(
                    "big_caches", "Very large app caches", if (100.0 * f.dataFree / f.dataTotal < 15) Severity.MODERATE else Severity.LOW, Category.AUTOMATIC,
                    "Some app caches exceed 500 MB.",
                    bigCache.take(6).map { "${it.label}: cache ${Fmt.bytes(it.cacheBytes)}" },
                    "Clear these caches (App info ▸ Storage ▸ Clear cache). Caches only help speed if they are reused; a huge one usually is not. Never 'Clear data' unless you mean to reset the app.",
                    "Recovers storage. Apps may load slightly slower the first time afterwards.", BenefitType.STORAGE,
                    "None (cache only).", "Not reversible, but caches regenerate automatically.",
                    listOf("Tap an app below ▸ Storage ▸ Clear cache.", "With Shizuku: 'Clear all caches' does every app at once."),
                    Requirement.USAGE_ACCESS, bigCache.take(3).map { OptAction.Open(T.appDetails(it.pkg)) } + OptAction.TrimAllCaches,
                )
            }
        }
        val exempt = user.filter { !it.system && it.batteryOptExempt }
        if (exempt.size >= 4) {
            r += Recommendation(
                "battery_exempt", "${exempt.size} apps are exempt from battery optimisation", Severity.LOW, Category.GUIDED,
                "Exempt apps may run in the background and hold wakelocks without Doze limits.",
                exempt.take(10).map { it.label },
                "Keep exemptions only for apps that must deliver in real time (messaging you rely on, alarms, health devices).",
                "Less background activity during standby.", BenefitType.BATTERY, "Removed apps may deliver notifications later.", "Yes",
                listOf("Open the list ▸ All apps ▸ set unneeded ones to Optimise."), Requirement.NONE, listOf(OptAction.Open(T.batteryOpt)),
            )
        }
        val browsers = f.apps.filter { "browser" in it.roles && it.enabled }
        val launchers = f.apps.filter { "launcher" in it.roles && it.enabled && it.pkg != "com.android.settings" }
        if (browsers.size >= 4 || launchers.size >= 3) {
            r += Recommendation(
                "duplicates", "Duplicate apps for the same job", Severity.INFO, Category.GUIDED,
                "Several apps installed for the same purpose.",
                listOfNotNull(
                    if (browsers.size >= 4) "Browsers: ${browsers.joinToString { it.label }}" else null,
                    if (launchers.size >= 3) "Launchers: ${launchers.joinToString { it.label }}" else null,
                ),
                "Keep one of each that you actually use; uninstall or disable the rest.", "Storage and fewer background update jobs.",
                BenefitType.STORAGE, "None.", "Yes", listOf("Default apps ▸ choose your browser/launcher, then remove the others."), Requirement.NONE,
                listOf(OptAction.Open(T.defaultApps)),
            )
        }
    }

    // ---------------------------------------------------------------- system packages
    private fun system(f: Facts, r: MutableList<Recommendation>) {
        val now = f.timestamp
        val candidates = f.apps.mapNotNull { a -> KnownPackages.byPackage(a.pkg)?.let { k -> a to k } }
            .filter { (a, k) -> k.disableAllowed && a.enabled }
            .filter { (a, _) ->
                val notUsed = (a.foregroundMs30d ?: 0) < 60_000 && (a.lastUsed ?: 0) < now - 30 * DAY
                val costs = (a.residentPssKb ?: 0) > 15_000 || (a.fgsMs30d ?: 0) > 10 * 60_000 || (a.cpuPercent ?: 0.0) > 0.5
                (f.usageAccess || f.privileged != null) && notUsed && costs
            }
        if (candidates.isNotEmpty()) {
            r += Recommendation(
                "system_disable", "Unused preinstalled components that are consuming resources", Severity.MODERATE, Category.SYSTEM,
                "These reviewed packages were measured using memory/CPU/background time on this phone although you have not used them for 30+ days.",
                candidates.map { (a, k) ->
                    "${k.name}: " + listOfNotNull(a.residentPssKb?.let { "resident ${Fmt.bytes(it * 1024)}" }, a.fgsMs30d?.takeIf { it > 0 }?.let { "bg service ${it / 60000} min/30 d" },
                        a.cpuPercent?.let { "CPU ${Fmt.d1(it)} %" }).joinToString() + " — side effect: ${k.sideEffects}"
                },
                "Disable for user 0 with `pm disable-user` via Shizuku. Each change is logged with an exact rollback (`pm enable`).",
                "Frees the measured memory/CPU. Typically small per package – do it only for the ones listed.", BenefitType.MEASURABLE,
                "The feature named in each side-effect line stops working until re-enabled.", "Yes – one-tap rollback; a factory reset also restores them.",
                listOf("Read each side effect.", "Tap Disable for the ones you never use.", "Re-check Diagnostics after a restart."),
                Requirement.SHIZUKU, candidates.map { (_, k) -> OptAction.DisablePackage(k.pkg, "Disable ${k.name}") },
                "Package purpose reviewed manually; resource use measured on this device",
            )
        }
    }

    // ---------------------------------------------------------------- advanced
    private fun advanced(f: Facts, r: MutableList<Recommendation>) {
        r += Recommendation(
            "art_dexopt", "Run Android's app-optimisation job now", Severity.LOW, Category.ADVANCED,
            "Android compiles apps ahead of time (profile-guided) only while the phone is idle and charging. After app/system updates, or if you rarely leave the phone idle on the charger, apps run partly interpreted/JIT-compiled.",
            listOf("Shizuku: ${if (f.shizuku) "connected" else "not connected"}", "Uptime: ${Fmt.duration(f.uptimeMs)}"),
            "Run `pm bg-dexopt-job` – the same job Android schedules itself – once. Takes 5–30 minutes; keep the phone plugged in and cool.",
            "Faster app starts for apps that were not yet optimised (measure with the app-launch benchmark before/after).",
            BenefitType.MEASURABLE, "Phone gets warm while it runs.", "Not reversible, but it only does what Android would do anyway.",
            listOf("Tests ▸ enable 'App cold-start (Shizuku)' ▸ run baseline.", "Tap 'Run optimisation job'.", "Benchmark again and compare."),
            Requirement.SHIZUKU, listOf(OptAction.RunBackgroundDexopt), "Mechanism documented by AOSP (ART Service)",
        )
        r += Recommendation(
            "updates", "Keep firmware and Play system updates current", Severity.INFO, Category.GUIDED,
            "Security patch level: ${f.securityPatch}. This model's last major OS is Android ${f.variant?.lastMajorAndroid ?: "?"}.",
            listOf("Android ${f.androidRelease}, One UI ${f.oneUi ?: "?"}", "Patch: ${f.securityPatch}"),
            "Install remaining updates. Do not downgrade or flash unofficial firmware for speed.", "Bug fixes; security.",
            BenefitType.STABILITY, "None.", "No", listOf("Settings ▸ Software update ▸ Download and install."), Requirement.MANUAL,
            listOf(OptAction.Open(T.updates)),
        )
    }

    // ---------------------------------------------------------------- access gaps
    private fun access(f: Facts, r: MutableList<Recommendation>) {
        if (!f.usageAccess) {
            r += Recommendation(
                "grant_usage", "Grant Usage Access for app-level diagnosis", Severity.MODERATE, Category.GUIDED,
                "Without it the app cannot see which apps run in the background or how much storage each one uses.",
                listOf("Usage Access: not granted"),
                "Allow Usage Access for this app (Perf Lab).", "Enables background-service, unused-app and per-app storage analysis.",
                BenefitType.DIAGNOSTIC, "The app reads usage statistics locally; it has no internet permission.", "Yes – revoke any time.",
                listOf("Settings ▸ Apps ▸ Special access ▸ Usage data access ▸ Perf Lab ▸ Allow."), Requirement.MANUAL,
                listOf(OptAction.Open(T.usageAccess)),
            )
        }
        if (!f.shizuku) {
            r += Recommendation(
                "setup_shizuku", "Optional: connect Shizuku for system-level diagnosis", Severity.INFO, Category.ADVANCED,
                "Per-process memory/CPU, thermal sensors, launcher frame stats and app start times are only visible with ADB-level access.",
                listOf("Shizuku: not connected"),
                "Install Shizuku, start it with Wireless debugging (no PC needed on Android 11+), then grant this app permission.",
                "Unlocks the most useful measurements and reversible advanced actions.", BenefitType.DIAGNOSTIC,
                "Wireless debugging is a developer feature; turn it off when finished. Shizuku stops after a reboot.", "Yes",
                listOf("Install Shizuku (Play Store or GitHub).", "Developer options ▸ Wireless debugging ▸ On.", "Shizuku ▸ Start via Wireless debugging ▸ pair.",
                    "Back here ▸ Overview ▸ Connect Shizuku."),
                Requirement.MANUAL, listOf(OptAction.Open(T.shizukuApp), OptAction.Open(T.devOptions)),
            )
        }
    }

    // ---------------------------------------------------------------- kills, crashes, ANRs (A23 focus)
    private fun stability(f: Facts, r: MutableList<Recommendation>) {
        val p = f.privileged ?: return
        val week = p.exits.filter { it.timestamp == null || it.timestamp > f.timestamp - 7 * DAY }
        val label = { pkg: String -> f.apps.firstOrNull { it.pkg == pkg }?.label ?: pkg }
        val tier = DeviceCatalog.ramTierGb(f.totalRam)

        val memKills = week.filter { it.memKill(f.lmkReportSupported) }
        if (memKills.isNotEmpty()) {
            val visible = memKills.filter { it.userVisible }
            val perDay = memKills.size / 7.0
            val sev = when {
                visible.size >= 3 -> Severity.CRITICAL
                visible.isNotEmpty() || perDay >= 20 -> Severity.HIGH
                perDay >= 5 -> Severity.MODERATE
                else -> Severity.LOW
            }
            val byApp = memKills.groupingBy { it.pkg }.eachCount().entries.sortedByDescending { it.value }.take(8)
            val stalls = Parsers.allocStalls(p.vmstat)
            r += Recommendation(
                "lmk_kills", "Apps are being killed for lack of memory", sev, Category.GUIDED,
                "Android's low-memory killer closed apps ${memKills.size} times in the recorded history" +
                    (if (visible.isNotEmpty()) ", ${visible.size} of them while you were using or looking at them – this is what feels like an app 'crashing'." else ". Most were background apps – normal, unless they are apps you use (they reload) or apps that keep restarting themselves. The Plan tab ('apps keep restarting') lists which ones to restrict."),
                byApp.map { "${label(it.key)}: killed ${it.value}×" } +
                    visible.take(4).map { "Visible/foreground kill: ${label(it.pkg)}" + (it.pssKb?.let { k -> " using ${Fmt.bytes(k * 1024)}" } ?: "") } +
                    listOfNotNull(
                        "RAM: ≈$tier GB, available now ${Fmt.pct(100.0 * f.availRam / f.totalRam)}",
                        if (stalls > 0) "Direct-reclaim stalls since boot: $stalls" else null,
                        if (!f.lmkReportSupported) "This firmware does not report lmkd kills; SIGKILLs are counted as memory kills (may include other kills)" else null,
                    ),
                "Reduce what stays resident: the biggest resident apps (CPU & RAM tab), apps with long background services, preinstalled apps measured resident, widgets and live wallpaper. Keep RAM Plus on. Prefer lighter versions of heavy apps (e.g. 'Lite' apps or the website) for apps you use rarely.",
                "Fewer kills of the app you are using, fewer cold starts. Verify with the multitasking test in Benchmark before/after.",
                BenefitType.MEASURABLE, "Deep-sleeping or removing an app delays its notifications or removes it.", "Yes – every step is undoable.",
                listOf("CPU & RAM ▸ 'Top memory users': note apps you do not need running.", "Device care ▸ Battery ▸ Background usage limits ▸ put rarely used apps in Deep sleeping.",
                    "Remove widgets you do not look at; use a static wallpaper.") +
                    (if (f.devOptions) listOf("Developer options are on: check that 'Background process limit' is 'Standard limit' (any other value kills apps on purpose).") else emptyList()) +
                    listOf("Tests ▸ Multitasking retention test before and after."),
                Requirement.SHIZUKU, listOf(OptAction.Navigate(Tab.STABILITY, "Show kill history"), OptAction.Navigate(Tab.CPU_RAM, "Top memory users"), OptAction.Open(T.deviceCare)),
            )
        }

        val crashes = week.filter { it.isCrash }
        if (crashes.isNotEmpty()) {
            val byApp = crashes.groupBy { it.pkg }.entries.sortedByDescending { it.value.size }
            val nativeShare = crashes.count { it.reason == Parsers.REASON_CRASH_NATIVE }.toDouble() / crashes.size
            val many = byApp.size >= 4
            r += Recommendation(
                "app_crashes", if (many) "Many different apps are crashing" else "Specific apps are crashing", if (crashes.size >= 10 || many) Severity.HIGH else Severity.MODERATE, Category.GUIDED,
                "${crashes.size} real crashes (exceptions/native faults, not memory kills) in ${byApp.size} app(s).",
                byApp.take(8).map { (pkg, l) -> "${label(pkg)}: ${l.size} crash(es)" + if (l.any { it.reason == Parsers.REASON_CRASH_NATIVE }) " (native)" else "" } +
                    listOf("Native crash share: ${Fmt.pct(nativeShare * 100)}", "Free storage: ${Fmt.pct(100.0 * f.dataFree / f.dataTotal)}"),
                if (many) "Crashes across many unrelated apps point to the system: nearly full storage, an outdated Android System WebView / Google Play services, or corrupted caches. Update everything in Play Store and Galaxy Store, free storage, clear the cache of the crashing apps, restart. If it continues, boot into Safe mode to rule out a third-party app."
                else "Update the crashing app, clear its cache (not data), and check for a newer Android System WebView. If one app keeps crashing after an update, reinstall it.",
                "Removes genuine crashes; distinguishes them from memory kills.", BenefitType.STABILITY,
                "Clearing cache is safe; reinstalling loses the app's local data unless it syncs.", "Yes",
                listOf("Play Store ▸ profile ▸ Manage apps ▸ Update all (include Android System WebView, Google Play services).", "Galaxy Store ▸ Menu ▸ Updates.",
                    "App info ▸ Storage ▸ Clear cache for the apps listed.", "Restart, then re-check this tab after a few days."),
                Requirement.SHIZUKU, byApp.take(3).map { OptAction.Open(T.appDetails(it.key)) },
            )
        }

        val anrs = week.filter { it.isAnr }
        if (anrs.size >= 2) {
            val iowaitHint = (f.privileged.diskLatencyMs ?: 0) >= 20 || 100.0 * f.dataFree / f.dataTotal < 10
            r += Recommendation(
                "anrs", "Apps freezing (\"isn't responding\")", if (anrs.size >= 6) Severity.HIGH else Severity.MODERATE, Category.GUIDED,
                "${anrs.size} ANRs: apps blocked for 5+ seconds.",
                anrs.groupingBy { it.pkg }.eachCount().entries.sortedByDescending { it.value }.take(6).map { "${label(it.key)}: ${it.value}×" } +
                    listOf("Memory PSI avg60: ${f.memoryPsi?.someAvg60?.let { Fmt.d2(it) } ?: "n/a"} %", "Disk write latency: ${f.privileged.diskLatencyMs ?: "n/a"} ms"),
                if (iowaitHint) "Storage is slow or nearly full – free space first; ANRs often come from apps waiting on storage." else "ANRs across apps usually follow memory pressure (the system is busy reclaiming memory). Apply the memory items above; for a single app, update or reinstall it.",
                "Fewer freezes.", BenefitType.STABILITY, "None.", "Yes", listOf("Apply the memory/storage findings.", "Update the listed apps."), Requirement.SHIZUKU,
                listOf(OptAction.Navigate(Tab.STABILITY, "Show history")),
            )
        }

        val stalls = Parsers.allocStalls(p.vmstat)
        val hours = f.uptimeMs / 3_600_000.0
        if (hours > 1 && stalls / hours > 50 && memKills.isEmpty()) {
            r += Recommendation(
                "reclaim_stalls", "Apps regularly stall waiting for memory", Severity.MODERATE, Category.GUIDED,
                "The kernel recorded ${stalls} direct-reclaim stalls since boot (${Fmt.d1(stalls / hours)}/hour): apps paused while memory was freed.",
                listOf("allocstall: $stalls in ${Fmt.duration(f.uptimeMs)}", "pswpin: ${p.vmstat["pswpin"] ?: "n/a"}"),
                "Same remedies as memory pressure: fewer resident apps, keep RAM Plus, restart weekly.", "Smoother app switching.", BenefitType.MEASURABLE,
                "None.", "Yes", listOf("See the memory findings."), Requirement.SHIZUKU, listOf(OptAction.Navigate(Tab.CPU_RAM, "Top memory users")),
            )
        }
    }

    // ---------------------------------------------------------------- slow app opening
    private fun launches(f: Facts, r: MutableList<Recommendation>, benchmarks: List<BenchRun>) {
        val label = { pkg: String -> f.apps.firstOrNull { it.pkg == pkg }?.label ?: pkg }
        // 1. Apps you use that are not ahead-of-time compiled.
        val dex = f.privileged?.dexopt ?: emptyMap()
        val used = f.apps.filter { (it.foregroundMs30d ?: 0) > 10 * 60_000 && it.hasLauncherIcon }.map { it.pkg }.toSet()
        val uncompiled = dex.filter { (pkg, st) -> pkg in used && Parsers.isUncompiled(st) }
        if (uncompiled.isNotEmpty()) {
            r += Recommendation(
                "uncompiled_apps", "Apps you use are not optimised (compiled)", if (uncompiled.size >= 3) Severity.HIGH else Severity.MODERATE, Category.ADVANCED,
                "${uncompiled.size} frequently used app(s) are only verified, not compiled: they start through the interpreter/JIT, which is the classic cause of slow app opening after updates.",
                uncompiled.entries.take(8).map { "${label(it.key)}: compiler filter '${it.value}'" },
                "Run Android's optimisation job now (Shizuku). It compiles apps using their usage profiles – the same job Android runs when idle and charging.",
                "Faster cold starts for the listed apps. Measure with the app-launch benchmark before/after.", BenefitType.MEASURABLE,
                "Phone gets warm for 5–30 minutes.", "Not reversible, but harmless – Android would do the same.",
                listOf("Tests ▸ App cold-start ▸ baseline.", "Tap 'Run optimisation job', keep the phone charging.", "Benchmark again.",
                    "Long-term: leave the phone idle on the charger overnight sometimes so Android can do this itself."),
                Requirement.SHIZUKU, listOf(OptAction.RunBackgroundDexopt), "Compiler state read from dumpsys package dexopt",
            )
        }
        // 2. Multitasking retention benchmark.
        benchmarks.lastOrNull { run -> run.metrics.any { it.key == "retention_alive" } }?.let { run ->
            val alive = run.metrics.first { it.key == "retention_alive" }
            val relaunch = run.metrics.firstOrNull { it.key == "retention_relaunch" }
            val cold = relaunch?.note?.contains("COLD") == true
            if (alive.value < 60 || cold) r += Recommendation(
                "low_retention", "Phone cannot keep several apps open", if (cold) Severity.HIGH else Severity.MODERATE, Category.GUIDED,
                "In the multitasking test only ${alive.note} stayed in memory" + (if (cold) ", and the first app had to restart from scratch when re-opened." else "."),
                listOfNotNull("${alive.label}: ${alive.value.toInt()} %", relaunch?.let { "${it.label}: ${it.value.toInt()} ms (${it.note})" }, "RAM ≈${DeviceCatalog.ramTierGb(f.totalRam)} GB"),
                "Expected on 4 GB models with heavy apps. Keep RAM Plus on (try a larger size and re-test), reduce resident/background apps, and avoid live wallpapers and many widgets. Re-run the test to compare.",
                "More apps survive switching; fewer reloads.", BenefitType.MEASURABLE, "None.", "Yes",
                listOf("Optimise ▸ apply memory findings.", "Settings ▸ Battery and device care ▸ Memory ▸ RAM Plus ▸ try a larger size, restart.", "Tests ▸ Multitasking retention again."),
                Requirement.SHIZUKU, listOf(OptAction.Navigate(Tab.BENCHMARK, "Open Benchmark")),
            )
        }
        // 3. Measured cold-start times.
        val last = benchmarks.lastOrNull { run -> run.metrics.any { it.key.startsWith("launch_") } } ?: return
        val slow = last.metrics.filter { it.key.startsWith("launch_") && it.value > 1500 }
        if (slow.isNotEmpty()) {
            val freePct = 100.0 * f.dataFree / f.dataTotal
            r += Recommendation(
                "slow_launch", "Slow app opening measured", if (slow.any { it.value > 3000 }) Severity.HIGH else Severity.MODERATE, Category.GUIDED,
                "Cold start took more than 1.5 s for ${slow.size} app(s) (${Fmt.time(last.timestamp)}).",
                slow.map { "${it.label}: ${it.value.toInt()} ms" + (it.note?.let { n -> " ($n)" } ?: "") } +
                    listOf("Free storage: ${Fmt.pct(freePct)}", "Available RAM: ${Fmt.pct(100.0 * f.availRam / f.totalRam)}", "Thermal status: ${f.thermalStatus}"),
                "Order of likely causes on this phone: (1) not compiled → run the optimisation job; (2) storage nearly full or slow → free space; (3) memory pressure → app is cold-started because it was killed; (4) heat. Re-measure after each step.",
                "Faster opening; the benchmark shows which step helped.", BenefitType.MEASURABLE, "None.", "Yes",
                listOf("Check 'Apps you use are not optimised' and storage/memory findings.", "Re-run the launch benchmark after each change."), Requirement.SHIZUKU,
                listOf(OptAction.Navigate(Tab.BENCHMARK, "Open Benchmark")),
            )
        }
    }
}
