package dev.perflab

import dev.perflab.bench.BenchMetric

import dev.perflab.bench.BenchRun

import dev.perflab.diag.AppRow
import dev.perflab.diag.CoreFreq
import dev.perflab.diag.DeviceCatalog
import dev.perflab.diag.Facts
import dev.perflab.diag.Parsers
import dev.perflab.diag.PrivilegedData
import dev.perflab.engine.Engine
import dev.perflab.model.OptAction
import dev.perflab.model.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import dev.perflab.diag.DeepData
import org.junit.Test

class EngineTest {
    private val GB = 1L shl 30
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun app(pkg: String, system: Boolean = false, fgs: Long = 0, fg: Long = 0, lastUsed: Long = now, cache: Long = 0, exempt: Boolean = false, pss: Long? = null) =
        AppRow(pkg, pkg, system, false, true, now - 400 * day, now - 10 * day, lastUsed, fg, fgs, 0, 100L shl 20, 50L shl 20, cache,
            exempt, false, emptyList(), emptyList(), true, residentPssKb = pss)

    /** A healthy A23 5G (4 GB): nothing above "low" should fire. */
    private fun healthy() = Facts(
        timestamp = now, model = "SM-A236B", variant = DeviceCatalog.identify("SM-A236B"), androidRelease = "14", sdk = 34, oneUi = "6.1",
        securityPatch = "2025-03-01", uptimeMs = 2 * day, cores = 8,
        coreFreqs = (0..7).map { CoreFreq(it, 1_000_000, 300_000, if (it < 6) 1_708_800 else 2_208_000, if (it < 6) 1_708_800 else 2_208_000, "walt") },
        totalRam = 3_678_000L * 1024, availRam = 1_300L * (1L shl 20), lowMemThreshold = 200L shl 20, lowMemory = false,
        swapTotalKb = 4_194_300, swapFreeKb = 3_000_000, psi = null, dataTotal = 110 * GB, dataFree = 40 * GB,
        batteryTempC = 31.0, batteryLevel = 70, charging = false, batteryHealthCode = 2, estFullCapacityMah = 4700.0, cycleCount = null,
        thermalStatus = 0, thermalHeadroom = 0.3f, powerSave = false, windowAnim = 1f, transitionAnim = 1f, animatorAnim = 1f,
        alwaysFinishActivities = false, devOptions = false, refreshHz = 120f, maxRefreshHz = 120f, liveWallpaper = null,
        accessibilityServices = emptyList(), defaultLauncher = "com.sec.android.app.launcher", usageAccess = true,
        apps = listOf(app("com.whatsapp"), app("com.spotify.music", fgs = 2 * 3_600_000L, fg = 3 * 3_600_000L)), shizuku = false, privileged = null,
    )

    @Test fun healthyPhoneHasNoSeriousFindings() {
        val recs = Engine.analyse(healthy())
        assertTrue(recs.joinToString { it.id }, recs.none { it.severity.rank <= Severity.MODERATE.rank })
        // Animations at 1.0 → a low-priority, explicitly "perceived only" suggestion
        val anim = recs.first { it.id == "animations" }
        assertEquals("Perceived responsiveness only", anim.benefitType.label)
        assertTrue(anim.actions.any { it is OptAction.SetGlobalSetting })
    }

    @Test fun storageThresholds() {
        assertEquals(Severity.CRITICAL, Engine.analyse(healthy().copy(dataFree = 1 * GB)).first { it.id == "storage_low" }.severity)
        assertEquals(Severity.HIGH, Engine.analyse(healthy().copy(dataFree = 9 * GB)).first { it.id == "storage_low" }.severity)
        assertEquals(Severity.MODERATE, Engine.analyse(healthy().copy(dataFree = 15 * GB)).first { it.id == "storage_low" }.severity)
        assertFalse(Engine.analyse(healthy()).any { it.id == "storage_low" })
    }

    @Test fun memoryPressureAndThermal() {
        val recs = Engine.analyse(healthy().copy(availRam = 400L shl 20, lowMemory = true, thermalStatus = 3, batteryTempC = 44.0))
        assertEquals(Severity.HIGH, recs.first { it.id == "memory_pressure" }.severity)
        assertEquals(Severity.CRITICAL, recs.first { it.id == "thermal_now" }.severity)
    }

    @Test fun cpuCapDetected() {
        val f = healthy().copy(coreFreqs = healthy().coreFreqs.map { if (it.cpu >= 4) it.copy(scalingMaxKhz = 1_500_000) else it })
        val r = Engine.analyse(f).first { it.id == "cpu_capped" }
        assertEquals(4, r.evidence.count { it.startsWith("CPU") })
    }

    @Test fun backgroundServicesNeedEvidence() {
        val f = healthy().copy(apps = listOf(app("com.example.tracker", fgs = 100 * 3_600_000L, fg = 10 * 60_000L)))
        assertTrue(Engine.analyse(f).any { it.id == "background_services" })
        // Same data without Usage Access → rule must not fire, and the app must ask for access instead
        val noAccess = Engine.analyse(f.copy(usageAccess = false))
        assertFalse(noAccess.any { it.id == "background_services" }); assertTrue(noAccess.any { it.id == "grant_usage" })
    }

    @Test fun systemPackageOnlyWhenMeasuredAndUnused() {
        val fb = app("com.facebook.services", system = true, lastUsed = 0, pss = 60_000)
        val priv = PrivilegedData(emptyList(), null, null, null, null, null, null, emptyList(), emptyMap(), emptyMap(), emptyList(), emptyMap(), null, null, null)
        val r = Engine.analyse(healthy().copy(apps = listOf(fb), privileged = priv, shizuku = true)).first { it.id == "system_disable" }
        assertTrue(r.actions.single() is OptAction.DisablePackage)
        // Not resident → no recommendation (an idle preinstalled app costs nothing)
        assertFalse(Engine.analyse(healthy().copy(apps = listOf(fb.copy(residentPssKb = null)), privileged = priv, shizuku = true)).any { it.id == "system_disable" })
        // GOS is never offered even if busy
        val gos = app("com.samsung.android.game.gos", system = true, lastUsed = 0, pss = 90_000)
        assertFalse(Engine.analyse(healthy().copy(apps = listOf(gos), privileged = priv, shizuku = true)).any { it.id == "system_disable" })
    }

    @Test fun boostersAndDontKeepActivities() {
        val recs = Engine.analyse(healthy().copy(alwaysFinishActivities = true, apps = listOf(app("com.super.phonecleaner"))))
        assertEquals(Severity.CRITICAL, recs.first { it.id == "dont_keep_activities" }.severity)
        assertTrue(recs.any { it.id == "boosters" })
    }

    @Test fun batteryEstimateRule() {
        assertFalse(Engine.analyse(healthy()).any { it.id == "battery_worn" })           // 4700/5000 = 94 %
        assertEquals(Severity.HIGH, Engine.analyse(healthy().copy(estFullCapacityMah = 3300.0)).first { it.id == "battery_worn" }.severity)
    }

    @Test fun launcherJankFromGfx() {
        val priv = PrivilegedData(emptyList(), null, null, null, Parsers.GfxStats(2000, 700, 35.0, 8, 30, 40, 80), 4, null, emptyList(), emptyMap(), emptyMap(), emptyList(), emptyMap(), null, null, null)
        assertEquals(Severity.HIGH, Engine.analyse(healthy().copy(privileged = priv, shizuku = true)).first { it.id == "launcher_jank" }.severity)
    }

    @Test fun everyRecommendationIsComplete() {
        val worst = healthy().copy(dataFree = 1 * GB, lowMemory = true, availRam = 300L shl 20, thermalStatus = 2, powerSave = true,
            alwaysFinishActivities = true, liveWallpaper = "Bubbles", refreshHz = 60f, uptimeMs = 30 * day, estFullCapacityMah = 3100.0,
            apps = listOf(app("x.cleaner"), app("com.big", cache = 2 * GB, exempt = true)))
        Engine.analyse(worst).forEach { r ->
            assertTrue(r.id, r.problem.isNotBlank() && r.evidence.isNotEmpty() && r.change.isNotBlank() && r.risks.isNotBlank() && r.reversible.isNotBlank() && r.steps.isNotEmpty())
        }
    }

    private fun priv(exits: List<Parsers.ExitRecord> = emptyList(), vm: Map<String, Long> = emptyMap(), dex: Map<String, String> = emptyMap()) =
        PrivilegedData(emptyList(), null, null, null, null, null, null, emptyList(), emptyMap(), emptyMap(), emptyList(), emptyMap(), null, null, null,
            exits = exits, vmstat = vm, dexopt = dex)

    private fun exit(pkg: String, reason: Int, importance: Int = 400, ago: Long = day, status: Int = 0) =
        Parsers.ExitRecord(pkg, pkg, now - ago, reason, status, importance, 200_000, 300_000)

    /** Home-screen rule: every step has concrete tasks, no button sends you to another page of this app,
     *  and every Settings button uses an official android.provider.Settings action. */
    @Test fun homeStepsAreSelfContainedAndUseOfficialScreens() {
        val official = setOf("android.settings.SETTINGS", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS", "android.settings.INTERNAL_STORAGE_SETTINGS",
            "android.settings.BATTERY_SAVER_SETTINGS", "android.settings.APPLICATION_DETAILS_SETTINGS")
        val f = healthy().copy(dataFree = 5 * GB, powerSave = true, alwaysFinishActivities = true, uptimeMs = 20 * day, shizuku = true,
            privileged = priv(dex = mapOf("com.whatsapp" to "verify")).copy(deep = DeepData(null, 0L, false, null, null, null, emptyMap(), emptyList(), emptyList(), emptyMap(), emptyMap(), null, emptyList())),
            apps = listOf(app("com.whatsapp", fg = 30 * 60 * 60_000L)))
        val v = dev.perflab.engine.VerdictEngine.analyse(f)
        assertTrue(v.plan.size >= 5)
        v.plan.forEach { x ->
            assertTrue("${x.id} has no tasks", x.tasks.isNotEmpty())
            assertTrue("${x.id} has no summary", !x.summary.isNullOrBlank())
            x.tasks.mapNotNull { it.action }.forEach { a ->
                assertFalse("${x.id} points to another page", a is OptAction.Navigate)
                if (a is OptAction.Open) assertTrue("${x.id}: ${a.target.action}", a.target.action in official)
            }
            x.tasks.forEach { t -> assertFalse("${x.id}: '${t.text}' refers to another tab", Regex("tab|Expert|Background audit|Benchmark", RegexOption.IGNORE_CASE).containsMatchIn(t.text)) }
        }
    }

    @Test fun appsStepRestrictsOrDisablesAndNeverTouchesKeepers() {
        val exits = (1..18).map { exit("com.google.android.apps.restore", Parsers.REASON_LOW_MEMORY) } +
            (1..21).map { exit("com.azure.authenticator", Parsers.REASON_LOW_MEMORY) } + (1..9).map { exit("com.bose.bosemusic", Parsers.REASON_LOW_MEMORY) }
        val apps = listOf(app("com.google.android.apps.restore", system = true), app("com.azure.authenticator"), app("com.bose.bosemusic"))
        val f = healthy().copy(apps = apps, privileged = priv(exits), shizuku = true)
        val s = dev.perflab.engine.Guidance.appsStep(f, emptyList(), dev.perflab.engine.VerdictEngine.churnCandidates(f) { null }) { null }
        assertEquals(2, s.tasks.size)
        assertTrue(s.tasks.any { it.action is OptAction.DisablePackage })
        assertTrue(s.tasks.any { (it.action as? OptAction.RestrictBackground)?.pkg == "com.bose.bosemusic" })
        assertFalse(s.tasks.any { it.text.contains("authenticator", true) })
        // after restricting Bose, its line shows done and only Android Switch is left
        val done = f.copy(privileged = f.privileged!!.copy(deep = DeepData(null, null, null, null, null, null, emptyMap(), emptyList(), emptyList(), emptyMap(), emptyMap(), null, emptyList(), bgRestricted = setOf("com.bose.bosemusic"))))
        val s2 = dev.perflab.engine.Guidance.appsStep(done, emptyList(), dev.perflab.engine.VerdictEngine.churnCandidates(done) { null }) { null }
        assertTrue(s2.tasks.single { it.text.contains("bose", true) }.done)
        assertTrue(s2.title.startsWith("Stop 1 app"))
    }

    @Test fun churnSeparatesBackgroundRestartsFromYourApps() {
        val exits = (1..18).map { exit("com.google.android.apps.restore", Parsers.REASON_LOW_MEMORY) } +
            (1..21).map { exit("com.azure.authenticator", Parsers.REASON_LOW_MEMORY) } +
            (1..5).map { exit("com.whatsapp", Parsers.REASON_LOW_MEMORY) }
        val apps = listOf(app("com.google.android.apps.restore", system = true), app("com.azure.authenticator"), app("com.whatsapp", fg = 30 * 60 * 60_000L))
        val f = healthy().copy(apps = apps, privileged = priv(exits, vm = mapOf("allocstall_normal" to 1_700_000L)), shizuku = true)
        val c = dev.perflab.engine.VerdictEngine.churnFinding(f) { null }
        assertEquals(dev.perflab.engine.Fix.FIXABLE, c.fix)
        assertTrue(c.title.startsWith("1 apps keep restarting"))                         // Android Switch only; Authenticator is kept
        assertTrue(c.actions.any { it is OptAction.DisablePackage && it.pkg == "com.google.android.apps.restore" })
        assertTrue(c.evidence.any { it.contains("keep") })
        assertTrue(c.now.contains("5 of apps you use"))
        assertTrue(c.now.contains("stalls/hour"))
        // once you disable it, the step is recognised immediately
        val done = f.copy(apps = apps.map { if (it.pkg == "com.google.android.apps.restore") it.copy(enabled = false) else it })
        assertFalse(dev.perflab.engine.VerdictEngine.churnFinding(done) { null }.title.contains("keep restarting"))
    }

    @Test fun memoryKillsOfVisibleAppsAreCritical() {
        val exits = (1..3).map { exit("com.whatsapp", Parsers.REASON_LOW_MEMORY, importance = 100) } + exit("com.spotify.music", Parsers.REASON_SIGNALED, status = 9)
        val r = Engine.analyse(healthy().copy(privileged = priv(exits), shizuku = true)).first { it.id == "lmk_kills" }
        assertEquals(Severity.CRITICAL, r.severity)
        assertTrue(r.evidence.any { it.startsWith("com.whatsapp: killed 3") })
        // Background-only, rare kills → low; kills older than 7 days ignored
        val bg = Engine.analyse(healthy().copy(privileged = priv(listOf(exit("a", Parsers.REASON_LOW_MEMORY), exit("b", Parsers.REASON_LOW_MEMORY, ago = 30 * day))), shizuku = true))
        assertEquals(Severity.LOW, bg.first { it.id == "lmk_kills" }.severity)
        // SIGKILL counts only on firmware without lmkd kill reporting; other signals never
        val sigkill = priv(listOf(exit("a", Parsers.REASON_SIGNALED, status = 9)))
        assertFalse(Engine.analyse(healthy().copy(privileged = sigkill, shizuku = true)).any { it.id == "lmk_kills" })
        assertTrue(Engine.analyse(healthy().copy(privileged = sigkill, shizuku = true, lmkReportSupported = false)).any { it.id == "lmk_kills" })
        assertFalse(Engine.analyse(healthy().copy(privileged = priv(listOf(exit("a", Parsers.REASON_SIGNALED, status = 15))), shizuku = true, lmkReportSupported = false)).any { it.id == "lmk_kills" })
    }

    @Test fun crashesAnrsAndNoHistoryWithoutShizuku() {
        val exits = listOf("a", "b", "c", "d").map { exit(it, Parsers.REASON_CRASH) } + (1..6).map { exit("e", Parsers.REASON_ANR) }
        val recs = Engine.analyse(healthy().copy(privileged = priv(exits), shizuku = true))
        assertEquals("Many different apps are crashing", recs.first { it.id == "app_crashes" }.title)
        assertEquals(Severity.HIGH, recs.first { it.id == "anrs" }.severity)
        val plain = Engine.analyse(healthy())
        assertTrue(plain.none { it.id in setOf("lmk_kills", "app_crashes", "anrs") })
    }

    @Test fun uncompiledFrequentlyUsedAppsOfferDexopt() {
        val apps = listOf(app("com.instagram.android", fg = 5 * 3_600_000L), app("com.rare", fg = 60_000L))
        val f = healthy().copy(apps = apps, shizuku = true, privileged = priv(dex = mapOf("com.instagram.android" to "verify", "com.rare" to "verify")))
        val r = Engine.analyse(f).first { it.id == "uncompiled_apps" }
        assertEquals(1, r.evidence.size)
        assertTrue(r.actions.single() is OptAction.RunBackgroundDexopt)
        assertFalse(Engine.analyse(f.copy(privileged = priv(dex = mapOf("com.instagram.android" to "speed-profile")))).any { it.id == "uncompiled_apps" })
    }

    @Test fun slowLaunchAndRetentionFromBenchmarks() {
        val run = BenchRun("1", now, "before", emptyMap(), listOf(
            BenchMetric("launch_com.whatsapp", "Cold start: WhatsApp", 3400.0, "ms", false),
            BenchMetric("launch_com.android.settings", "Cold start: Settings", 600.0, "ms", false),
            BenchMetric("retention_alive", "Apps still in memory after opening 5", 40.0, "%", true, note = "2 of 5 processes alive"),
            BenchMetric("retention_relaunch", "Re-open first app", 2100.0, "ms", false, note = "launch state: COLD – it was killed"),
        ), emptyList())
        val recs = Engine.analyse(healthy(), listOf(run))
        val slow = recs.first { it.id == "slow_launch" }
        assertEquals(Severity.HIGH, slow.severity); assertTrue(slow.evidence.first().contains("WhatsApp"))
        assertEquals(Severity.HIGH, recs.first { it.id == "low_retention" }.severity)
        assertTrue(Engine.analyse(healthy()).none { it.id == "slow_launch" || it.id == "low_retention" })
    }

    // ---------------------------------------------------------------- v2 verdict engine
    private fun deep(
        maint: Long? = now - day, frag: Pair<Long, Long>? = 2000L to 8000L, freezer: Boolean? = true, devOpts: Map<String, String> = emptyMap(),
        bs: dev.perflab.diag.BatteryStatsData? = null, flash: dev.perflab.diag.FlashHealth? = null,
    ) = dev.perflab.diag.DeepData(bs, maint, freezer, null, frag?.let { dev.perflab.diag.F2fsStats("dm-9", it.first, it.second, 1_000_000) }, flash,
        emptyMap(), emptyList(), emptyList(), mapOf("ro.product.first_api_level" to "31"), devOpts, false, emptyList())

    private fun withDeep(d: dev.perflab.diag.DeepData) = healthy().copy(shizuku = true, privileged = priv().copy(deep = d))

    @Test fun verdictWithoutShizukuSaysWhatIsUnknown() {
        val v = dev.perflab.engine.VerdictEngine.analyse(healthy())
        assertTrue(v.unknown.any { it.id == "maintenance" }); assertTrue(v.unknown.any { it.id == "background" })
        assertTrue(v.headline.contains("Shizuku"))
    }

    @Test fun overdueMaintenanceAndFragmentationIsTopOfPlan() {
        val v = dev.perflab.engine.VerdictEngine.analyse(withDeep(deep(maint = now - 40 * day, frag = 8000L to 2000L)))
        val m = v.findings.first { it.id == "maintenance" }
        assertEquals(dev.perflab.engine.Fix.FIXABLE, m.fix); assertEquals(dev.perflab.engine.Impact.HIGH, m.impact)
        assertEquals("maintenance", v.plan.first().id)
        assertTrue(m.actions.contains(OptAction.RunIdleMaintenance))
        // Healthy storage → explicitly ruled out
        assertTrue(dev.perflab.engine.VerdictEngine.analyse(withDeep(deep())).notCauses.any { it.id == "maintenance" })
        // "Never" recorded counts as overdue
        assertEquals(dev.perflab.engine.Fix.FIXABLE, dev.perflab.engine.VerdictEngine.analyse(withDeep(deep(maint = 0L))).findings.first { it.id == "maintenance" }.fix)
    }

    @Test fun freezerDevOptionsAndFlash() {
        val v = dev.perflab.engine.VerdictEngine.analyse(withDeep(deep(freezer = false, devOpts = mapOf("debug.egl.force_msaa" to "true"), flash = dev.perflab.diag.FlashHealth(11, 10, 2, "UFS"))))
        assertEquals(dev.perflab.engine.Fix.FIXABLE, v.findings.first { it.id == "freezer" }.fix)
        val d = v.findings.first { it.id == "dev_options" }
        assertEquals(dev.perflab.engine.Impact.HIGH, d.impact); assertTrue(d.actions.contains(OptAction.ResetDebugProp("debug.egl.force_msaa")))
        assertEquals(dev.perflab.engine.Fix.PERMANENT, v.findings.first { it.id == "flash_wear" }.fix)
        val ok = dev.perflab.engine.VerdictEngine.analyse(withDeep(deep(flash = dev.perflab.diag.FlashHealth(2, 2, 1, "UFS"))))
        assertEquals(dev.perflab.engine.Fix.NOT_A_CAUSE, ok.findings.first { it.id == "flash_wear" }.fix)
    }

    @Test fun batteryLimiterVerdictComesFromTheLowVsHighChargeTest() {
        fun run(level: Int, score: Double) = BenchRun(level.toString(), now, "bat", mapOf("battery_level" to "$level"), listOf(BenchMetric("bat_cpu_multi", "x", score, "u", true, 0.01)), emptyList())
        val e = dev.perflab.engine.VerdictEngine
        assertEquals(dev.perflab.engine.Fix.UNKNOWN, e.analyse(healthy()).findings.first { it.id == "battery" }.fix)
        assertEquals(dev.perflab.engine.Fix.REPAIR, e.analyse(healthy(), listOf(run(85, 1000.0), run(20, 800.0))).findings.first { it.id == "battery" }.fix)
        assertEquals(dev.perflab.engine.Fix.NOT_A_CAUSE, e.analyse(healthy(), listOf(run(85, 1000.0), run(20, 990.0))).findings.first { it.id == "battery" }.fix)
    }

    @Test fun backgroundAuditAnswersTheUninstallQuestion() {
        val bs = dev.perflab.diag.BatteryStatsData(24 * 3_600_000L, null, null, null, null, null, listOf(
            dev.perflab.diag.UidUsage(10123, listOf("com.facebook.katana"), 900_000, 100_000, mapOf("T" to 10_000L, "B" to 600_000L), wakelockBgMs = 1_200_000, alarmWakeups = 200),
            dev.perflab.diag.UidUsage(10200, listOf("com.whatsapp"), 60_000, 10_000, mapOf("T" to 60_000L, "B" to 10_000L)),
        ), emptyList())
        val apps = listOf(app("com.facebook.katana", fg = 30 * 60_000L), app("com.whatsapp", fg = 30 * 3_600_000L), app("com.idle.one"), app("com.idle.two"))
        val f = healthy().copy(apps = apps, shizuku = true, privileged = priv().copy(deep = deep(bs = bs)))
        val v = dev.perflab.engine.VerdictEngine.analyse(f)
        assertEquals(2, v.idleApps)
        val fb = v.audit.first { it.pkg == "com.facebook.katana" }
        assertTrue(fb.wasteful); assertEquals(10.0, fb.bgCpuMinDay!!, 0.01); assertEquals("Facebook", fb.feature!!.name)
        assertFalse(v.audit.first { it.pkg == "com.whatsapp" }.wasteful)
        assertTrue(v.findings.first { it.id == "background" }.evidence.first().startsWith("Facebook"))
    }

    @Test fun securityFindingDependsOnPatchLevel() {
        assertEquals(dev.perflab.engine.Fix.PERMANENT, dev.perflab.engine.VerdictEngine.securityFinding(healthy().copy(securityPatch = "2025-09-01")).fix)
        assertEquals(dev.perflab.engine.Fix.NOT_A_CAUSE, dev.perflab.engine.VerdictEngine.securityFinding(healthy().copy(securityPatch = "2026-09-01")).fix)
    }

    @Test fun softwareAgingUsesPostRestartBaseline() {
        val mem = listOf(Parsers.ProcMem("system", 1, 500_000))
        val f = healthy().copy(uptimeMs = 10 * day, shizuku = true, privileged = priv().copy(topMemory = mem))
        val v = dev.perflab.engine.VerdictEngine.analyse(f, samples = listOf(dev.perflab.engine.SysSample(now - 11 * day, 30 * 60_000L, 300_000)))
        val u = v.findings.first { it.id == "uptime" }
        assertEquals(dev.perflab.engine.Impact.MEDIUM, u.impact); assertTrue(u.evidence.any { it.startsWith("growth") })
    }
}
