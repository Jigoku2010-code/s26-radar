package dev.perflab.model

/** How a value was obtained. Shown next to every number so measurements are never confused with estimates. */
enum class Kind(val label: String) {
    MEASURED("measured"),
    REPORTED("reported by OS"),
    ESTIMATED("estimate"),
    UNAVAILABLE("not accessible"),
}

data class Metric(
    val label: String,
    val value: String,
    val kind: Kind = Kind.REPORTED,
    val note: String? = null,
)

data class Section(val id: String, val title: String, val metrics: List<Metric>)

enum class Severity(val label: String, val rank: Int) {
    CRITICAL("Critical", 0),
    HIGH("High priority", 1),
    MODERATE("Moderate", 2),
    LOW("Low priority", 3),
    INFO("Informational", 4),
}

/** What kind of improvement a change gives. Perceived responsiveness and compute performance are kept apart. */
enum class BenefitType(val label: String) {
    MEASURABLE("Measurable performance"),
    PERCEIVED("Perceived responsiveness only"),
    STORAGE("Storage headroom"),
    STABILITY("Stability / sustained performance"),
    BATTERY("Battery / thermal"),
    DIAGNOSTIC("Better diagnosis"),
}

enum class Requirement(val label: String) {
    NONE("No special access"),
    USAGE_ACCESS("Usage Access"),
    SHIZUKU("Shizuku (ADB-level)"),
    MANUAL("Manual (you change it in Settings)"),
}

enum class Category(val label: String) {
    AUTOMATIC("Safe automatic"),
    GUIDED("Guided"),
    ADVANCED("Advanced (Shizuku/ADB)"),
    SYSTEM("System packages"),
    INTERFACE("Animation & interface"),
}

/** A settings screen the app can open directly. [fallbackAction] is used if the first one does not resolve. */
data class SettingsTarget(
    val label: String,
    val action: String? = null,
    val packageUri: String? = null,
    val launchPackage: String? = null,
    val fallbackAction: String? = "android.settings.SETTINGS",
)

sealed class OptAction {
    data class Open(val target: SettingsTarget) : OptAction()
    data class SetGlobalSetting(val key: String, val value: String, val label: String) : OptAction()
    data class DisablePackage(val pkg: String, val label: String) : OptAction()
    data object RunBackgroundDexopt : OptAction()
    data object TrimAllCaches : OptAction()
    data class Navigate(val tab: Int, val label: String) : OptAction()
    /** vold idle maintenance: TRIM + f2fs garbage collection (`sm idle-maint run`). */
    data object RunIdleMaintenance : OptAction()
    /** Developer option "Suspend execution for cached apps" (global cached_apps_freezer). Needs a restart. */
    data class SetFreezer(val enabled: Boolean) : OptAction()
    /** Same as Settings ▸ Apps ▸ (app) ▸ Battery ▸ Restricted: AOSP background restriction (app-op RUN_ANY_IN_BACKGROUND). */
    data class RestrictBackground(val pkg: String, val name: String) : OptAction()
    /** Resets an allow-listed debug.* system property to its default. */
    data class ResetDebugProp(val key: String) : OptAction()
}

data class Recommendation(
    val id: String,
    val title: String,
    val severity: Severity,
    val category: Category,
    val problem: String,
    val evidence: List<String>,
    val change: String,
    val benefit: String,
    val benefitType: BenefitType,
    val risks: String,
    val reversible: String,
    val steps: List<String>,
    val requirement: Requirement,
    val actions: List<OptAction> = emptyList(),
    val confidence: String = "Evidence measured on this device",
)
