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
            is OptAction.DisablePackage -> "Disable" to sh
            OptAction.RunBackgroundDexopt -> "Optimise apps" to sh
            OptAction.TrimAllCaches -> "Clear all caches" to sh
            OptAction.RunIdleMaintenance -> "Run storage clean-up" to sh
            is OptAction.SetFreezer -> (if (a.enabled) "Turn on" else "Turn off") to (sh || wss)
            is OptAction.ResetDebugProp -> "Switch it off" to sh
            is OptAction.RestrictBackground -> "Restrict" to sh
        }
    }

    /** null = no confirmation needed (navigation / opening settings). Plain words: what happens, what you lose, how to undo. */
    fun confirm(a: OptAction): Pair<String, String>? = when (a) {
        is OptAction.Open, is OptAction.Navigate -> null
        is OptAction.SetGlobalSetting -> "${a.label}?" to "Changes the system setting “${a.key}” to “${a.value}”.\n\nTo undo: ⋮ ▸ Undo changes."
        is OptAction.DisablePackage -> "${a.label}?" to "The app is switched off and disappears from your apps list. It is not deleted.\n\nWhat changes for you: ${KnownPackages.byPackage(a.pkg)?.sideEffects ?: "its feature stops working."}\n\nThis is the same as Settings ▸ Apps ▸ (the app) ▸ Disable.\nTo undo: ⋮ ▸ Undo changes, or Settings ▸ Apps ▸ (the app) ▸ Enable."
        OptAction.RunBackgroundDexopt -> "Optimise apps now?" to "Starts the optimisation Android normally does by itself while charging overnight.\n\nTakes 5–30 minutes. You can keep using the phone; it may get warm. Keep it plugged in.\n\nNothing is deleted. There is nothing to undo."
        OptAction.TrimAllCaches -> "Clear all app caches?" to "Deletes temporary files of all apps. Your data, photos and logins stay. Apps rebuild these files as needed."
        OptAction.RunIdleMaintenance -> "Run storage clean-up now?" to "Starts the storage clean-up Android normally does by itself while charging overnight (it tells the storage chip which space is free and tidies up the file system).\n\nKeep the phone plugged in, turn the screen off and leave it for 15 minutes.\n\nNothing is deleted. There is nothing to undo."
        is OptAction.SetFreezer -> "Turn ${if (a.enabled) "on" else "off"} the app freezer?" to "Apps you are not using get frozen so they use no processor until you open them again. Takes effect after a restart.\n\nThis is the same as Developer options ▸ Suspend execution for cached apps.\nIf a widget stops updating, undo it: ⋮ ▸ Undo changes."
        is OptAction.RestrictBackground -> "Restrict ${a.name}?" to "${a.name} will only run while you have it open. It stops starting itself in the background.\n\nWhat changes for you: its notifications may arrive late or only when you open it.\n\nThis is the same as Settings ▸ Apps ▸ ${a.name} ▸ Battery ▸ Restricted.\nTo undo: ⋮ ▸ Undo changes, or set it back to Optimised there."
        is OptAction.ResetDebugProp -> "Switch it off?" to "Puts this developer setting back to Android's normal value.\n\nTo undo: ⋮ ▸ Undo changes."
    }
}
