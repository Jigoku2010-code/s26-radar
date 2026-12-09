package dev.perflab.data

import android.content.Context
import android.provider.Settings
import dev.perflab.engine.KnownPackages
import dev.perflab.privileged.Privileged
import java.util.UUID

/**
 * Applies and rolls back system changes. Rules enforced here (not only in the UI):
 *  - each change is written to the change log *before* it runs;
 *  - only allow-listed global settings and allow-listed packages can be touched;
 *  - nothing is ever deleted except regenerable caches, and only on explicit request.
 */
class Actions(private val ctx: Context, private val store: Store) {

    private val allowedGlobalKeys = setOf(
        Settings.Global.WINDOW_ANIMATION_SCALE,
        Settings.Global.TRANSITION_ANIMATION_SCALE,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        "cached_apps_freezer",
    )

    /** debug.* properties that "speed-up" guides switch on and people forget. Default = empty value. */
    val allowedDebugProps = setOf(
        "debug.egl.force_msaa", "debug.hwui.profile", "debug.hwui.overdraw", "debug.hwui.show_dirty_regions", "debug.layout",
    )

    private suspend fun runSettingsCommand(cmd: String): Pair<Boolean, String> {
        // "settings put global <key> <value>" or "settings delete global <key>"
        val parts = cmd.split(' ')
        if (Privileged.hasWriteSecureSettings(ctx) && parts.size >= 4 && parts[0] == "settings" && parts[2] == "global") {
            return try {
                val ok = when (parts[1]) {
                    "put" -> Settings.Global.putString(ctx.contentResolver, parts[3], parts.getOrNull(4))
                    "delete" -> Settings.Global.putString(ctx.contentResolver, parts[3], null)
                    else -> false
                }
                ok to "via WRITE_SECURE_SETTINGS"
            } catch (t: Throwable) { false to (t.message ?: "error") }
        }
        val r = Privileged.exec(ctx, cmd) ?: return false to "Shizuku not available and WRITE_SECURE_SETTINGS not granted"
        return r.ok to r.out
    }

    suspend fun setGlobal(key: String, value: String, title: String): ChangeEntry {
        require(key in allowedGlobalKeys) { "Setting $key is not on the allow-list" }
        val old = Settings.Global.getString(ctx.contentResolver, key)
        val apply = "settings put global $key $value"
        val rollback = if (old == null) "settings delete global $key" else "settings put global $key $old"
        var entry = ChangeEntry(UUID.randomUUID().toString(), System.currentTimeMillis(), title, "global/$key", old ?: "(default)", value, apply, rollback, "pending")
        store.upsertChange(entry)
        val (ok, out) = runSettingsCommand(apply)
        entry = entry.copy(status = if (ok) "applied" else "failed", output = out.take(500))
        store.upsertChange(entry)
        return entry
    }

    suspend fun disablePackage(pkg: String, title: String): ChangeEntry {
        val known = KnownPackages.byPackage(pkg)
        require(known != null && known.disableAllowed) { "$pkg is not on the reviewed allow-list" }
        val apply = "pm disable-user --user 0 $pkg"
        var entry = ChangeEntry(UUID.randomUUID().toString(), System.currentTimeMillis(), title, "package/$pkg", "enabled", "disabled-user", apply, "pm enable --user 0 $pkg", "pending")
        store.upsertChange(entry)
        val r = Privileged.exec(ctx, apply)
        entry = entry.copy(status = if (r?.ok == true && r.out.contains("disabled")) "applied" else "failed", output = r?.out?.take(500) ?: "Shizuku not available")
        store.upsertChange(entry)
        return entry
    }

    suspend fun runOneShot(title: String, cmd: String, timeoutSec: Long): ChangeEntry {
        var entry = ChangeEntry(UUID.randomUUID().toString(), System.currentTimeMillis(), title, "system", null, null, cmd, null, "pending")
        store.upsertChange(entry)
        val r = Privileged.exec(ctx, cmd, timeoutSec)
        entry = entry.copy(status = if (r?.ok == true) "applied" else "failed", output = r?.out?.takeLast(800) ?: "Shizuku not available")
        store.upsertChange(entry)
        return entry
    }

    /** vold idle maintenance: TRIM + f2fs GC, the job Android runs at night when idle and charging. Harmless, not reversible. */
    /**
     * Battery "Restricted" for one app: the app-op Android's own Battery page sets (RUN_ANY_IN_BACKGROUND = ignore).
     * Jobs, alarms and background services stop while you are not using the app. Rollback sets it back to allow.
     */
    suspend fun restrictBackground(pkg: String, name: String): ChangeEntry {
        require(!dev.perflab.engine.Features.mustKeep(pkg) && dev.perflab.engine.Features.of(pkg)?.keep != true) { "$pkg must not be restricted" }
        require(Regex("^[a-zA-Z][a-zA-Z0-9_.]+$").matches(pkg)) { "bad package name" }
        val apply = "cmd appops set $pkg RUN_ANY_IN_BACKGROUND ignore"
        var entry = ChangeEntry(UUID.randomUUID().toString(), System.currentTimeMillis(), "Restrict $name in the background", "appops/$pkg", "allow", "ignore", apply, "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow", "pending")
        store.upsertChange(entry)
        Privileged.exec(ctx, apply)
        val check = Privileged.exec(ctx, "cmd appops get $pkg RUN_ANY_IN_BACKGROUND")?.out.orEmpty()
        entry = entry.copy(status = if (check.contains("ignore")) "applied" else "failed", output = check.take(300))
        store.upsertChange(entry)
        return entry
    }

    suspend fun idleMaintenance() = runOneShot("Run storage maintenance (sm idle-maint run: TRIM + f2fs GC)", "sm idle-maint run", 120)

    suspend fun setFreezer(enabled: Boolean) = setGlobal("cached_apps_freezer", if (enabled) "enabled" else "disabled", "Cached-app freezer ${if (enabled) "on" else "off"} (takes effect after restart)")

    /** Resets a forgotten debug property. Rollback restores the previous value. */
    suspend fun resetDebugProp(key: String): ChangeEntry {
        require(key in allowedDebugProps) { "$key is not on the allow-list" }
        val old = Privileged.exec(ctx, "getprop $key")?.out?.trim().orEmpty()
        val apply = "setprop $key \"\""
        var entry = ChangeEntry(UUID.randomUUID().toString(), System.currentTimeMillis(), "Reset developer option $key", "prop/$key", old.ifEmpty { "(empty)" }, "(default)", apply,
            if (old.isEmpty()) null else "setprop $key $old", "pending")
        store.upsertChange(entry)
        val r = Privileged.exec(ctx, apply)
        entry = entry.copy(status = if (r?.ok == true) "applied" else "failed", output = r?.out?.take(300) ?: "Shizuku not available")
        store.upsertChange(entry)
        return entry
    }

    /** ART background optimisation – the same job Android runs when idle and charging. Not reversible, but harmless. */
    suspend fun backgroundDexopt() = runOneShot("Run ART background optimisation (pm bg-dexopt-job)", "pm bg-dexopt-job", 3600)

    /** Clears every app's cache. Caches are regenerated; nothing personal is removed. Not reversible. */
    suspend fun trimCaches() = runOneShot("Clear all app caches (pm trim-caches)", "pm trim-caches 999G", 600)

    suspend fun rollback(entry: ChangeEntry): ChangeEntry {
        val cmd = entry.rollbackCommand ?: return entry
        val (ok, out) = if (cmd.startsWith("settings ")) runSettingsCommand(cmd) else {
            val r = Privileged.exec(ctx, cmd)
            (r?.ok == true) to (r?.out ?: "Shizuku not available")
        }
        val updated = entry.copy(status = if (ok) "rolled_back" else entry.status, output = (entry.output + "\nrollback: " + out).take(1000))
        store.upsertChange(updated)
        return updated
    }
}
