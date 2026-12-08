package dev.a52s.perflab.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import dev.a52s.perflab.model.SettingsTarget

/** Opens the exact settings page when it exists on this firmware, otherwise a documented fallback. */
object Intents {
    fun open(ctx: Context, t: SettingsTarget) {
        val candidates = buildList {
            t.launchPackage?.let { pkg -> ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { add(it) } }
            t.action?.let { a -> add(Intent(a).apply { t.packageUri?.let { data = Uri.parse(it) } }) }
            t.fallbackAction?.let { add(Intent(it)) }
        }
        for (i in candidates) {
            try {
                ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        val msg = if (t.launchPackage != null) "${t.label} is not installed" else "Could not open ${t.label}"
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
    }

    fun appInfo(ctx: Context, pkg: String) = open(ctx, SettingsTarget("App info", "android.settings.APPLICATION_DETAILS_SETTINGS", "package:$pkg"))
}
