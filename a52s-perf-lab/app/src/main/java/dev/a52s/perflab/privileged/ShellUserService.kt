package dev.a52s.perflab.privileged

import android.os.Binder
import android.os.Parcel
import java.util.concurrent.TimeUnit

/**
 * Runs inside the process Shizuku starts with ADB-shell (uid 2000) or root privileges.
 * Hand-written binder (no AIDL): transaction [TX_EXEC] runs one `sh -c` command and returns
 * exit code + combined output. Shizuku sends [TX_DESTROY] when unbinding.
 */
class ShellUserService : Binder() {

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            TX_DESTROY -> {
                System.exit(0)
                return true
            }
            TX_EXEC -> {
                data.enforceInterface(DESCRIPTOR)
                val cmd = data.readString() ?: ""
                val timeoutSec = data.readLong()
                val (exit, out) = run(cmd, timeoutSec)
                reply?.writeNoException()
                reply?.writeInt(exit)
                reply?.writeString(out)
                return true
            }
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun run(cmd: String, timeoutSec: Long): Pair<Int, String> = try {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val sb = StringBuilder()
        val reader = Thread {
            p.inputStream.bufferedReader().use { r ->
                val buf = CharArray(8192)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    if (sb.length < MAX_OUTPUT) sb.append(buf, 0, minOf(n, MAX_OUTPUT - sb.length))
                }
            }
        }.apply { start() }
        val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!finished) p.destroyForcibly()
        reader.join(2000)
        (if (finished) p.exitValue() else -2) to sb.toString()
    } catch (t: Throwable) {
        -1 to ("error: " + t.message)
    }

    companion object {
        const val DESCRIPTOR = "dev.a52s.perflab.IShell"
        const val TX_EXEC = FIRST_CALL_TRANSACTION + 1
        const val TX_DESTROY = 16777114 // fixed by Shizuku's UserService contract
        const val MAX_OUTPUT = 480 * 1024 // stay well under the 1 MB binder transaction limit
    }
}
