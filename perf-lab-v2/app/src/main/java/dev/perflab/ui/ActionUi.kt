package dev.perflab.ui

import dev.perflab.engine.KnownPackages
import dev.perflab.model.OptAction
import dev.perflab.privileged.ShizukuState

/** Shared button labels and confirmation texts for every action the app can perform. */
object ActionUi {
    fun button(a: OptAction, shizuku: ShizukuState, wss: Boolean): Pair<String, Boolean> {
        val sh = shizuku == ShizukuState.READY
        return when (a) {
            is OptAction.Open -> a.target.label to true
            is OptAction.Navigate -> a.label to true
            is OptAction.SetGlobalSetting -> "Apply: ${a.label}" to (sh || wss)
            is OptAction.DisablePackage -> a.label to sh
            OptAction.RunBackgroundDexopt -> "Compile apps now" to sh
            OptAction.TrimAllCaches -> "Clear all caches" to sh
            OptAction.RunIdleMaintenance -> "Run storage maintenance now" to sh
            is OptAction.SetFreezer -> (if (a.enabled) "Turn freezer on" else "Turn freezer off") to (sh || wss)
            is OptAction.ResetDebugProp -> "Reset ${a.key}" to sh
        }
    }

    /** null = no confirmation needed (navigation / opening settings). */
    fun confirm(a: OptAction): Pair<String, String>? = when (a) {
        is OptAction.Open, is OptAction.Navigate -> null
        is OptAction.SetGlobalSetting -> a.label to "Writes global setting `${a.key}` = ${a.value}. The current value is saved first; roll back any time from Reports ▸ Change log."
        is OptAction.DisablePackage -> a.label to "Runs `pm disable-user --user 0 ${a.pkg}`.\n\nSide effect: ${KnownPackages.byPackage(a.pkg)?.sideEffects}\n\nRollback: `pm enable --user 0 ${a.pkg}` (one tap in the change log)."
        OptAction.RunBackgroundDexopt -> "Compile apps now?" to "Runs `pm bg-dexopt-job`, the job Android normally runs when idle and charging. 5–30 minutes, the phone gets warm; keep it plugged in. Not reversible, but it only does what Android would do anyway."
        OptAction.TrimAllCaches -> "Clear all app caches?" to "Runs `pm trim-caches`. Only caches are removed. Not reversible; caches regenerate."
        OptAction.RunIdleMaintenance -> "Run storage maintenance?" to "Runs `sm idle-maint run`: Android's own nightly job that sends TRIM to the flash chip and garbage-collects the f2fs file system. It runs in the background for up to ~10 minutes; keep the phone plugged in with the screen off. Nothing is deleted. Not reversible, but it only does what Android would do at night."
        is OptAction.SetFreezer -> "Cached-app freezer ${if (a.enabled) "on" else "off"}?" to "Sets Developer options ▸ Suspend execution for cached apps = ${if (a.enabled) "Enabled" else "Disabled"} (global cached_apps_freezer). Takes effect after a restart. The old value is saved; roll back from Reports ▸ Change log. If an app misbehaves (e.g. a widget stops updating), roll back."
        is OptAction.ResetDebugProp -> "Reset ${a.key}?" to "Runs `setprop ${a.key} \"\"` (back to Android's default). The current value is saved; roll back from the change log. Some values also reset on restart."
    }
}
