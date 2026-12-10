package com.pocketagent.app.termux

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class CmdResult(val stdout: String, val stderr: String, val exitCode: Int?, val error: String? = null, val durationMs: Long = 0) {
    val ok get() = error == null && exitCode == 0
    fun render(max: Int = 20_000): String = buildString {
        if (error != null) appendLine("ERROR: $error")
        exitCode?.let { appendLine("exit code: $it") }
        if (durationMs > 0) appendLine("duration: $durationMs ms")
        if (stdout.isNotEmpty()) { appendLine("--- stdout ---"); appendLine(stdout.takeLast(max)) }
        if (stderr.isNotEmpty()) { appendLine("--- stderr ---"); appendLine(stderr.takeLast(max / 2)) }
        if (stdout.isEmpty() && stderr.isEmpty() && error == null) appendLine("(no output)")
    }.trim()
}

/**
 * Runs commands in Termux through its RUN_COMMAND service (com.termux.RUN_COMMAND).
 * Requirements on the device: Termux from F-Droid/GitHub, `allow-external-apps = true` in ~/.termux/termux.properties,
 * and the runtime permission com.termux.permission.RUN_COMMAND granted to Pocket Agent.
 * Results come back through a PendingIntent to [TermuxResultReceiver].
 */
class TermuxRunner(private val context: Context) {
    companion object {
        const val PKG = "com.termux"
        const val PERMISSION = "com.termux.permission.RUN_COMMAND"
        const val BASH = "/data/data/com.termux/files/usr/bin/bash"
        const val HOME = "/data/data/com.termux/files/home"
        private val nextId = AtomicInteger((System.currentTimeMillis() % 100000).toInt())
        internal val pending = ConcurrentHashMap<Int, CompletableDeferred<CmdResult>>()
    }

    private fun intentFor(cmd: String, cwd: String, background: Boolean, pi: PendingIntent?): Intent =
        Intent().setClassName(PKG, "com.termux.app.RunCommandService").setAction("com.termux.RUN_COMMAND")
            .putExtra("com.termux.RUN_COMMAND_PATH", BASH)
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", if (cmd.isEmpty()) arrayOf("-l") else arrayOf("-c", cmd))
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", cwd)
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", background)
            .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            .putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", "Pocket Agent")
            .apply { if (pi != null) putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi) }

    private fun start(intent: Intent) { if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent) }

    /**
     * Fires a background command and returns a deferred that completes with Termux's error message (or null)
     * when the command exits. Output is not collected here (the caller tails a log file).
     */
    fun sendBackground(cmd: String, cwd: String): CompletableDeferred<String?> {
        val full = sendBackgroundResult(cmd, cwd)
        val out = CompletableDeferred<String?>()
        full.invokeOnCompletion { out.complete(if (full.isCancelled) null else full.getCompleted()?.error) }
        return out
    }

    /**
     * v1.2: like [sendBackground] but completes with Termux's whole result bundle (exit code, stdout/stderr, errCode/errmsg
     * verbatim) — or immediately with a marked error when Android refuses to start Termux's service.
     */
    fun sendBackgroundResult(cmd: String, cwd: String): CompletableDeferred<CmdResult?> {
        val out = CompletableDeferred<CmdResult?>()
        val id = nextId.incrementAndGet()
        val d = CompletableDeferred<CmdResult>()
        pending[id] = d
        d.invokeOnCompletion { pending.remove(id); out.complete(if (d.isCancelled) null else d.getCompleted()) }
        try {
            val resultIntent = Intent(context, TermuxResultReceiver::class.java).putExtra("exec_id", id)
            val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            start(intentFor(cmd, cwd, true, PendingIntent.getBroadcast(context, id, resultIntent, flags)))
        } catch (e: SecurityException) {
            pending.remove(id)
            out.complete(CmdResult("", "", null, TermuxIssues.M_PERMISSION + " Android refused: ${e.message}"))
        } catch (e: Exception) {
            pending.remove(id)
            out.complete(CmdResult("", "", null, TermuxIssues.M_BLOCKED + " ${e.javaClass.simpleName}: ${e.message}"))
        }
        return out
    }

    /** Opens Termux in front (so Android lets it run), then brings Pocket Agent back. Only call while our app is visible. */
    suspend fun bringToFront(): Boolean = try {
        val li = context.packageManager.getLaunchIntentForPackage(PKG) ?: throw IllegalStateException("no launcher")
        context.startActivity(li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        kotlinx.coroutines.delay(1800)
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
        true
    } catch (_: Exception) { false }

    @Suppress("unused")
    private fun legacySendBackground(cmd: String, cwd: String): CompletableDeferred<String?> {
        val out = CompletableDeferred<String?>()
        val id = nextId.incrementAndGet()
        val d = CompletableDeferred<CmdResult>()
        pending[id] = d
        d.invokeOnCompletion { pending.remove(id); out.complete(if (d.isCancelled) null else d.getCompleted().error) }
        try {
            val resultIntent = Intent(context, TermuxResultReceiver::class.java).putExtra("exec_id", id)
            val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            start(intentFor(cmd, cwd, true, PendingIntent.getBroadcast(context, id, resultIntent, flags)))
        } catch (e: Exception) {
            pending.remove(id)
            out.complete(if (e is SecurityException) "Termux refused the request: ${e.message}. Check allow-external-apps=true and the permission." else "${e.javaClass.simpleName}: ${e.message}")
        }
        return out
    }

    /** Opens an interactive Termux session (login bash) in [cwd]. */
    fun openSession(cwd: String?): String? = try {
        start(intentFor("", cwd ?: HOME, false, null))
        context.packageManager.getLaunchIntentForPackage(PKG)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        null
    } catch (e: Exception) { e.message }

    /**
     * v1.3.2: whether Termux holds its storage permission ("Files and media"; granted by `termux-setup-storage`). Termux
     * targets an old SDK, so this is the legacy READ/WRITE_EXTERNAL_STORAGE permission — not "All files access", which it
     * never requests (that toggle is greyed out for Termux). null when it cannot be read.
     */
    fun storageGranted(): Boolean? = try {
        if (!isInstalled()) null else {
            val pm = context.packageManager
            pm.checkPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE, PKG) == PackageManager.PERMISSION_GRANTED ||
                pm.checkPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE, PKG) == PackageManager.PERMISSION_GRANTED
        }
    } catch (_: Exception) { null }

    /**
     * v1.3.2: runs `termux-setup-storage` in a visible Termux session (RUN_COMMAND background=false) and brings Termux to
     * the front so Android shows its storage-permission dialog. Returns null on success, else the error (caller falls back
     * to copying the command).
     */
    fun runSetupStorage(): String? = try {
        if (!isInstalled()) "Termux is not installed"
        else if (!hasPermission()) "RUN_COMMAND not granted"
        else {
            start(intentFor("/data/data/com.termux/files/usr/bin/termux-setup-storage", HOME, false, null))
            context.packageManager.getLaunchIntentForPackage(PKG)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            null
        }
    } catch (e: Exception) { e.message ?: e.javaClass.simpleName }

    fun isInstalled(): Boolean = try { context.packageManager.getPackageInfo(PKG, 0); true } catch (e: PackageManager.NameNotFoundException) { false }

    fun hasPermission(): Boolean = ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Runs `bash -c cmd` in [cwd] (an absolute path Termux can access). */
    suspend fun run(cmd: String, cwd: String?, timeoutSec: Int = 120): CmdResult {
        if (!isInstalled()) return CmdResult("", "", null, "Termux is not installed. Install it from F-Droid (Settings → Termux setup).")
        if (!hasPermission()) return CmdResult("", "", null, "Permission com.termux.permission.RUN_COMMAND not granted (Settings → Termux setup).")
        val id = nextId.incrementAndGet()
        val d = CompletableDeferred<CmdResult>()
        pending[id] = d
        val started = System.currentTimeMillis()
        try {
            val resultIntent = Intent(context, TermuxResultReceiver::class.java).putExtra("exec_id", id)
            val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, id, resultIntent, flags)
            val intent = Intent().setClassName(PKG, "com.termux.app.RunCommandService").setAction("com.termux.RUN_COMMAND")
                .putExtra("com.termux.RUN_COMMAND_PATH", BASH)
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", cmd))
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", cwd ?: HOME)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
                .putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", "Pocket Agent")
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            val r = withTimeoutOrNull(timeoutSec.coerceIn(5, 3600) * 1000L) { d.await() }
                ?: CmdResult("", "", null, if (timeoutSec <= 30) TermuxIssues.M_NO_RESPONSE + " Termux did not answer within ${timeoutSec}s."
                    else "Timed out after ${timeoutSec}s (the command may still be running in Termux).")
            return r.copy(durationMs = System.currentTimeMillis() - started)
        } catch (e: SecurityException) {
            return CmdResult("", "", null, TermuxIssues.M_PERMISSION + " Android refused: ${e.message}")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return CmdResult("", "", null, TermuxIssues.M_BLOCKED + " ${e.javaClass.simpleName}: ${e.message}")
        } finally { pending.remove(id) }
    }
}

class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("exec_id", -1)
        val bundle = intent.getBundleExtra("result")
        val res = if (bundle == null) CmdResult("", "", null, "No result bundle from Termux")
        else {
            val err = bundle.getInt("err", -1)
            val errmsg = bundle.getString("errmsg")
            CmdResult(
                stdout = bundle.getString("stdout") ?: "",
                stderr = bundle.getString("stderr") ?: "",
                exitCode = if (bundle.containsKey("exitCode")) bundle.getInt("exitCode") else null,
                error = if (err > 0) "Termux error $err: ${errmsg ?: "(no message)"}" else null,
            )
        }
        TermuxRunner.pending[id]?.complete(res)
    }
}
