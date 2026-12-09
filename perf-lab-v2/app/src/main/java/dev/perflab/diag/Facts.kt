package dev.perflab.diag

/** Typed facts consumed by the optimisation engine. Null = not measurable on this device/permission level. */
data class CoreFreq(val cpu: Int, val curKhz: Long?, val minKhz: Long?, val maxKhz: Long?, val scalingMaxKhz: Long?, val governor: String?)

data class AppRow(
    val pkg: String,
    val label: String,
    val system: Boolean,
    val updatedSystem: Boolean,
    val enabled: Boolean,
    val installedAt: Long,
    val updatedAt: Long,
    val lastUsed: Long?,            // UsageStats, null without Usage Access
    val foregroundMs30d: Long?,
    val fgsMs30d: Long?,            // foreground-service time: the most reliable "runs in background" signal apps can see
    val fgsStarts7d: Int?,
    val appBytes: Long?,
    val dataBytes: Long?,
    val cacheBytes: Long?,
    val batteryOptExempt: Boolean,
    val startsAtBoot: Boolean,
    val grantedDangerous: List<String>,
    val roles: List<String>,
    val hasLauncherIcon: Boolean,
    val standbyBucket: Int? = null,  // Shizuku only
    val residentPssKb: Long? = null, // Shizuku only (dumpsys meminfo)
    val cpuPercent: Double? = null,  // Shizuku only (dumpsys cpuinfo)
) {
    val totalBytes: Long? get() = if (appBytes == null) null else appBytes + (dataBytes ?: 0) + (cacheBytes ?: 0)
}

data class PrivilegedData(
    val topMemory: List<Parsers.ProcMem>,
    val memSummary: Parsers.MeminfoSummary?,
    val cpu: Parsers.CpuInfo?,
    val thermal: Parsers.ThermalDump?,
    val launcherGfx: Parsers.GfxStats?,
    val diskLatencyMs: Int?,
    val swapsRaw: String?,
    val memoryProps: List<String>,
    val samsungBattery: Map<String, String>,
    val buckets: Map<String, Int>,
    val coreFreqs: List<CoreFreq>,
    val ufsHealth: Map<String, String>,
    val refreshRateMode: String?,
    val adaptiveBattery: String?,
    val notificationListeners: String?,
    // memory / stability (A23 focus)
    val exits: List<Parsers.ExitRecord> = emptyList(),
    val vmstat: Map<String, Long> = emptyMap(),
    val dexopt: Map<String, String> = emptyMap(),
    val lmkProps: List<String> = emptyList(),
    val psiShell: Parsers.Psi? = null,
    // v2 deep data
    val deep: DeepData? = null,
)

data class Facts(
    val timestamp: Long,
    // device
    val model: String,
    val variant: VariantInfo?,
    val androidRelease: String,
    val sdk: Int,
    val oneUi: String?,
    val securityPatch: String,
    val uptimeMs: Long,
    // cpu
    val cores: Int,
    val coreFreqs: List<CoreFreq>,
    // memory
    val totalRam: Long,
    val availRam: Long,
    val lowMemThreshold: Long,
    val lowMemory: Boolean,
    val swapTotalKb: Long?,
    val swapFreeKb: Long?,
    val psi: Parsers.Psi?,
    // storage
    val dataTotal: Long,
    val dataFree: Long,
    // battery & thermal
    val batteryTempC: Double?,
    val batteryLevel: Int?,
    val charging: Boolean,
    val batteryHealthCode: Int?,
    val estFullCapacityMah: Double?,
    val cycleCount: Int?,
    val thermalStatus: Int?,
    val thermalHeadroom: Float?,
    // configuration
    val powerSave: Boolean,
    val windowAnim: Float?,
    val transitionAnim: Float?,
    val animatorAnim: Float?,
    val alwaysFinishActivities: Boolean,
    val devOptions: Boolean,
    val refreshHz: Float,
    val maxRefreshHz: Float,
    val liveWallpaper: String?,
    val accessibilityServices: List<String>,
    val defaultLauncher: String?,
    // apps
    val usageAccess: Boolean,
    val apps: List<AppRow>,
    // privileged
    val shizuku: Boolean,
    val privileged: PrivilegedData?,
    val lmkReportSupported: Boolean = true,
    val lowRamDevice: Boolean = false,
) {
    /** PSI from the app itself or, if blocked, from the shell. */
    val memoryPsi: Parsers.Psi? get() = psi ?: privileged?.psiShell
}
