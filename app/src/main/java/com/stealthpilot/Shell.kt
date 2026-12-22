package com.stealthpilot

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Runs inside Shizuku's process with shell (ADB) rights. Started by Shizuku by class name. */
class ShellService : IShellService.Stub() {
    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(cmd: String): String = try {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        val code = if (p.waitFor(30, TimeUnit.SECONDS)) p.exitValue() else { p.destroy(); 124 }
        "$code\n$out"
    } catch (e: Exception) {
        "127\n${e.message}"
    }
}

/** Client side: talks to [ShellService] through Shizuku. [exec] blocks, so never call it on the main thread. */
object Shell {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    data class Result(val code: Int, val out: String) {
        val ok get() = code == 0
    }

    enum class Status { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, READY }

    @Volatile private var service: IShellService? = null
    @Volatile private var latch = CountDownLatch(1)
    private val main = Handler(Looper.getMainLooper())

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, ShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) service = IShellService.Stub.asInterface(binder)
            latch.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    fun installed(ctx: Context) = try {
        ctx.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0); true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    fun running() = try { Shizuku.pingBinder() } catch (e: Throwable) { false }

    fun permitted() = try {
        running() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    fun status(ctx: Context) = when {
        permitted() -> Status.READY
        running() -> Status.NO_PERMISSION
        installed(ctx) -> Status.NOT_RUNNING
        else -> Status.NOT_INSTALLED
    }

    /** Why commands can't run, for messages to the user. */
    fun problem(ctx: Context) = when (status(ctx)) {
        Status.NOT_INSTALLED -> "Shizuku isn't installed"
        Status.NOT_RUNNING -> "Stealth Pilot can't connect to Shizuku"
        Status.NO_PERMISSION -> "Stealth Pilot isn't allowed to use Shizuku"
        Status.READY -> "Shizuku didn't respond"
    }

    /** What to do about [problem]. */
    fun fix(ctx: Context) = when (status(ctx)) {
        Status.NOT_INSTALLED -> "Install Shizuku"
        Status.NOT_RUNNING -> "Check Shizuku is started, then reopen Stealth Pilot"
        Status.NO_PERMISSION -> "Open Stealth Pilot and tap Allow on the Shizuku line"
        Status.READY -> "Restart Shizuku"
    }

    /** True if commands can run now. Waits briefly for Shizuku's connection after the app starts. */
    fun available(waitMs: Long = 3000): Boolean {
        val end = System.currentTimeMillis() + waitMs
        while (!running() && System.currentTimeMillis() < end) Thread.sleep(200)
        return permitted()
    }

    /** Runs a shell command with ADB rights; null if Shizuku isn't available. Blocking. */
    fun exec(cmd: String): Result? {
        if (Looper.myLooper() == Looper.getMainLooper()) error("Shell.exec on main thread")
        if (!available()) return null
        var s = service
        if (s == null || !s.asBinder().pingBinder()) {
            service = null
            latch = CountDownLatch(1)
            main.post {
                try {
                    Shizuku.bindUserService(args, connection)
                } catch (e: Throwable) {
                    latch.countDown()
                }
            }
            latch.await(15, TimeUnit.SECONDS)
            s = service ?: return null
        }
        return try {
            val raw = s.exec(cmd)
            val nl = raw.indexOf('\n')
            Result(raw.substring(0, nl).trim().toIntOrNull() ?: 1, raw.substring(nl + 1).trim())
        } catch (e: Exception) {
            service = null
            null
        }
    }
}
