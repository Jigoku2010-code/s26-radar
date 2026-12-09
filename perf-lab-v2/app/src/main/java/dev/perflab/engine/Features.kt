package dev.perflab.engine

/**
 * Maps packages to the user-visible feature they implement, so background-activity numbers can be
 * turned into "turn off THIS feature, here". Paths are One UI 6 wording and can differ slightly by
 * region; every step also has an App info fallback. Only features whose loss is harmless or clearly
 * explained are marked [offIsSafe]. Security features are never suggested for removal.
 */
data class Feature(
    val name: String,
    val what: String,
    val howToTurnOff: String,
    val sideEffects: String,
    val offIsSafe: Boolean = true,
    val keep: Boolean = false,
)

object Features {
    private val map: Map<String, Feature> = mapOf(
        // ---- Samsung
        "com.samsung.android.rubin.app" to Feature("Customization Service", "Samsung's on-device profiling of your app usage, location patterns and typing for personalised suggestions.",
            "Settings ▸ Privacy ▸ Customization Service ▸ off (and remove its Usage data access in Settings ▸ Security and privacy ▸ More privacy settings ▸ Usage data access).",
            "Fewer personalised suggestions in Samsung apps."),
        "com.samsung.android.smartsuggestions" to Feature("Smart suggestions", "Predicts apps/actions for the suggestion widget and edge panel.",
            "Settings ▸ Advanced features ▸ Smart suggestions ▸ off; remove the Smart suggestions widget.", "No suggested-apps row."),
        "com.samsung.android.bixby.agent" to Feature("Bixby Voice", "Voice assistant service, including wake-word listening.",
            "Open Bixby ▸ Settings ▸ Voice wake-up ▸ off. Side key ▸ Settings ▸ Advanced features ▸ Side button ▸ Press and hold: Power off menu.", "Bixby no longer answers \"Hi Bixby\"."),
        "com.samsung.android.bixby.wakeup" to Feature("Bixby voice wake-up", "Always-on hotword detection.", "Bixby ▸ Settings ▸ Voice wake-up ▸ off.", "No hands-free Bixby."),
        "com.samsung.android.visionintelligence" to Feature("Bixby Vision", "Camera/Gallery object recognition.", "Camera ▸ More ▸ remove Bixby Vision; App info ▸ Disable if offered.", "No Bixby Vision lens."),
        "com.samsung.android.app.routines" to Feature("Modes and Routines", "Evaluates routine conditions (location, Wi-Fi, time) in the background.",
            "Settings ▸ Modes and Routines ▸ delete routines you do not use (each condition is a background trigger).", "Deleted routines stop.", offIsSafe = true),
        "com.samsung.android.mdecservice" to Feature("Call & text on other devices", "Keeps a link to your Samsung tablets/PCs for calls and SMS.",
            "Settings ▸ Connected devices ▸ Call & text on other devices ▸ off.", "Calls/texts no longer ring on your other Samsung devices."),
        "com.samsung.android.mdx.quickboard" to Feature("Media output / Quick board", "Media output panel service.", "Not user-switchable; normally idle.", "—", offIsSafe = false, keep = true),
        "com.samsung.android.easysetup" to Feature("Nearby device scanning", "Scans Bluetooth/Wi-Fi for Galaxy Buds, watches and TVs to show pop-ups.",
            "Settings ▸ Connected devices ▸ Nearby device scanning ▸ off.", "No automatic pairing pop-ups; you can still pair manually."),
        "com.samsung.android.beaconmanager" to Feature("Beacon manager", "Bluetooth beacon scanning for Samsung connected-device features.",
            "Settings ▸ Connected devices ▸ Nearby device scanning ▸ off (it shares the toggle).", "As above."),
        "com.samsung.android.app.sharelive" to Feature("Quick Share", "Samsung/Google file sharing; visibility scanning when set to 'Everyone'.",
            "Quick settings ▸ Quick Share ▸ set 'Contacts only' or off when not sharing.", "You must enable it to receive files."),
        "com.samsung.android.allshare.service.fileshare" to Feature("Wi-Fi Direct file share", "Legacy share service.", "Normally idle.", "—", offIsSafe = false, keep = true),
        "com.samsung.android.scloud" to Feature("Samsung Cloud sync", "Syncs Samsung Notes, Calendar, Contacts, Gallery to Samsung Cloud.",
            "Settings ▸ Accounts and backup ▸ Samsung Cloud ▸ turn off sync for items you back up elsewhere (e.g. Google).", "Those items no longer sync to Samsung Cloud."),
        "com.samsung.android.app.galaxyfinder" to Feature("Finder search indexing", "Indexes apps, settings and content for the search bar.",
            "Apps ▸ Home screen search (Finder) ▸ Settings ▸ 'Select apps to search' ▸ untick apps you never search.", "Search finds fewer items."),
        "com.samsung.android.app.spage" to Feature("Samsung Free / Samsung Daily", "News/media page left of the home screen, refreshes in the background.",
            "Long-press the home screen ▸ swipe right ▸ toggle off Samsung Free.", "No left-most feed page."),
        "com.sec.android.diagmonagent" to Feature("Diagnostic data (DiagMonAgent)", "Collects and uploads diagnostic logs to Samsung.",
            "Settings ▸ Security and privacy ▸ More privacy settings ▸ Send diagnostic data ▸ off; Samsung account ▸ Privacy ▸ also turn off 'Customization'.", "Samsung receives no diagnostics."),
        "com.samsung.android.dqagent" to Feature("Device quality agent", "Samsung device-quality telemetry.", "Same toggle: Send diagnostic data ▸ off.", "—"),
        "com.samsung.android.ipsgeofence" to Feature("Samsung geofence", "Location triggers for Samsung features (Routines, reminders).", "Settings ▸ Location ▸ App permissions: deny for Samsung apps you do not use; delete location-based routines.", "Location-based routines stop."),
        "com.samsung.android.location" to Feature("Samsung location services", "Samsung's location SDK used by Samsung apps.", "Settings ▸ Location ▸ Location services ▸ review Samsung entries.", "—", offIsSafe = false),
        "com.samsung.android.app.aodservice" to Feature("Always On Display", "Keeps a low-power display mode running.", "Settings ▸ Lock screen and AOD ▸ Always On Display ▸ 'Tap to show' or off.", "Clock not shown while the screen is off. Mostly battery, not speed."),
        "com.samsung.android.game.gos" to Feature("Game Optimizing Service", "Per-game performance/thermal management.", "Do not disable: it is also a thermal safeguard.", "—", offIsSafe = false, keep = true),
        "com.samsung.android.game.gamehome" to Feature("Game Launcher", "Game library, scans installed games.", "Game Launcher ▸ menu ▸ Settings ▸ remove 'Add Game Launcher to Apps screen' if unused.", "No Game Launcher."),
        "com.samsung.android.forest" to Feature("Digital Wellbeing", "Screen-time tracking.", "Settings ▸ Digital Wellbeing ▸ menu ▸ turn off usage tracking if unused.", "No screen-time stats."),
        "com.samsung.android.app.tips" to Feature("Tips", "Samsung tips notifications.", "App info ▸ Disable (offered on most firmware).", "No tips."),
        "com.sec.android.app.samsungapps" to Feature("Galaxy Store auto-update", "Background update downloads and installs.", "Galaxy Store ▸ Menu ▸ Settings ▸ Auto update apps ▸ Using Wi-Fi only (or Never and update manually).", "Apps update when you choose."),
        "com.samsung.android.lool" to Feature("Device care", "Samsung battery/memory management.", "Keep it. Turn off 'Auto optimisation ▸ Close background apps' if apps you use keep restarting.", "—", offIsSafe = false, keep = true),
        "com.samsung.android.fmm" to Feature("Find My Mobile", "Theft protection/offline finding.", "Keep on (security).", "—", offIsSafe = false, keep = true),
        "com.samsung.android.honeyboard" to Feature("Samsung Keyboard", "Keyboard incl. predictive text learning.", "Keyboard ▸ Settings ▸ turn off features you do not use (e.g. Text recognition, Suggest stickers).", "—", offIsSafe = false, keep = true),
        "com.samsung.android.smartmirroring" to Feature("Smart View", "Screen casting discovery.", "Only active while casting.", "—", offIsSafe = false, keep = true),
        "com.samsung.android.kidsinstaller" to Feature("Samsung Kids", "Kids mode installer.", "App info ▸ Disable if offered.", "No Kids mode."),
        "com.samsung.android.svoiceime" to Feature("Samsung voice input", "Voice typing engine.", "Keyboard ▸ Settings ▸ Voice input ▸ choose Google or off.", "—"),
        // ---- Google
        "com.google.android.gms" to Feature("Google Play services", "Accounts, sync, location, push, Find My Device, backups. Shared by many apps.",
            "Do not disable. Reduce its work: Settings ▸ Accounts ▸ Google ▸ Sync account ▸ turn off data types you do not need; Location ▸ Google Location Accuracy off if you rarely use maps.", "—", offIsSafe = false, keep = true),
        "com.google.android.googlequicksearchbox" to Feature("Google app (Discover, Hey Google)", "Discover feed refresh, 'Hey Google' hotword, search indexing.",
            "Google app ▸ profile ▸ Settings ▸ Google Assistant ▸ Hey Google & Voice Match ▸ off; Settings ▸ General ▸ Discover ▸ off.", "No hands-free Assistant, no feed."),
        "com.google.android.apps.photos" to Feature("Google Photos backup", "Uploads and processes photos.", "Photos ▸ profile ▸ Photos settings ▸ Backup ▸ 'Back up while charging only' (if offered) or Wi-Fi only.", "Backups wait for charging/Wi-Fi."),
        "com.google.android.as" to Feature("Android System Intelligence", "On-device ML: Live Caption, smart text selection, app suggestions.", "Settings ▸ Apps ▸ Android System Intelligence ▸ features; or turn off Live Caption.", "Fewer smart features.", offIsSafe = false),
        "com.google.android.apps.turbo" to Feature("Device Health Services", "Powers Adaptive Battery predictions.", "Keep: it reduces background work of other apps.", "—", offIsSafe = false, keep = true),
        "com.android.vending" to Feature("Play Store auto-update", "Downloads and compiles app updates (an update installed without a cloud profile runs uncompiled until the phone is idle on charge – AOSP ART docs).",
            "Play Store ▸ profile ▸ Settings ▸ Network preferences ▸ Auto-update apps ▸ 'Over Wi-Fi only' and, if apps feel slow after updates, 'Don't auto-update' + update weekly while charging.", "Updates arrive when you choose."),
        "com.google.android.gm" to Feature("Gmail sync", "Mail sync and push.", "Gmail ▸ Settings ▸ account ▸ Days of mail to sync ▸ lower; turn off sync for unused accounts.", "Older mail fetched on demand."),
        "com.google.android.youtube" to Feature("YouTube", "Background downloads, notifications.", "YouTube ▸ Settings ▸ Background & downloads ▸ off; reduce notifications.", "—"),
        "com.google.android.apps.maps" to Feature("Google Maps", "Location history/Timeline, commute updates.", "Maps ▸ profile ▸ Your Timeline off; Settings ▸ Notifications ▸ off for commute.", "No Timeline."),
        // ---- third-party heavy hitters (well documented background behaviour)
        "com.facebook.katana" to Feature("Facebook", "Heavy app with persistent background services and frequent wake-ups.", "Uninstall and use the website (m.facebook.com) as a home-screen shortcut, or Device care ▸ Background usage limits ▸ Deep sleeping.", "Notifications only when you open it (Deep sleeping) or via the browser."),
        "com.facebook.orca" to Feature("Messenger", "Persistent connection for chat heads and calls.", "Messenger ▸ Settings ▸ Chat heads off; or use the website.", "—"),
        "com.facebook.appmanager" to Feature("Facebook App Manager", "Preinstalled updater for Facebook apps.", "App info ▸ Disable (offered).", "Facebook apps update via Play Store instead."),
        "com.facebook.services" to Feature("Facebook Services", "Preinstalled Facebook background service.", "App info ▸ Disable (offered).", "—"),
        "com.facebook.system" to Feature("Facebook App Installer", "Preinstalled installer.", "App info ▸ Disable (offered).", "—"),
        "com.instagram.android" to Feature("Instagram", "Media prefetching in the background.", "Instagram ▸ Settings ▸ Data usage ▸ Use less data; Device care ▸ Background usage limits ▸ Sleeping apps.", "Feeds load when you open it."),
        "com.zhiliaoapp.musically" to Feature("TikTok", "Aggressive video prefetching and background services.", "Device care ▸ Background usage limits ▸ Deep sleeping (notifications only when opened).", "—"),
        "com.snapchat.android" to Feature("Snapchat", "Background location (Snap Map) and prefetch.", "Snapchat ▸ Settings ▸ See My Location ▸ Ghost Mode; deny 'Allow all the time' location.", "—"),
        "com.amazon.mShop.android.shopping" to Feature("Amazon Shopping", "Background notifications/ads tracking.", "Deep sleeping, or use the website.", "—"),
        "com.microsoft.appmanager" to Feature("Link to Windows", "Keeps a connection to your PC.", "Settings ▸ Connected devices ▸ Link to Windows ▸ off when not used.", "Phone not visible on your PC."),
    )

    fun of(pkg: String): Feature? = map[pkg] ?: extra[pkg]

    private val extra: Map<String, Feature> = mapOf(
        "com.google.android.apps.restore" to Feature("Android Switch", "Google's tool to copy data from an old phone. Not needed once the phone is set up.", "App info ▸ Disable.", "You cannot transfer data with it until you enable it again."),
        "com.samsung.android.smartswitchassistant" to Feature("Smart Switch agent", "Samsung's phone-to-phone transfer helper.", "App info ▸ Disable (if offered).", "No Smart Switch transfer until re-enabled."),
        "com.bose.bosemusic" to Feature("Bose Music", "Companion app for Bose headphones/speakers; keeps a background connection.", "App info ▸ Battery ▸ Restricted if you rarely use Bose devices.", "No automatic product features/updates while restricted; audio over Bluetooth still works.", offIsSafe = false),
        "com.microsoft.teams" to Feature("Microsoft Teams", "Chat/call push and sync.", "App info ▸ Battery ▸ Restricted if you do not need instant Teams notifications.", "Teams messages arrive when you open it.", offIsSafe = false),
    )

    private val keepPkgs = Regex("cellbroadcast|emergency|authenticator|azure\\.authenticator|\\.fmm|knox|securitylogagent|\\.lool|ims|telephony|phone", RegexOption.IGNORE_CASE)

    /** Never suggest restricting these: alerts, 2-factor login, security and the phone itself. */
    fun mustKeep(pkg: String) = keepPkgs.containsMatchIn(pkg)

    private val sharedUids = mapOf(
        0 to "Kernel / root daemons", 1000 to "Android system (system_server and core services)", 1001 to "Phone / radio",
        1002 to "Bluetooth", 1010 to "Wi-Fi", 1013 to "Media server", 1041 to "Audio server", 1047 to "Camera server", 2000 to "Shell (ADB / Shizuku)",
        1027 to "NFC", 1068 to "Secure element", 1073 to "Network stack",
    )

    /** Human name for a batterystats uid. */
    fun uidName(uid: Int, pkgs: List<String>, label: (String) -> String?): String {
        sharedUids[uid % 100_000]?.let { return it }
        val first = pkgs.firstOrNull() ?: return "uid $uid"
        val name = of(first)?.name ?: label(first) ?: first
        return if (pkgs.size > 1) "$name (+${pkgs.size - 1} shared)" else name
    }
}
