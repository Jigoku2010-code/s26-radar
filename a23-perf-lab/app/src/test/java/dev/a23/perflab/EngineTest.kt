package dev.a23.perflab

import dev.a23.perflab.bench.BenchMetric

import dev.a23.perflab.bench.BenchRun

import dev.a23.perflab.diag.AppRow
import dev.a23.perflab.diag.CoreFreq
import dev.a23.perflab.diag.DeviceCatalog
import dev.a23.perflab.diag.Facts
import dev.a23.perflab.diag.Parsers
import dev.a23.perflab.diag.PrivilegedData
import dev.a23.perflab.engine.Engine
import dev.a23.perflab.model.OptAction
import dev.a23.perflab.model.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
}
