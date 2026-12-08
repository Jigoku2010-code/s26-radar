package dev.a52s.perflab

import dev.a52s.perflab.diag.AppRow
import dev.a52s.perflab.diag.CoreFreq
import dev.a52s.perflab.diag.DeviceCatalog
import dev.a52s.perflab.diag.Facts
import dev.a52s.perflab.diag.Parsers
import dev.a52s.perflab.diag.PrivilegedData
import dev.a52s.perflab.engine.Engine
import dev.a52s.perflab.model.OptAction
import dev.a52s.perflab.model.Severity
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

    /** A healthy A52s 5G (6 GB): nothing above "low" should fire. */
    private fun healthy() = Facts(
        timestamp = now, model = "SM-A528B", variant = DeviceCatalog.identify("SM-A528B"), androidRelease = "14", sdk = 34, oneUi = "6.1",
        securityPatch = "2025-03-01", uptimeMs = 2 * day, cores = 8,
        coreFreqs = (0..7).map { CoreFreq(it, 1_000_000, 300_000, if (it < 4) 1_900_800 else 2_400_000, if (it < 4) 1_900_800 else 2_400_000, "walt") },
        totalRam = 5_652_872L * 1024, availRam = 2 * GB, lowMemThreshold = 200L shl 20, lowMemory = false,
        swapTotalKb = 4_194_300, swapFreeKb = 3_000_000, psi = null, dataTotal = 110 * GB, dataFree = 40 * GB,
        batteryTempC = 31.0, batteryLevel = 70, charging = false, batteryHealthCode = 2, estFullCapacityMah = 4200.0, cycleCount = null,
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
        assertFalse(Engine.analyse(healthy()).any { it.id == "battery_worn" })           // 4200/4500 = 93 %
        assertEquals(Severity.HIGH, Engine.analyse(healthy().copy(estFullCapacityMah = 3000.0)).first { it.id == "battery_worn" }.severity)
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
}
