package dev.perflab.engine

/**
 * Hand-reviewed Samsung/partner packages. A package is only offered for disabling when
 *  (1) its purpose is documented and its loss affects nothing outside its own feature, and
 *  (2) this device shows it actually costs resources (resident memory, foreground-service time
 *      or a boot receiver) while you do not use it.
 * Everything not listed here – including anything telephony, security, update or account related –
 * can never be disabled by this app. Disabling uses `pm disable-user`, reversed by `pm enable`,
 * and a factory reset also restores it.
 */
data class KnownPackage(
    val pkg: String,
    val name: String,
    val purpose: String,
    val disableAllowed: Boolean,
    val sideEffects: String,
)

object KnownPackages {
    val all = listOf(
        KnownPackage("com.google.android.apps.restore", "Android Switch", "Google's tool to copy data from an old phone during setup.", true,
            "You cannot copy data from another phone with it until you enable it again (App info ▸ Enable)."),
        KnownPackage("com.facebook.appmanager", "Facebook App Manager", "Partner updater for preinstalled Facebook apps.", true,
            "Preinstalled Facebook apps are no longer updated outside the Play Store. Facebook from Play keeps working."),
        KnownPackage("com.facebook.services", "Facebook Services", "Partner background service for preinstalled Facebook apps.", true,
            "None for the Play Store Facebook app; some preinstalled integrations stop."),
        KnownPackage("com.facebook.system", "Facebook App Installer", "Installs/updates Facebook apps from the partner channel.", true,
            "Facebook can still be installed from the Play Store."),
        KnownPackage("com.samsung.android.app.spage", "Samsung Free / Samsung Daily", "Content feed panel left of the home screen.", true,
            "The left home-screen panel stops working (it can also be switched off in Home screen settings)."),
        KnownPackage("com.samsung.android.app.tips", "Tips", "Samsung tips notifications.", true, "No more Samsung tips."),
        KnownPackage("com.samsung.android.bixby.agent", "Bixby Voice", "Bixby voice assistant.", true,
            "Bixby voice stops; set the side key to power-off menu or camera first. Bixby Routines is a separate app and keeps working."),
        KnownPackage("com.samsung.android.bixby.wakeup", "Bixby voice wake-up", "Listens for \"Hi Bixby\".", true, "\"Hi Bixby\" wake word stops."),
        KnownPackage("com.samsung.android.visionintelligence", "Bixby Vision", "Image recognition inside Camera/Gallery.", true,
            "Bixby Vision button in Camera and Gallery disappears."),
        KnownPackage("com.samsung.android.ardrawing", "AR Doodle", "AR drawing camera effect.", true, "AR Doodle unavailable."),
        KnownPackage("com.samsung.android.aremoji", "AR Emoji", "AR Emoji camera and stickers.", true, "AR Emoji mode and stickers unavailable."),
        KnownPackage("com.samsung.android.arzone", "AR Zone", "Launcher for AR features.", true, "AR Zone unavailable."),
        KnownPackage("com.microsoft.skydrive", "OneDrive (preinstalled)", "Microsoft cloud storage, Gallery sync partner.", true,
            "Gallery ↔ OneDrive sync stops. Do not disable if you use OneDrive backups."),
        KnownPackage("com.samsung.android.game.gamehome", "Game Launcher", "Game library and Game Booster entry point.", true,
            "Game Launcher and Game Booster panel unavailable. Games still run."),
        KnownPackage("com.samsung.android.service.peoplestripe", "People edge", "Contacts Edge panel.", true, "People edge panel unavailable."),
        KnownPackage("com.samsung.android.app.watchmanagerstub", "Galaxy Wearable stub", "Offers to install Galaxy Wearable.", true,
            "No prompt to install Wearable; install it from Galaxy Store if you buy a watch."),
        KnownPackage("com.samsung.android.kidsinstaller", "Samsung Kids installer", "Installs Samsung Kids mode.", true, "Samsung Kids unavailable."),
        // Never disabled – listed so the app can explain them when they show up as busy.
        KnownPackage("com.samsung.android.game.gos", "Game Optimizing Service (GOS)", "Samsung's per-game CPU/GPU/thermal manager.", false,
            "Kept: it is the thermal safeguard for games. Use Game Booster ▸ Game performance instead of removing it."),
        KnownPackage("com.samsung.android.lool", "Device care", "Battery, memory, storage manager.", false, "Core Samsung component."),
        KnownPackage("com.samsung.android.sm.devicesecurity", "Device protection", "Security scanning.", false, "Security feature – never disabled."),
        KnownPackage("com.sec.android.app.launcher", "One UI Home", "Default launcher.", false, "Core UI."),
        KnownPackage("com.samsung.android.mobileservice", "Samsung Experience Service", "Samsung account features.", false, "Needed by Samsung account."),
        KnownPackage("com.samsung.android.scloud", "Samsung Cloud", "Backup and sync.", false, "Needed for backups."),
        KnownPackage("com.wssyncmldm", "Software update", "System updates.", false, "Needed for updates."),
    )

    private val map = all.associateBy { it.pkg }
    fun byPackage(pkg: String) = map[pkg]

    /** Name patterns of "cleaner/booster/task killer" apps, which force cold starts and usually cost more than they save. */
    val boosterPatterns = listOf("cleaner", "booster", "taskkiller", "task.killer", "ramboost", "speedbooster", "junk", "cpucooler", "batterysaver", "phonecleaner")
}
