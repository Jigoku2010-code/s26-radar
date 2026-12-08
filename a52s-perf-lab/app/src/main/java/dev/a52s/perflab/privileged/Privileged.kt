package dev.a52s.perflab.privileged

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import dev.a52s.perflab.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

enum class ShizukuState(val label: String) {
    NOT_RUNNING("Shizuku not installed or not running"),
    NO_PERMISSION("Shizuku running – permission not granted to this app"),
    READY("Shizuku ready"),
}

data class ExecResult(val exit: Int, val out: String) {
    val ok get() = exit == 0
}

/**
 * Access to ADB-shell-level commands through Shizuku (https://shizuku.rikka.app).
 * Nothing here runs unless the user installed Shizuku, started it (wireless debugging or ADB)
 * and granted this app permission. All commands are fixed strings built in this app.
 */
object Privileged {
    private const val REQ = 4711
    private val _state = MutableStateFlow(ShizukuState.NOT_RUNNING)
    val state: StateFlow<ShizukuState> = _state
    @Volatile private var service: IBinder? = null
    private var args: Shizuku.UserServiceArgs? = null

    fun init() {
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener { service = null; refresh() }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
        refresh()
    }

    fun refresh() {
        _state.value = try {
            when {
                !Shizuku.pingBinder() -> ShizukuState.NOT_RUNNING
                Shizuku.isPreV11() -> ShizukuState.NOT_RUNNING
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuState.NO_PERMISSION
                else -> ShizukuState.READY
            }
        } catch (_: Throwable) {
            ShizukuState.NOT_RUNNING
        }
    }

    fun requestPermission() {
        try { if (Shizuku.pingBinder()) Shizuku.requestPermission(REQ) } catch (_: Throwable) {}
    }

    /** "shell" (uid 2000) or "root" (uid 0). */
    fun identity(): String? = try { if (Shizuku.getUid() == 0) "root" else "adb shell" } catch (_: Throwable) { null }

    private suspend fun bind(ctx: Context): IBinder? {
        service?.takeIf { it.pingBinder() }?.let { return it }
        if (_state.value != ShizukuState.READY) return null
        val a = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, ShellUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
        args = a
        return withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine { cont ->
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        service = binder
                        if (cont.isActive) cont.resume(binder)
                    }
                    override fun onServiceDisconnected(name: ComponentName?) { service = null }
                }
                try { Shizuku.bindUserService(a, conn) } catch (t: Throwable) { if (cont.isActive) cont.resume(null) }
            }
        }
    }

    /** Runs a shell command with ADB-shell privileges. Returns null when Shizuku is unavailable. */
    suspend fun exec(ctx: Context, cmd: String, timeoutSec: Long = 30): ExecResult? {
        val b = bind(ctx) ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(ShellUserService.DESCRIPTOR)
            data.writeString(cmd)
            data.writeLong(timeoutSec)
            b.transact(ShellUserService.TX_EXEC, data, reply, 0)
            reply.readException()
            ExecResult(reply.readInt(), reply.readString() ?: "")
        } catch (t: Throwable) {
            ExecResult(-1, "binder error: ${t.message}")
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    /** WRITE_SECURE_SETTINGS can also be granted once over ADB: `adb shell pm grant dev.a52s.perflab android.permission.WRITE_SECURE_SETTINGS`. */
    fun hasWriteSecureSettings(ctx: Context): Boolean =
        ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED
}
