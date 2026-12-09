package dev.perflab.engine

import dev.perflab.diag.Facts
import dev.perflab.model.OptAction
import dev.perflab.model.SettingsTarget
import dev.perflab.util.Fmt

/**
 * The plain-language layer of the home screen: for every cause, one sentence of why and the exact
 * things to do, each with the button that does it or opens the screen the sentence talks about.
 *
 * Rules:
 *  - every instruction is complete on its own card (never "see the other page");
 *  - buttons only use screens Android documents publicly (android.provider.Settings actions), or main Settings with the
 *    full path written out where Samsung has no public shortcut;
 *  - Samsung menu paths are taken from Samsung's own support pages (see docs/RESEARCH.md §6).
 */
object Guidance {
    // Settings screens with official, documented intent actions (android.provider.Settings).
    val settingsHome = SettingsTarget("Open Settings", "android.settings.SETTINGS")
    val devOptions = SettingsTarget("Open Developer options", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS")
    val storage = SettingsTarget("Open Storage", "android.settings.INTERNAL_STORAGE_SETTINGS")
    val powerSaving = SettingsTarget("Open Power saving", "android.settings.BATTERY_SAVER_SETTINGS")
    fun appInfo(pkg: String, name: String) = SettingsTarget("Open $name settings", "android.settings.APPLICATION_DETAILS_SETTINGS", "package:$pkg")

    const val RESTART = "Restart the phone: swipe down from the top of the screen twice, tap the power icon at the top right, then tap Restart."
    private const val CHARGE_WEEKLY = "From now on, leave the phone charging overnight at least once a week. Android only does this by itself while the phone is charging and not in use."

    private fun days(ms: Long): String { val d = ms / 86_400_000L; val h = ms / 3_600_000L; return if (d >= 2) "$d days" else if (d == 1L) "1 day" else "$h hours" }

    /** Adds summary + tasks to findings that are shown on the home screen. */
    fun apply(f: Facts, x: Finding): Finding {
        if (x.tasks.isNotEmpty()) return x
        return when (x.id) {
            "maintenance" -> x.copy(
                title = if (x.fix == Fix.FIXABLE) "Run Android's storage clean-up" else x.title,
                summary = "Android tidies up storage only while the phone is charging and not in use. " + when (val last = f.privileged?.deep?.lastIdleMaintenance) {
                    null -> ""
                    0L -> "On your phone there is no record of it ever running. "
                    else -> "On your phone it last ran ${((f.timestamp - last) / 86_400_000L).coerceAtLeast(0)} days ago. "
                } + "Untidy storage makes apps slower to load and save.",
                tasks = if (x.fix != Fix.FIXABLE) emptyList() else listOf(
                    Task("Plug in the charger."),
                    Task("Tap Run storage clean-up. Then turn the screen off and leave the phone alone for 15 minutes.", OptAction.RunIdleMaintenance),
                    Task(CHARGE_WEEKLY),
                ),
                verify = "Confirmed automatically when the clean-up date updates.",
            )
            "compiled" -> x.copy(
                title = if (x.fix == Fix.FIXABLE) "Optimise the apps you use most" else x.title,
                summary = "Some of the apps you use most run in a slow start-up mode since their last update, because Android only optimises them while charging overnight.",
                tasks = if (x.fix != Fix.FIXABLE) emptyList() else listOf(
                    Task("Plug in the charger, then tap Optimise apps. It takes 5–30 minutes; you can keep using the phone, it may get warm.", OptAction.RunBackgroundDexopt),
                    Task(CHARGE_WEEKLY),
                ),
                verify = "Confirmed automatically when the apps show as optimised.",
            )
            "uptime" -> x.copy(
                title = if (x.fix == Fix.FIXABLE) "Restart the phone (and make it automatic)" else x.title,
                summary = "The phone has been on for ${days(f.uptimeMs)} without a restart. Android's own system processes grow the longer it runs; a restart resets them.",
                tasks = if (x.fix != Fix.FIXABLE) emptyList() else listOf(
                    Task(RESTART),
                    Task("Make it automatic: tap Open Settings, then Battery and device care ▸ ⋮ (top right) ▸ Automation ▸ Auto restart at set times. Switch it on and choose a time at night. (On some versions it is under ⋮ ▸ Auto optimisation.)", OptAction.Open(settingsHome)),
                ),
                verify = "Confirmed automatically after the restart.",
            )
            "freezer" -> x.copy(
                title = if (x.fix == Fix.FIXABLE) "Turn on the app freezer" else x.title,
                summary = "Android can freeze apps you are not using so they use no processor at all. On your phone this is switched off.",
                tasks = if (x.fix != Fix.FIXABLE) emptyList() else listOf(
                    Task("Tap Turn on.", OptAction.SetFreezer(true)),
                    Task("Then $RESTART".replace("Then Restart", "Then restart")),
                ),
                verify = "Confirmed automatically after the restart.",
            )
            "free_space" -> {
                val target = (f.dataTotal * 0.2 - f.dataFree).coerceAtLeast(0.0)
                x.copy(
                    title = "Free up storage space",
                    summary = "Storage is ${Fmt.pct(100.0 - 100.0 * f.dataFree / f.dataTotal)} full. Above about 85 %, the storage chip writes much more slowly.",
                    tasks = listOf(Task("Tap Open Storage. Tap the biggest category (usually Videos or Images) and delete, or copy to a computer and then delete, about ${Fmt.bytes(target.toLong())}.", OptAction.Open(storage))),
                    verify = "Confirmed automatically when at least 20 % is free.",
                )
            }
            "chip" -> if (f.powerSave && x.fix == Fix.FIXABLE) x.copy(
                title = "Turn off Power saving",
                summary = "Power saving is on. It caps the processor speed.",
                tasks = listOf(Task("Tap Open Power saving and switch Power saving off.", OptAction.Open(powerSaving))),
                verify = "Confirmed automatically when power saving is off.",
            ) else x.copy(summary = x.why.substringBefore(". ") + ".")
            "battery" -> when (x.fix) {
                Fix.REPAIR -> x.copy(
                    title = "Replace the battery",
                    summary = "Tested: your phone is slower at low charge than at high charge. The worn battery makes the processor slow down.",
                    tasks = listOf(
                        Task("Get the battery replaced at a Samsung Service Centre (ask for a genuine Samsung battery). This is the one repair that gives speed back."),
                        Task("Until then: when you need the phone to be fast, charge it before it drops below 40 %."),
                    ),
                    verify = "After the replacement, run the battery check again.",
                )
                Fix.NOT_A_CAUSE -> x.copy(summary = "Tested: the battery does not slow the phone down.")
                else -> x.copy(summary = "Not tested yet – use the battery check above.")
            }
            "thermal" -> if (x.fix == Fix.PARTLY) x.copy(
                title = "Keep the phone cooler during heavy use",
                summary = "Tested: under long use the phone keeps only part of its speed because it gets hot (${x.now}).",
                tasks = listOf(
                    Task("For long gaming, navigation or video calls: take the case off."),
                    Task("Avoid heavy use while the phone is charging – charging heats it up too."),
                ),
                verify = "Run the heat check again without the case.",
            ) else x.copy(summary = if (x.fix == Fix.NOT_A_CAUSE) "Tested: heat does not slow your phone down in normal use." else "Not tested yet – use the heat check above.")
            "os_growth" -> x.copy(title = "Newer, heavier Android than at launch", summary = "Your phone started on Android ${x.then?.removePrefix("Android ") ?: "?"} and now runs ${x.now.substringBefore(" ·")}. Each update uses more memory, and Samsung does not allow going back.")
            "ram" -> x.copy(title = "Limited memory (${dev.perflab.diag.DeviceCatalog.ramTierGb(f.totalRam)} GB)",
                summary = "Memory cannot be upgraded. In the last 7 days Android closed apps ${x.now.substringBefore(" memory kills")} times to make room. The only way to free some is to stop apps that run in the background without you using them.")
            "flash_wear" -> x.copy(title = "Storage chip wear", summary = x.why.substringBefore(". ") + ".")
            else -> x.copy(summary = x.summary ?: x.why.substringBefore(". ") + ".")
        }
    }

    /**
     * The single home-screen step for apps that run without being used: background CPU since the last charge
     * and apps that keep restarting themselves only to be killed. One line per app, one button per app.
     */
    fun appsStep(f: Facts, audit: List<AuditRow>, churn: List<Pair<String, Int>>, label: (String) -> String?): Finding {
        val restricted = f.privileged?.deep?.bgRestricted ?: emptySet()
        val app = { pkg: String -> f.apps.firstOrNull { it.pkg == pkg } }
        val keep = { pkg: String -> Features.mustKeep(pkg) || Features.of(pkg)?.keep == true }
        data class C(val pkg: String, val name: String, val bgMin: Double?, val kills: Int, val useMin: Double?)
        val cands = LinkedHashMap<String, C>()
        audit.filter { r ->
            r.pkg != null && r.uid % 100_000 >= 10_000 && !r.name.contains(" shared)") && app(r.pkg) != null &&
                (r.bgCpuMinDay ?: 0.0) >= 2.0 && (r.fgMinDay ?: 0.0) < 5.0 && !keep(r.pkg)
        }.forEach { r -> cands[r.pkg!!] = C(r.pkg, Features.of(r.pkg)?.name ?: r.name, r.bgCpuMinDay, 0, r.fgMinDay) }
        churn.filter { (pkg, _) -> app(pkg) != null && !keep(pkg) }.forEach { (pkg, n) ->
            val prev = cands[pkg]
            val use = app(pkg)?.foregroundMs30d?.let { it / 60_000.0 / 30 }
            cands[pkg] = prev?.copy(kills = n) ?: C(pkg, Features.of(pkg)?.name ?: label(pkg) ?: pkg, null, n, use)
        }
        val list = cands.values.sortedByDescending { (it.bgMin ?: 0.0) + it.kills * 0.5 }.take(8)
        val handled = { pkg: String -> app(pkg)?.let { !it.enabled || it.standbyBucket == VerdictEngine.RESTRICTED_BUCKET || pkg in restricted } == true }
        val open = list.filter { !handled(it.pkg) }
        val cost = list.sumOf { (it.bgMin ?: 0.0) } + list.sumOf { it.kills } / 2.0
        val tasks = list.map { c ->
            val what = buildList {
                c.bgMin?.let { add("ran ${Fmt.d1(it)} min a day in the background") }
                if (c.kills > 0) add("restarted itself ${c.kills} times this week")
            }.joinToString(" and ")
            val use = c.useMin?.let { if (it < 0.5) "you almost never open it" else "you open it about ${Fmt.d1(it)} min a day" } ?: "you rarely open it"
            if (handled(c.pkg)) Task("${c.name} – done ✓ (it only runs when you open it now)", done = true)
            else {
                val known = KnownPackages.byPackage(c.pkg)?.takeIf { it.disableAllowed && app(c.pkg)?.system == true }
                if (known != null) Task("${c.name}: $what, $use. Tap Disable to switch it off. What you lose: ${known.sideEffects}", OptAction.DisablePackage(c.pkg, "Disable ${c.name}"))
                else Task("${c.name}: $what, $use. Tap Restrict so it only runs while you have it open.", OptAction.RestrictBackground(c.pkg, c.name))
            }
        }
        val fix = if (open.isEmpty()) Fix.NOT_A_CAUSE else Fix.FIXABLE
        val impact = when { open.isEmpty() -> Impact.NONE; cost >= 60 -> Impact.HIGH; cost >= 10 -> Impact.MEDIUM; else -> Impact.LOW }
        return Finding(
            "apps", "Apps", if (open.isEmpty()) "No apps run needlessly in the background" else if (open.size == 1) "Stop 1 app that runs without you using it" else "Stop ${open.size} apps that run without you using them",
            fix, impact, null, "${open.size} to stop, ${list.size - open.size} done",
            "Apps that start themselves use processor time and memory and push the apps you do use out of memory.",
            summary = "These apps start by themselves, use the processor and memory, and push the apps you DO use out of memory – that is why apps reload when you go back to them. After this they only run while you have them open; you can still use them normally.",
            tasks = tasks, verify = "Each app gets a ✓ as soon as it is done.", effortMin = 3,
            source = "AOSP BatteryStats; ApplicationExitInfo; ActivityManager#isBackgroundRestricted",
        )
    }
}
