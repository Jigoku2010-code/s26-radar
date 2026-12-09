package dev.perflab

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.perflab.diag.AppRow
import dev.perflab.diag.CoreFreq
import dev.perflab.diag.DeepData
import dev.perflab.diag.DeviceCatalog
import dev.perflab.diag.Facts
import dev.perflab.diag.Parsers
import dev.perflab.diag.PrivilegedData
import dev.perflab.engine.VerdictEngine
import dev.perflab.privileged.ShizukuState
import dev.perflab.ui.HomeScreen
import dev.perflab.ui.MainViewModel
import dev.perflab.ui.PerfTheme
import dev.perflab.ui.UiState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the home screen with a realistic A52s state and saves a PNG (only when -Dshots=<dir> is set). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w400dp-h2600dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val now = System.currentTimeMillis()
    private val day = 86_400_000L
    private val GB = 1L shl 30

    private fun app(pkg: String, label: String, system: Boolean = false, fgMin: Long = 0) = AppRow(pkg, label, system, false, true, now - 900 * day, now - 10 * day, now,
        fgMin * 30 * 60_000L, 0, 0, 100L shl 20, 50L shl 20, 0, false, false, emptyList(), emptyList(), true)

    private fun exit(pkg: String, n: Int) = (1..n).map { Parsers.ExitRecord(pkg, pkg, now - day, Parsers.REASON_LOW_MEMORY, 0, 400, 200_000, 300_000) }

    @Test fun render() {
        val dir = System.getProperty("shots") ?: return
        val apps = listOf(
            app("com.google.android.apps.restore", "Android Switch", system = true), app("com.facebook.appmanager", "Meta App Manager", system = true),
            app("com.bose.bosemusic", "Bose"), app("com.microsoft.teams", "Teams"), app("com.azure.authenticator", "Authenticator"),
            app("com.whatsapp", "WhatsApp", fgMin = 60), app("com.instagram.android", "Instagram", fgMin = 40),
        )
        val deep = DeepData(null, 0L, false, null, null, null, emptyMap(), emptyList(), emptyList(), mapOf("ro.product.first_api_level" to "30"), emptyMap(), null, emptyList())
        val priv = PrivilegedData(emptyList(), null, null, null, null, null, null, emptyList(), emptyMap(), emptyMap(), emptyList(), emptyMap(), null, null, null,
            exits = exit("com.google.android.apps.restore", 18) + exit("com.facebook.appmanager", 15) + exit("com.bose.bosemusic", 16) + exit("com.microsoft.teams", 15) + exit("com.azure.authenticator", 21),
            vmstat = mapOf("allocstall_normal" to 1_700_779L), dexopt = mapOf("com.whatsapp" to "verify", "com.instagram.android" to "verify"), deep = deep)
        val f = Facts(
            timestamp = now, model = "SM-A528B", variant = DeviceCatalog.identify("SM-A528B"), androidRelease = "14", sdk = 34, oneUi = "6.1",
            securityPatch = "2025-10-01", uptimeMs = 23 * day, cores = 8,
            coreFreqs = (0..7).map { CoreFreq(it, 1_000_000, 300_000, 2_400_000, 2_400_000, "walt") },
            totalRam = 5_600_000L * 1024, availRam = 1_300L * (1L shl 20), lowMemThreshold = 200L shl 20, lowMemory = false,
            swapTotalKb = 4_194_300, swapFreeKb = 3_000_000, psi = null, dataTotal = 110 * GB, dataFree = 40 * GB,
            batteryTempC = 31.0, batteryLevel = 72, charging = false, batteryHealthCode = 2, estFullCapacityMah = 3900.0, cycleCount = null,
            thermalStatus = 0, thermalHeadroom = 0.3f, powerSave = false, windowAnim = 1f, transitionAnim = 1f, animatorAnim = 1f,
            alwaysFinishActivities = true, devOptions = true, refreshHz = 120f, maxRefreshHz = 120f, liveWallpaper = null,
            accessibilityServices = emptyList(), defaultLauncher = "com.sec.android.app.launcher", usageAccess = true,
            apps = apps, shizuku = true, privileged = priv,
        )
        val vm = MainViewModel(ApplicationProvider.getApplicationContext())
        val v = VerdictEngine.analyse(f)
        val end = System.currentTimeMillis() + 60_000
        while ((vm.ui.value.facts == null || vm.ui.value.loading) && System.currentTimeMillis() < end) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(50) }
        vm.showForTest(UiState(facts = f, verdict = v))
        var sel by androidx.compose.runtime.mutableStateOf<String?>(null)
        rule.setContent { PerfTheme { androidx.compose.runtime.key(sel) { HomeScreen(f, ShizukuState.READY, vm, sel) } } }
        File(dir).mkdirs()
        for (id in listOf<String?>(null) + v.plan.map { it.id }) {
            rule.runOnUiThread { sel = id }
            rule.waitForIdle()
            val root = rule.activity.window.decorView
            val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            rule.runOnUiThread { root.draw(android.graphics.Canvas(bmp)) }
            File(dir, "home_${id ?: "start"}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
