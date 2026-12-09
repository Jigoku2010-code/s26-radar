package dev.perflab.engine

import dev.perflab.bench.BenchRun
import dev.perflab.diag.DeviceCatalog
import dev.perflab.diag.Facts
import dev.perflab.diag.Parsers
import dev.perflab.diag.UidUsage
import dev.perflab.model.OptAction
import dev.perflab.model.Tab
import dev.perflab.util.Fmt
import kotlin.math.abs

/** What can be done about a contributor to slowness, decided from measurements on this phone. */
enum class Fix(val label: String, val rank: Int) {
    FIXABLE("Fixable – do it", 0),
    PARTLY("Partly fixable", 1),
    REPAIR("Fixable only by repair (hardware)", 2),
    PERMANENT("Permanent on this phone", 3),
    NOT_A_CAUSE("Not a cause on your phone (measured)", 4),
    UNKNOWN("Not determined yet", 5),
}

enum class Impact(val label: String, val rank: Int) { HIGH("High", 0), MEDIUM("Medium", 1), LOW("Low", 2), NONE("None", 3), UNKNOWN("Unknown", 4) }

data class Finding(
    val id: String,
    val area: String,
    val title: String,
    val fix: Fix,
    val impact: Impact,
    /** State when the phone was new (known from catalogue/firmware, or "unknown"). */
    val then: String?,
    /** State now (measured). */
    val now: String,
    val why: String,
    val evidence: List<String> = emptyList(),
    val steps: List<String> = emptyList(),
    val verify: String? = null,
    val actions: List<OptAction> = emptyList(),
    val effortMin: Int = 5,
    val source: String? = null,
    /** One plain sentence: why this matters on your phone. Shown on the home screen. */
    val summary: String? = null,
    /** Exact things to do, in order, each with the button that does it or opens the right screen. */
    val tasks: List<Task> = emptyList(),
)

/**
 * One instruction on the home screen. [text] says exactly what to tap; [action] is the button next to it:
 * either the app does the change (after asking) or it opens the exact Settings screen the text talks about.
 */
data class Task(val text: String, val action: OptAction? = null, val done: Boolean = false)

/** One row of the background audit: what an app/service did since the last full charge, per day. */
data class AuditRow(
    val name: String,
    val pkg: String?,
    val uid: Int,
    val feature: Feature?,
    val system: Boolean,
    val bgCpuMinDay: Double?,
    val cpuMinDay: Double,
    val wakelockBgMinDay: Double,
    val wakeupsDay: Double,
    val jobsDay: Double,
    val fgMinDay: Double?,      // your own use (UsageStats 30-day average)
    /** You already disabled it or set its battery use to Restricted: counted as done. */
    val handled: Boolean = false,
) {
    /** Costs more than it is used: real background CPU while you barely open it. */
    val wasteful get() = !handled && (bgCpuMinDay ?: 0.0) >= 2.0 && (fgMinDay ?: 0.0) < 5.0
}

/** Shown only in Expert data: their actionable part is the home-screen step "apps" (or they are symptoms). */
val DETAIL_ONLY = setOf("background", "churn", "ram", "limiters")

data class SysSample(val ts: Long, val uptimeMs: Long, val systemServerKb: Long)

data class VerdictReport(
    val headline: String,
    val ageText: String?,
    val findings: List<Finding>,
    val audit: List<AuditRow>,
    val auditWindowH: Double?,
    val idleApps: Int,
) {
    val plan get() = findings.filter { it.fix in setOf(Fix.FIXABLE, Fix.PARTLY, Fix.REPAIR) && it.impact != Impact.NONE && it.id !in DETAIL_ONLY && it.tasks.isNotEmpty() }
        .sortedWith(compareBy<Finding> { it.impact.rank }.thenBy { if (it.fix == Fix.REPAIR) 1 else 0 }.thenBy { it.effortMin })
    val permanent get() = findings.filter { it.fix == Fix.PERMANENT || it.fix == Fix.REPAIR }
    val notCauses get() = findings.filter { it.fix == Fix.NOT_A_CAUSE }
    val unknown get() = findings.filter { it.fix == Fix.UNKNOWN }
}

object VerdictEngine {
    private const val DAY = 86_400_000L
    /** UsageStatsManager.STANDBY_BUCKET_RESTRICTED: what "Battery ▸ Restricted" / deep sleeping sets. */
    const val RESTRICTED_BUCKET = 45
    private val ANDROID = mapOf(29 to "10", 30 to "11", 31 to "12", 32 to "12L", 33 to "13", 34 to "14", 35 to "15", 36 to "16")

    fun analyse(f: Facts, benchmarks: List<BenchRun> = emptyList(), samples: List<SysSample> = emptyList(), purchaseTime: Long? = null): VerdictReport {
        val out = ArrayList<Finding>()
        val deep = f.privileged?.deep
        val label = { pkg: String -> f.apps.firstOrNull { it.pkg == pkg }?.label }
        val firstBoot = purchaseTime ?: firstBootEstimate(f)
        val ageText = firstBoot?.let { "${Fmt.d1((f.timestamp - it) / (365.25 * DAY))} years since ${if (purchaseTime != null) "purchase" else "first setup (estimated from the oldest system-app install date; set your purchase date to correct it)"}" }
        val tier = DeviceCatalog.ramTierGb(f.totalRam)
        val noShell = "Needs Shizuku (or a PC with ADB) – Android hides this from normal apps."

        // ------------------------------------------------------------ storage maintenance (TRIM + f2fs GC)
        val maint = deep?.lastIdleMaintenance
        val frag = deep?.f2fs?.fragmentation
        val freePct = 100.0 * f.dataFree / f.dataTotal
        if (deep == null) {
            out += Finding("maintenance", "Storage", "Storage maintenance (TRIM / garbage collection)", Fix.UNKNOWN, Impact.UNKNOWN, null, "not readable", noShell)
        } else {
            val ageDays = maint?.let { if (it == 0L) Double.POSITIVE_INFINITY else (f.timestamp - it) / DAY.toDouble() }
            val overdue = ageDays != null && ageDays > 7
            val severe = (frag ?: 0.0) >= 0.7
            val fix = if (overdue || severe) Fix.FIXABLE else Fix.NOT_A_CAUSE
            val impact = when { overdue && severe -> Impact.HIGH; overdue || severe -> Impact.MEDIUM; else -> Impact.NONE }
            out += Finding(
                "maintenance", "Storage", if (fix == Fix.FIXABLE) "Storage maintenance is not running / storage is fragmented" else "Storage maintenance runs normally",
                fix, impact, "fresh file system, 0 % fragmentation",
                listOfNotNull(ageDays?.let { if (it.isInfinite()) "last maintenance: never recorded" else "last maintenance ${Fmt.d1(it)} days ago" }, frag?.let { "fragmentation ${Fmt.pct(it * 100)}" }).joinToString(" · ").ifEmpty { "unknown" },
                "Android only runs TRIM and file-system garbage collection (vold idle maintenance) when the phone is idle and charging, scheduled at night. If you charge in short bursts while using the phone, it never runs: freed flash blocks are not reported to the storage chip, and the f2fs file system keeps fragmenting. A study of 10,000 phones found 30 % severely fragmented (>70 % dirty segments) with write latency up to ~2 s/MB in the worst case.",
                listOfNotNull(
                    maint?.let { if (it == 0L) "dumpsys mount: Last maintenance = never" else "dumpsys mount: Last maintenance = ${Fmt.time(it)}" },
                    deep.f2fs?.let { "f2fs ${it.device}: dirty ${it.dirtySegments} / free ${it.freeSegments} segments" },
                    "Free space: ${Fmt.pct(freePct)}",
                ),
                listOf(
                    "Tap 'Run storage maintenance now' (runs Android's own job: TRIM + f2fs GC, up to ~10 minutes in the background).",
                    "Keep the phone plugged in with the screen off for 15 minutes, then tap ⟳ to re-check.",
                    "From now on: once a week, leave it charging overnight with the screen off – that is the condition Android waits for.",
                ),
                "Fragmentation and 'last maintenance' update after the job; re-run the storage benchmark to see random-write latency.",
                listOf(OptAction.RunIdleMaintenance), 15,
                "AOSP vold IdleMaint.cpp; Kim et al., USENIX FAST '26; Ji et al., HotStorage '16",
            )
        }
        if (freePct < 15) out += Finding(
            "free_space", "Storage", "Storage nearly full", Fix.FIXABLE, if (freePct < 8) Impact.HIGH else Impact.MEDIUM, "mostly free when new (only the system installed)", "${Fmt.pct(freePct)} free",
            "f2fs needs free segments to write sequentially; below ~10–15 % free it spends more time on garbage collection and fragmentation rises (FAST '26 found a 0.74 correlation between fill level and fragmentation).",
            listOf("Free: ${Fmt.bytes(f.dataFree)} of ${Fmt.bytes(f.dataTotal)}"),
            listOf("Storage tab ▸ largest apps and caches.", "Move photos/videos to microSD or cloud, then delete the local copies.", "Then run storage maintenance (above)."),
            "Free space ≥ 20 %, random-write latency in Benchmark.", listOf(OptAction.Navigate(Tab.STORAGE, "Open Storage")), 20, "Kim et al., FAST '26",
        )

        // ------------------------------------------------------------ flash wear
        val flash = deep?.flash
        val lifeKb = deep?.f2fs?.lifetimeWriteKb
        when {
            flash?.worst != null -> {
                val w = flash.worst!!
                val range = flash.usedRange(w) ?: "?"
                out += Finding(
                    "flash_wear", "Storage", "Flash memory wear", if (w >= 10) Fix.PERMANENT else Fix.NOT_A_CAUSE, if (w >= 10) Impact.MEDIUM else Impact.NONE,
                    "0–10 % of rated life used", "$range of rated life used (${flash.source})",
                    if (w >= 10) "The storage chip reports it is near or past its rated program/erase cycles. Wear is permanent; performance and reliability can drop near end of life. Back up regularly; only a mainboard repair replaces it."
                    else "Wear is permanent but far from the level where flash slows down; it is not why your phone is slower.",
                    listOfNotNull("Life estimate A/B: ${flash.lifeA}/${flash.lifeB} (JEDEC: 1 = 0–10 %, 11 = exceeded)", flash.preEol?.let { "Pre-EOL info: $it (1 normal, 2 warning, 3 urgent)" },
                        lifeKb?.let { "Total written by the file system since setup: ${Fmt.bytes(it * 1024)}" }),
                    source = "JEDEC UFS/eMMC health descriptor via Linux sysfs",
                )
            }
            lifeKb != null -> out += Finding("flash_wear", "Storage", "Flash memory wear", Fix.UNKNOWN, Impact.UNKNOWN, "0 GB written", "${Fmt.bytes(lifeKb * 1024)} written since setup",
                "The chip's own wear counter is not readable on this firmware. The amount written is shown for reference; phone flash is typically rated for hundreds of full-capacity writes.", listOf("f2fs lifetime_write_kbytes = $lifeKb"))
            else -> out += Finding("flash_wear", "Storage", "Flash memory wear", Fix.UNKNOWN, Impact.UNKNOWN, null, "not readable", if (deep == null) noShell else "Samsung's SELinux policy blocks the health descriptor for the shell user on this firmware.")
        }

        // ------------------------------------------------------------ OS growth (irreversible)
        val firstApi = deep?.props?.get("ro.product.first_api_level")?.toIntOrNull()
        val launchVer = firstApi?.let { ANDROID[it] } ?: f.variant?.launchAndroid?.toString()
        val mem = f.privileged?.topMemory ?: emptyList()
        val buckets = classify(mem.map { it.name to it.pssKb })
        val totalKb = f.totalRam / 1024
        if (launchVer != null) {
            val systemKb = (buckets["Android core"] ?: 0) + (buckets["Samsung"] ?: 0) + (buckets["Google"] ?: 0)
            val share = if (mem.isEmpty()) null else 100.0 * systemKb / totalKb
            val heavy = share != null && share > 45 && tier <= 6
            out += Finding(
                "os_growth", "Software", "Android/One UI updates since you bought it", Fix.PERMANENT, if (launchVer != f.androidRelease) (if (heavy) Impact.HIGH else Impact.MEDIUM) else Impact.LOW,
                "Android $launchVer", "Android ${f.androidRelease} / One UI ${f.oneUi ?: "?"}" + (share?.let { " · system + Samsung + Google processes use ${Fmt.pct(it)} of RAM" } ?: ""),
                "Each major update adds services and raises the memory the system keeps resident. On a ${tier} GB phone that leaves less room for your apps, so they are killed and cold-started more often. Samsung blocks downgrades (rollback protection), so this part is permanent; what you can do is switch off optional system features that measurably run (see the background audit).",
                buckets.entries.sortedByDescending { it.value }.map { "${it.key}: ${Fmt.bytes(it.value * 1024)} (top processes)" } +
                    listOf("Launch Android from ro.product.first_api_level: ${firstApi ?: "n/a"}"),
                listOf("Background tab ▸ switch off the Samsung/Google features listed with measured cost."), source = "Cotroneo et al., Empirical Software Engineering 2020 (Android aging is driven by memory growth of system processes)",
            )
        }

        // ------------------------------------------------------------ app growth / background audit
        val bs = deep?.battery
        val windowH = bs?.sinceChargeMs?.takeIf { it > 0 }?.let { it / 3_600_000.0 }
        val audit = if (bs != null && windowH != null) buildAudit(f, bs.uids, windowH, label) else emptyList()
        val idleApps = if (bs != null) {
            val active = bs.uids.filter { it.cpuMs > 1000 || it.wakelockMs > 0 || it.jobCount > 0 }.flatMap { it.packages }.toSet()
            f.apps.count { !it.system && it.pkg !in active }
        } else 0
        if (bs == null || windowH == null) {
            out += Finding("background", "Apps", "What runs in the background", Fix.UNKNOWN, Impact.UNKNOWN, null, "not readable", noShell)
        } else {
            val fixable = audit.filter { !it.handled && (it.feature?.keep != true && it.uid % 100_000 >= 10_000 || (it.feature != null && it.feature.offIsSafe)) }
            val bgTotal = fixable.sumOf { it.bgCpuMinDay ?: 0.0 }
            val wasteful = audit.filter { it.wasteful && it.feature?.keep != true }
            val short = windowH < 4
            val impact = when { short -> Impact.UNKNOWN; bgTotal >= 60 -> Impact.HIGH; bgTotal >= 20 -> Impact.MEDIUM; bgTotal >= 5 -> Impact.LOW; else -> Impact.NONE }
            val installedSinceSetup = firstBoot?.let { fb -> f.apps.count { !it.system && it.installedAt > fb + 7 * DAY } }
            out += Finding(
                "background", "Apps", if (wasteful.isNotEmpty()) "${wasteful.size} apps/features cost more than you use them" else "Background activity",
                if (short) Fix.UNKNOWN else if (impact == Impact.NONE) Fix.NOT_A_CAUSE else Fix.FIXABLE, impact,
                installedSinceSetup?.let { "≈${f.apps.count { a -> !a.system } - it} user apps in the first week" },
                "${f.apps.count { !it.system }} user apps · ${Fmt.d1(bgTotal)} min/day background CPU from removable apps/features · $idleApps installed apps did nothing since the last charge",
                "Uninstalling an app only helps if it actually runs. Measured since the last full charge (${Fmt.d1(windowH)} h): the apps below used CPU, wake-locks and alarms while you were not using them. The $idleApps apps that did nothing cost only storage – removing them will not make the phone faster." +
                    if (short) " The window since the last full charge is short; check again after a normal day off the charger." else "",
                wasteful.take(8).map { "${it.name}: ${Fmt.d1(it.bgCpuMinDay ?: 0.0)} min/day background CPU, ${Fmt.d1(it.wakeupsDay)} wake-ups/day, you use it ${it.fgMinDay?.let { m -> Fmt.d1(m) } ?: "?"} min/day" },
                wasteful.take(6).map { r -> "${r.name}: " + (r.feature?.howToTurnOff ?: if (r.system) "App info ▸ Disable (if offered) or restrict battery to 'Restricted'." else "Uninstall it, or Device care ▸ Background usage limits ▸ Deep sleeping apps.") } +
                    listOf("Charge to full, use the phone normally for a day, then re-check here: the per-day numbers should drop for what you changed."),
                "Background tab: the same rows after a full day should show near-zero background CPU for what you turned off.",
                listOf(OptAction.Navigate(Tab.BACKGROUND, "Open background audit")), 20, "AOSP BatteryStats (dumpsys batterystats -c), per-state CPU tables",
            )
        }

        out += churnFinding(f, label)

        // ------------------------------------------------------------ software aging since boot
        val ss = mem.firstOrNull { it.name == "system" || it.name == "system_server" }?.pssKb
        val baseline = samples.filter { it.uptimeMs < 2 * 3_600_000 }.minByOrNull { it.systemServerKb }
        val growth = if (ss != null && baseline != null && baseline.systemServerKb > 0) (ss - baseline.systemServerKb) * 100.0 / baseline.systemServerKb else null
        val upDays = f.uptimeMs / DAY.toDouble()
        val agingImpact = when { (growth ?: 0.0) > 40 -> Impact.MEDIUM; upDays > 7 || (growth ?: 0.0) > 20 -> Impact.LOW; else -> Impact.NONE }
        out += Finding(
            "uptime", "Software", "Software aging since the last restart", if (agingImpact == Impact.NONE) Fix.NOT_A_CAUSE else Fix.FIXABLE, agingImpact,
            "fresh after restart", "up ${Fmt.duration(f.uptimeMs)}" + (ss?.let { " · system_server ${Fmt.bytes(it * 1024)}" } ?: ""),
            "Research on Android found that performance degrades with uptime because core processes (system_server, SystemUI, SurfaceFlinger) grow in memory and garbage-collect more; a restart resets it. The app keeps the system_server size after each restart as your own baseline.",
            listOfNotNull(ss?.let { "system_server now: ${Fmt.bytes(it * 1024)}" }, baseline?.let { "after a restart (${Fmt.time(it.ts)}): ${Fmt.bytes(it.systemServerKb * 1024)}" }, growth?.let { "growth: ${Fmt.pct(it)}" },
                if (baseline == null) "No post-restart baseline yet: restart, wait 10 minutes, run diagnostics." else null),
            listOf("Restart now.", "Settings ▸ Battery and device care ▸ ⋮ ▸ Automation ▸ Auto restart at set times ▸ weekly, at night."),
            "Run diagnostics 10 minutes after the restart: system_server should be back near the baseline.", effortMin = 2,
            source = "Cotroneo et al., ISSRE 2016 / ESE 2020",
        )

        // ------------------------------------------------------------ compilation state
        val dex = f.privileged?.dexopt ?: emptyMap()
        if (dex.isNotEmpty()) {
            val used = f.apps.filter { (it.foregroundMs30d ?: 0) > 10 * 60_000 && it.hasLauncherIcon }.map { it.pkg }.toSet()
            val unc = dex.filter { (p, st) -> p in used && Parsers.isUncompiled(st) }
            out += Finding(
                "compiled", "Apps", if (unc.isEmpty()) "Your apps are compiled" else "${unc.size} apps you use are not compiled", if (unc.isEmpty()) Fix.NOT_A_CAUSE else Fix.FIXABLE,
                when { unc.size >= 5 -> Impact.HIGH; unc.isNotEmpty() -> Impact.MEDIUM; else -> Impact.NONE },
                "compiled at install (cloud profiles) or after the first idle charge", "${unc.size} of ${used.size} frequently used apps run uncompiled",
                "After installs/updates without a cloud profile and after every system update, ART only verifies apps; the profile-guided compile happens in the 'background dexopt' job – which, like storage maintenance, only runs when the phone is idle AND charging. Uncompiled apps start through the interpreter/JIT and open noticeably slower.",
                unc.entries.take(8).map { "${label(it.key) ?: it.key}: '${it.value}'" },
                listOf("Tap 'Compile apps now' (runs Android's own job; 5–30 min, phone gets warm – plug it in).", "Long-term: the same weekly overnight charge as for storage maintenance."),
                "Re-run diagnostics: the list should be empty; the app-launch benchmark should improve for the listed apps.",
                listOf(OptAction.RunBackgroundDexopt), 30, "AOSP ART Service documentation",
            )
        }

        // ------------------------------------------------------------ cached-apps freezer
        val freezer = deep?.freezer
        if (freezer != null) out += Finding(
            "freezer", "Memory/CPU", if (freezer) "Cached-app freezer is on" else "Cached-app freezer is OFF", if (freezer) Fix.NOT_A_CAUSE else Fix.FIXABLE, if (freezer) Impact.NONE else Impact.LOW,
            "Android 11 → off; Android 12+ → device default", if (freezer) "in use" else "not in use (setting: ${deep.freezerSetting ?: "device default"})",
            "Android 12+ can freeze apps that sit in the background (cached), so they use no CPU at all until you return. Guides disagree on Samsung's default, so the app reads what is actually in use.",
            listOf("dumpsys activity settings: use_freezer=$freezer", "Developer options value: ${deep.freezerSetting ?: "device default"}"),
            listOf("Tap 'Turn freezer on' (or Developer options ▸ Suspend execution for cached apps ▸ Enabled).", "Restart – it only takes effect after a reboot."),
            "After the restart the line reads 'use_freezer=true'.", listOf(OptAction.SetFreezer(true)), 3, "AOSP CachedAppOptimizer",
        )

        // ------------------------------------------------------------ forgotten developer options
        val dev = deep?.devLeftovers ?: emptyMap()
        // (what it does, prop key the app can reset or null, exact name in Developer options)
        val bad = buildList {
            if (dev["debug.egl.force_msaa"] == "true") add(Triple("Force 4x MSAA is ON (every OpenGL app renders with 4× anti-aliasing: GPU load and heat)", "debug.egl.force_msaa", "Force 4x MSAA"))
            if (deep?.hwcDisabled == true) add(Triple("Disable HW overlays is ON (GPU composes every frame instead of the display hardware)", null, "Disable HW overlays"))
            if (dev["debug.hwui.profile"].let { it == "true" || it == "visual_bars" }) add(Triple("Profile HWUI rendering is ON", "debug.hwui.profile", "Profile HWUI rendering"))
            if (dev["debug.hwui.overdraw"].let { it == "show" || it == "count" }) add(Triple("Debug GPU overdraw is ON", "debug.hwui.overdraw", "Debug GPU overdraw"))
            if (dev["debug.hwui.show_dirty_regions"] == "true") add(Triple("Show surface updates is ON", "debug.hwui.show_dirty_regions", "Show surface updates"))
            if (dev["debug.layout"] == "true") add(Triple("Show layout bounds is ON", "debug.layout", "Show layout bounds"))
            if (dev["persist.sys.strictmode.visual"] == "1" || dev["persist.sys.strictmode.visual"] == "true") add(Triple("Strict mode is ON", null, "Strict mode enabled"))
            if (dev["system/pointer_location"] == "1") add(Triple("Pointer location overlay is ON", null, "Pointer location"))
            if (dev["global/debug_view_attributes"] == "1") add(Triple("View attribute inspection is ON", null, "Enable view attribute inspection"))
            if (f.alwaysFinishActivities) add(Triple("Don't keep activities is ON (every app restarts when you leave it)", null, "Don't keep activities"))
        }
        if (deep != null) out += Finding(
            "dev_options", "Settings", if (bad.isEmpty()) "No forgotten developer options" else if (bad.size == 1) "Switch off a developer setting that slows the phone" else "Switch off ${bad.size} developer settings that slow the phone", if (bad.isEmpty()) Fix.NOT_A_CAUSE else Fix.FIXABLE,
            when { bad.isEmpty() -> Impact.NONE; f.alwaysFinishActivities || bad.any { it.third == "Force 4x MSAA" || it.third == "Disable HW overlays" } -> Impact.HIGH; else -> Impact.MEDIUM },
            "all off", if (bad.isEmpty()) "all off" else bad.joinToString("; ") { it.third + " is on" },
            "Debug switches tried once (often from 'speed up your phone' guides) and forgotten keep costing GPU/CPU time on every frame.",
            bad.map { it.first }, emptyList(), "This finding disappears on the next diagnostic.", bad.mapNotNull { it.second }.map { OptAction.ResetDebugProp(it) }, 2,
            summary = "These developer settings make every screen slower. They are usually left over from a 'speed up your phone' guide.",
            tasks = bad.map { (_, key, name) ->
                if (key != null) Task("“$name” is on. Tap Switch it off.", OptAction.ResetDebugProp(key))
                else Task("“$name” is on. Tap Open Developer options, scroll down to “$name” and switch it off.", OptAction.Open(Guidance.devOptions))
            },
        )

        // ------------------------------------------------------------ memory: kills + RAM ceiling
        val exits = f.privileged?.exits ?: emptyList()
        if (f.privileged != null) {
            val week = exits.filter { (it.timestamp ?: f.timestamp) > f.timestamp - 7 * DAY && it.memKill(f.lmkReportSupported) }
            val visible = week.count { it.userVisible }
            val perDay = week.size / 7.0
            val impact = when { visible >= 3 || perDay >= 20 -> Impact.HIGH; perDay >= 5 -> Impact.MEDIUM; week.isNotEmpty() -> Impact.LOW; else -> Impact.NONE }
            out += Finding(
                "ram", "Memory", if (impact == Impact.NONE) "RAM is enough for how you use the phone" else "Apps are killed for lack of RAM", if (impact == Impact.NONE) Fix.NOT_A_CAUSE else Fix.PERMANENT, impact,
                "$tier GB RAM, Android $launchVer", "${week.size} memory kills in 7 days ($visible while visible) · swap used ${f.swapTotalKb?.let { t -> Fmt.bytes((t - (f.swapFreeKb ?: t)) * 1024) } ?: "?"}",
                "RAM cannot be upgraded (permanent), but how much is free depends on what stays resident. Each kill means a slow cold start next time. Lower the resident load: the background audit list, widgets, live wallpaper; keep RAM Plus on.",
                listOf("Memory kills/day: ${Fmt.d1(perDay)}", "Available now: ${Fmt.bytes(f.availRam)} of ${Fmt.bytes(f.totalRam)}") + deep?.ramPlusLines.orEmpty().take(3).map { "RAM Plus setting: $it" },
                listOf("Apply the background-audit items first (they free resident memory).", "Tests ▸ Multitasking retention before/after."),
                "Kills & crashes tab: kills/day should fall.", listOf(OptAction.Navigate(Tab.STABILITY, "Kill history")), 15,
            )
        }

        // ------------------------------------------------------------ battery: capacity + battery-limited throttling
        out += batteryFinding(f, benchmarks)

        // ------------------------------------------------------------ thermal / sustained
        val sus = benchmarks.lastOrNull { r -> r.metrics.any { it.key == "sustained_ratio" } }
        val ratio = sus?.metrics?.first { it.key == "sustained_ratio" }?.value
        out += if (ratio == null) Finding("thermal", "Heat", "Thermal throttling under load", Fix.UNKNOWN, Impact.UNKNOWN, null, "not measured",
            "Run Benchmark with Sustained = 10 min to see whether heat limits performance.", listOf(), listOf("Tests ▸ Sustained 10 min."), effortMin = 15, actions = listOf(OptAction.Navigate(Tab.BENCHMARK, "Benchmark")))
        else Finding(
            "thermal", "Heat", "Thermal throttling under load", if (ratio >= 75) Fix.NOT_A_CAUSE else Fix.PARTLY, if (ratio >= 75) Impact.NONE else if (ratio >= 55) Impact.MEDIUM else Impact.HIGH,
            null, "keeps ${ratio.toInt()} % of its initial speed after minutes of load",
            if (ratio >= 75) "Heat is not what slows your phone in everyday use." else "Performance drops a lot under sustained load. Causes you can change: case, charging while using, ambient heat, background load. Ageing thermal paste/pads cannot be measured separately; a service centre can replace them if it stays this low in a cool room without a case.",
            listOf("Run '${sus.label}' (${Fmt.time(sus.timestamp)})"), listOf("Re-test without case, unplugged, at room temperature."), effortMin = 15,
        )

        // ------------------------------------------------------------ CPU / chip
        val capped = f.coreFreqs.filter { it.maxKhz != null && it.scalingMaxKhz != null && it.scalingMaxKhz < it.maxKhz * 0.97 }
        out += Finding(
            "chip", "Processor", if (capped.isEmpty()) "Processor still reaches full speed" else "Processor speed is capped", if (capped.isEmpty() || f.powerSave) (if (f.powerSave) Fix.FIXABLE else Fix.NOT_A_CAUSE) else Fix.PARTLY,
            if (capped.isEmpty() && !f.powerSave) Impact.NONE else Impact.HIGH,
            f.variant?.expectedMaxFreqKhz?.joinToString(" / ") { "${it / 1000} MHz" }, f.coreFreqs.mapNotNull { it.scalingMaxKhz }.distinct().joinToString(" / ") { "${it / 1000} MHz" }.ifEmpty { "not readable" },
            if (capped.isEmpty()) "Silicon aging (NBTI/HCI) is real but chips are designed with timing margins for it; clocks are fixed and still reached. No evidence that the processor itself got slower." else "A frequency cap is active right now (power saving, heat, or a battery limiter). See the battery and heat findings.",
            capped.map { "CPU${it.cpu}: limited to ${it.scalingMaxKhz!! / 1000} of ${it.maxKhz!! / 1000} MHz" } + listOfNotNull(if (f.powerSave) "Power saving is ON" else null),
            if (f.powerSave) listOf("Turn off Power saving when you need speed.") else emptyList(), source = "NBTI/BTI literature: aging is absorbed by guard-bands",
        )

        // ------------------------------------------------------------ active throttlers right now
        val active = deep?.cooling?.filter { it.active && batteryOrThermalLimiter(it.type) }.orEmpty()
        if (active.isNotEmpty()) out += Finding(
            "limiters", "Processor", "Hardware limiters active right now", Fix.PARTLY, Impact.MEDIUM, null, active.joinToString { "${it.type} ${it.cur}/${it.max}" },
            "Kernel cooling devices that cap CPU/GPU are engaged while the phone is idle. Battery-related ones (vbat/ibat/bcl/vph) point at a weak battery; thermal ones at heat.",
            active.map { "${it.type}: state ${it.cur} of ${it.max}" }, source = "Qualcomm BCL/LMh kernel documentation",
        )

        // ------------------------------------------------------------ security of the access method (not speed, but the user must know)
        out += securityFinding(f)

        if (deep != null) out += Guidance.appsStep(f, audit, churnCandidates(f, label), label)
        val guided = out.map { Guidance.apply(f, it) }
        out.clear(); out += guided
        val plan = out.filter { it.fix in setOf(Fix.FIXABLE, Fix.PARTLY, Fix.REPAIR) && it.impact.rank <= Impact.MEDIUM.rank && it.id !in DETAIL_ONLY && it.tasks.isNotEmpty() }
        val headline = when {
            deep == null -> "Deep analysis needs Shizuku: without it only what Settings shows is visible." + if (plan.isNotEmpty()) " Found so far: " + plan.joinToString("; ") { it.title.lowercase() } + "." else ""
            plan.isEmpty() -> "Nothing left that you can fix. What remains is permanent."
            else -> "${plan.size} thing(s) you can fix."
        }
        return VerdictReport(headline, ageText, out, audit, windowH, idleApps)
    }

    // ---------------------------------------------------------------- helpers

    fun firstBootEstimate(f: Facts): Long? {
        val min2016 = 1_451_606_400_000L
        return f.apps.filter { it.system && it.installedAt > min2016 }.minOfOrNull { it.installedAt }
    }

    fun classify(procs: List<Pair<String, Long>>): Map<String, Long> {
        val m = LinkedHashMap<String, Long>()
        for ((name, kb) in procs) {
            val k = when {
                name.startsWith("com.samsung.") || name.startsWith("com.sec.") || name.startsWith("com.samsung") -> "Samsung"
                name.startsWith("com.google.") -> "Google"
                name == "system" || name == "system_server" || name.startsWith("com.android.") || name.startsWith("android.") || name.startsWith("/system") ||
                    name.startsWith("/vendor") || name.startsWith("vendor.") || name in setOf("surfaceflinger", "zygote", "zygote64", "media.codec", "audioserver", "cameraserver", "logd", "lmkd", "statsd") -> "Android core"
                else -> "Your apps"
            }
            m[k] = (m[k] ?: 0) + kb
        }
        return m
    }

    fun buildAudit(f: Facts, uids: List<UidUsage>, windowH: Double, label: (String) -> String?): List<AuditRow> {
        val perDay = 24.0 / windowH
        return uids.filter { it.cpuMs > 0 || it.wakelockMs > 0 }.map { u ->
            val pkg = u.packages.firstOrNull()
            val app = pkg?.let { p -> f.apps.firstOrNull { it.pkg == p } }
            AuditRow(
                name = Features.uidName(u.uid, u.packages, label), pkg = pkg, uid = u.uid,
                feature = u.packages.firstNotNullOfOrNull { Features.of(it) }, system = app?.system ?: (u.uid % 100_000 < 10_000),
                bgCpuMinDay = u.bgCpuBestMs?.let { it / 60_000.0 * perDay },
                cpuMinDay = u.cpuMs / 60_000.0 * perDay,
                wakelockBgMinDay = u.wakelockBgMs / 60_000.0 * perDay,
                wakeupsDay = u.alarmWakeups * perDay,
                jobsDay = u.jobCount * perDay,
                fgMinDay = app?.foregroundMs30d?.let { it / 60_000.0 / 30 },
                handled = app != null && (!app.enabled || app.standbyBucket == RESTRICTED_BUCKET || app.pkg in (f.privileged?.deep?.bgRestricted ?: emptySet())),
            )
        }.sortedByDescending { (it.bgCpuMinDay ?: it.cpuMinDay) + it.wakelockBgMinDay * 0.2 + it.wakeupsDay * 0.02 }
    }

    /** Apps that keep restarting themselves only to be killed (including ones you already handled). */
    fun churnCandidates(f: Facts, label: (String) -> String?): List<Pair<String, Int>> {
        val p = f.privileged ?: return emptyList()
        val useMinDay = { pkg: String -> f.apps.firstOrNull { it.pkg == pkg }?.foregroundMs30d?.let { it / 60_000.0 / 30 } }
        return p.exits.filter { (it.timestamp ?: f.timestamp) > f.timestamp - 7 * DAY && it.memKill(f.lmkReportSupported) && !it.userVisible && (useMinDay(it.pkg) ?: 0.0) < 5.0 }
            .groupingBy { it.pkg }.eachCount().filter { it.value >= 3 }.toList().sortedByDescending { it.second }
    }

    /** Apps whose kills you would not notice, because they restart themselves in the background. */
    data class Churner(val pkg: String, val name: String, val kills: Int, val fgMinDay: Double?, val feature: Feature?, val keep: Boolean)

    /**
     * Memory kills split into what you notice (an app you use reloads) and background churn
     * (apps that keep restarting themselves only to be killed again – CPU and memory pressure for nothing).
     * Apps you already disabled or restricted no longer count, so the step is recognised as soon as you act.
     */
    fun churnFinding(f: Facts, label: (String) -> String?): Finding {
        val p = f.privileged
        if (p == null) return Finding("churn", "Memory", "Apps restarting and being killed in the background", Fix.UNKNOWN, Impact.UNKNOWN, null, "not readable",
            "Needs Shizuku (or a PC with ADB) – Android hides the kill history from normal apps.")
        val week = p.exits.filter { (it.timestamp ?: f.timestamp) > f.timestamp - 7 * DAY && it.memKill(f.lmkReportSupported) }
        val app = { pkg: String -> f.apps.firstOrNull { it.pkg == pkg } }
        val useMinDay = { pkg: String -> app(pkg)?.foregroundMs30d?.let { it / 60_000.0 / 30 } }
        val handled = { pkg: String -> app(pkg)?.let { !it.enabled || it.standbyBucket == RESTRICTED_BUCKET || pkg in (p.deep?.bgRestricted ?: emptySet()) } == true }
        val visible = week.filter { it.userVisible }
        val yours = week.filter { !it.userVisible && (useMinDay(it.pkg) ?: 0.0) >= 5.0 }
        val churners = week.filter { !it.userVisible && (useMinDay(it.pkg) ?: 0.0) < 5.0 && !handled(it.pkg) }
            .groupingBy { it.pkg }.eachCount().filter { it.value >= 3 }
            .map { (pkg, n) ->
                val ft = Features.of(pkg)
                Churner(pkg, ft?.name ?: label(pkg) ?: pkg, n, useMinDay(pkg), ft, ft?.keep == true || Features.mustKeep(pkg))
            }.sortedByDescending { it.kills }
        val actionable = churners.filter { !it.keep }
        val stalls = Parsers.allocStalls(p.vmstat)
        val upH = f.uptimeMs / 3_600_000.0
        val stallRate = if (stalls > 0 && upH > 0.5) stalls / upH else null
        val impact = when {
            visible.size >= 3 -> Impact.HIGH
            visible.isNotEmpty() || yours.size >= 14 || actionable.sumOf { it.kills } >= 35 -> Impact.MEDIUM
            actionable.isNotEmpty() || yours.isNotEmpty() -> Impact.LOW
            else -> Impact.NONE
        }
        val fix = when { impact == Impact.NONE -> Fix.NOT_A_CAUSE; actionable.isNotEmpty() -> Fix.FIXABLE; else -> Fix.PARTLY }
        val steps = ArrayList<String>()
        val actions = ArrayList<OptAction>()
        actionable.take(6).forEach { c ->
            val known = KnownPackages.byPackage(c.pkg)?.takeIf { it.disableAllowed && app(c.pkg)?.system == true }
            val safe = known != null
            steps += if (known != null) "${c.name}: disable it (button below). You lose: ${known.sideEffects}"
            else "${c.name}: App info ▸ Battery ▸ Restricted (or uninstall it if you never use it)."
            actions += if (safe) OptAction.DisablePackage(c.pkg, "Disable ${c.name}") else OptAction.Open(dev.perflab.model.SettingsTarget("App info: ${c.name}", "android.settings.APPLICATION_DETAILS_SETTINGS", "package:${c.pkg}"))
        }
        if (f.devOptions) steps += "Developer options ▸ 'Background process limit' must say 'Standard limit' (anything else kills apps on purpose)."
        steps += "Restart the phone so the counters start from zero, then use it normally for 2–3 days."
        return Finding(
            "churn", "Memory",
            if (actionable.isNotEmpty()) "${actionable.size} apps keep restarting in the background only to be killed" else if (visible.isNotEmpty()) "Apps are killed while you use them" else "Background app kills",
            fix, impact, null,
            "last 7 days: ${visible.size} kills while you were using an app · ${yours.size} of apps you use (reload when reopened) · ${churners.sumOf { it.kills }} of background apps you barely use" +
                (stallRate?.let { " · ${Fmt.d1(it)} memory stalls/hour" } ?: ""),
            "Android closes cached apps when it needs memory – that alone is normal and costs nothing. Two patterns are not: apps you use being killed (they reload when you return), and apps you never open that keep waking themselves up (alarms, jobs, push), get killed, and wake up again. Each restart costs CPU and pushes the apps you DO use out of memory. Restricting or disabling the churners stops the cycle; uninstalling apps that never run does not change anything." +
                (stallRate?.let { " Memory stalls (an app had to wait while memory was freed) are what you feel as stutter: ${Fmt.d1(it)} per hour since the last restart." } ?: ""),
            churners.take(8).map { "${it.name}: killed ${it.kills}× in 7 days, you use it ${it.fgMinDay?.let { m -> Fmt.d1(m) } ?: "?"} min/day" + if (it.keep) " – keep (needed for security/alerts; these kills are harmless)" else "" } +
                visible.groupingBy { it.pkg }.eachCount().entries.take(4).map { "Killed while visible: ${label(it.key) ?: it.key} (${it.value}×)" } +
                listOfNotNull(stallRate?.let { "Direct-reclaim stalls: $stalls in ${Fmt.d1(upH)} h of uptime" }),
            steps,
            "Each app you disable or restrict disappears from this list immediately; after 2–3 days the kill counts and the stalls per hour should drop. Measure it: the multitasking test keeps more of your apps alive.",
            actions, 10, "Android ApplicationExitInfo (dumpsys activity exit-info); /proc/vmstat allocstall",
        )
    }

    private fun batteryOrThermalLimiter(type: String) = Regex("vbat|ibat|bcl|vph|batt|socd|lmh|cpu-isolate", RegexOption.IGNORE_CASE).containsMatchIn(type)

    private fun batteryFinding(f: Facts, runs: List<BenchRun>): Finding {
        val design = f.variant?.designCapacityMah
        val deep = f.privileged?.deep
        val asoc = f.privileged?.samsungBattery?.entries?.firstOrNull { it.key.contains("Asoc", true) }?.value?.filter { it.isDigit() }?.toIntOrNull()?.takeIf { it in 30..110 }
        val cycles = deep?.powerSupply?.get("battery_cycle")?.toIntOrNull() ?: deep?.powerSupply?.get("cycle_count")?.toIntOrNull() ?: f.cycleCount
        val learned = deep?.battery?.learnedMaxMah?.takeIf { design == null || it in design / 3..design * 2 }
        val est = f.estFullCapacityMah
        val capPct = asoc?.toDouble() ?: learned?.let { l -> design?.let { 100.0 * l / it } } ?: est?.let { e -> design?.let { 100.0 * e / it } }

        // Battery-limited throttling: compare the quick battery test at high vs low charge.
        val tests = runs.filter { r -> r.metrics.any { it.key == "bat_cpu_multi" } }
        fun lvl(r: BenchRun) = r.conditions["battery_level"]?.toIntOrNull()
        val hi = tests.filter { (lvl(it) ?: 0) >= 60 }.maxByOrNull { it.timestamp }
        val lo = tests.filter { (lvl(it) ?: 100) <= 30 }.maxByOrNull { it.timestamp }
        val drop = if (hi != null && lo != null) {
            val a = hi.metrics.first { it.key == "bat_cpu_multi" }; val b = lo.metrics.first { it.key == "bat_cpu_multi" }
            val noise = maxOf(0.05, 2 * maxOf(a.cv ?: 0.0, b.cv ?: 0.0))
            val d = (a.value - b.value) / a.value
            d to noise
        } else null
        val limiterSeen = tests.any { r -> r.metrics.any { it.key == "bat_limiter_active" && it.value > 0 } }
        val rMohm = tests.lastOrNull()?.metrics?.firstOrNull { it.key == "bat_r_mohm" }?.value

        val throttles = drop != null && drop.first > drop.second || limiterSeen
        val fix: Fix; val impact: Impact; val why: String
        when {
            throttles -> { fix = Fix.REPAIR; impact = Impact.HIGH; why = "Measured: the phone is slower at low charge than at high charge (or a battery current/voltage limiter engaged during the test). An aged battery sags under load and the Qualcomm battery limiter cuts CPU speed. A new battery removes this – it is the one hardware repair that restores speed." }
            drop != null -> { fix = Fix.NOT_A_CAUSE; impact = Impact.NONE; why = "Measured: performance at low charge equals performance at high charge, so the battery does not limit speed. Its capacity only affects how long a charge lasts." + (capPct?.let { if (it < 80) " Replace it for battery life, not for speed." else "" } ?: "") }
            else -> { fix = Fix.UNKNOWN; impact = Impact.UNKNOWN; why = "Not decided yet. Run Tests ▸ 'Battery limiter test' once above 60 % charge and once below 30 %. If the phone is slower at low charge, the battery is costing speed and a replacement is the fix; if not, the battery is not why it is slow." }
        }
        return Finding(
            "battery", "Battery", "Does the aged battery slow the phone?", fix, impact, design?.let { "$it mAh design capacity" },
            listOfNotNull(capPct?.let { "≈${it.toInt()} % capacity" + if (asoc != null) " (Samsung ASOC)" else if (learned != null) " (Android learned)" else " (estimate)" }, cycles?.let { "$it cycles" }, rMohm?.let { "≈${it.toInt()} mΩ" }).joinToString(" · ").ifEmpty { "capacity not readable" },
            why,
            listOfNotNull(
                asoc?.let { "Samsung battery health (ASOC): $it %" }, learned?.let { "Android learned capacity: $it mAh" }, est?.let { "Charge-counter estimate: ${it.toInt()} mAh" },
                cycles?.let { "Cycle count: $it" },
                drop?.let { "CPU score low vs high charge: ${Fmt.pct(-it.first * 100)} (noise ±${Fmt.pct(it.second * 100)})" },
                if (limiterSeen) "A battery/current limiter was active during a test" else null,
                rMohm?.let { "Estimated internal resistance (voltage sag ÷ current step): ${it.toInt()} mΩ – tracked over time, not judged alone" },
            ),
            if (fix == Fix.UNKNOWN) listOf("Tests ▸ Battery limiter test at > 60 %.", "Same test again when below 30 %.") else if (fix == Fix.REPAIR) listOf("Replace the battery at a Samsung service centre or a reputable repair shop (genuine part).", "Until then: keep charge above ~40 % when you need speed.") else emptyList(),
            actions = listOf(OptAction.Navigate(Tab.BENCHMARK, "Battery test")), effortMin = if (fix == Fix.REPAIR) 120 else 10,
            source = "Qualcomm BCL kernel documentation; Li-ion resistance rises with cycling (Battery University; Cannelli et al. 2023)",
        )
    }

    /** CVE-2026-0073: wireless ADB authentication bypass, fixed in the 2026-05-01 patch level. */
    fun securityFinding(f: Facts): Finding {
        val patched = f.securityPatch >= "2026-05-01"
        return Finding(
            "security", "Safety", if (patched) "Wireless debugging: patched" else "Do not use Wireless debugging on this phone", if (patched) Fix.NOT_A_CAUSE else Fix.PERMANENT, Impact.NONE,
            null, "security patch ${f.securityPatch}",
            if (patched) "Your patch level includes the fix for CVE-2026-0073. Still turn Wireless debugging off when you are done." else
                "Your phone's last security patch (${f.securityPatch}) predates the fix for CVE-2026-0073, a flaw that lets someone on the same Wi-Fi get a shell (the same level Shizuku uses) without pairing while Wireless debugging is on. Samsung no longer updates this phone, so it will not be fixed. Start Shizuku over a USB cable from a computer instead, and keep Wireless debugging OFF.",
            listOf("Fix shipped in the Android Security Bulletin of May 2026 (patch level 2026-05-01)."),
            listOf("On a computer: install Android platform-tools; on the phone enable USB debugging and connect the cable.", "In Shizuku: 'Start via connected computer' ▸ 'View command' and run that adb command on the computer.", "USB debugging only accepts computers you approve on the phone screen; unplug when done. Shizuku stops at the next restart."),
            source = "NVD CVE-2026-0073",
        )
    }
}
