package dev.a52s.perflab.util

import java.io.File
import java.util.concurrent.TimeUnit

/** Unprivileged helpers. Every call is defensive: Android's SELinux policy blocks many paths for apps. */
object Shell {
    fun readFile(path: String, maxBytes: Int = 256 * 1024): String? = try {
        val f = File(path)
        if (!f.canRead()) null else f.inputStream().use { input ->
            val buf = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val n = input.read(buf, total, maxBytes - total)
                if (n <= 0) break
                total += n
            }
            String(buf, 0, total).trim()
        }
    } catch (_: Throwable) {
        null
    }

    fun readLong(path: String): Long? = readFile(path, 64)?.trim()?.toLongOrNull()

    /** Runs a command as this app's own uid (no extra privileges). */
    fun exec(vararg cmd: String, timeoutSec: Long = 5): String? = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
            p.destroy(); null
        } else out.trim()
    } catch (_: Throwable) {
        null
    }

    fun getprop(key: String): String? = exec("getprop", key)?.takeIf { it.isNotBlank() }
}

object Fmt {
    fun bytes(b: Long?): String {
        if (b == null || b < 0) return "–"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = b.toDouble()
        var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return if (i == 0) "$b B" else String.format(java.util.Locale.US, "%.1f %s", v, units[i])
    }

    fun pct(v: Double?): String = if (v == null || v.isNaN()) "–" else String.format(java.util.Locale.US, "%.0f%%", v)
    fun d1(v: Double?): String = if (v == null || v.isNaN()) "–" else String.format(java.util.Locale.US, "%.1f", v)
    fun d2(v: Double?): String = if (v == null || v.isNaN()) "–" else String.format(java.util.Locale.US, "%.2f", v)

    fun mhz(khz: Long?): String = if (khz == null) "–" else "${khz / 1000} MHz"

    fun duration(ms: Long): String {
        val s = ms / 1000
        val d = s / 86400
        val h = (s % 86400) / 3600
        val m = (s % 3600) / 60
        return when {
            d > 0 -> "${d}d ${h}h"
            h > 0 -> "${h}h ${m}m"
            else -> "${m}m"
        }
    }

    fun time(ts: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(ts))
}
