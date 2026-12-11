package com.pocketagent.app.exec

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import com.pocketagent.app.data.SettingsStore
import com.pocketagent.app.llm.Http
import com.pocketagent.app.termux.CmdResult
import com.pocketagent.app.termux.TermuxResultReceiver
import com.pocketagent.app.termux.TermuxRunner
import com.pocketagent.app.workspace.ProjectRepo
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class EngineKind { TERMUX, BUILTIN }

/** v1.3.4 (EXEC-13): how long the setup wizard waits for Termux to answer. */
const val WAIT_BUDGET_MS = 120_000L

data class RunInfo(
    val id: String, val project: String?, val cmd: String, val engine: EngineKind?, val source: String,
    val keepRunning: Boolean, val startedAt: Long = System.currentTimeMillis(),
    val state: String = "running", // running | done | failed | cancelled | timeout
    val exitCode: Int? = null, val error: String? = null,
)

data class TermuxStatus(
    val kind: TermuxCheck.Kind, val versionName: String?, val versionCode: Long, val source: String,
    val permission: Boolean, val connected: Boolean,
) { val ready get() = kind != TermuxCheck.Kind.MISSING && permission && connected }

/**
 * Runs commands on the selected engine and streams their output.
 * Termux: RUN_COMMAND in background mode; output through the result PendingIntent + polls of a log in Termux's home
 * (v1.3.1), or — legacy, opt-in — tailed from /sdcard/PocketAgent/.run/<id>/log.
 * Built-in: proot (bundled as libproot.so) + Alpine minirootfs in filesDir/linux/rootfs.
 */
class ExecManager(private val context: Context, private val settings: SettingsStore, private val projects: ProjectRepo, val termux: TermuxRunner) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.pocketagent.app.util.AppErrors.handler)
    val builtin = BuiltinLinux(context, projects)

    val runs = MutableStateFlow<List<RunInfo>>(emptyList())
    private val buffers = ConcurrentHashMap<String, OutputBuffer>()
    private val cancels = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    /** Bumped whenever any output arrives (UI observes it to refresh live output). */
    val tick = MutableStateFlow(0L)
    /** Last recognized Termux RUN_COMMAND problem (allow-external-apps / error 2, permission…); null after a successful run. */
    val termuxIssue = MutableStateFlow<com.pocketagent.app.termux.TermuxIssue?>(null)
    /** Dev-tools installer (per-package progress); app-scoped so it survives leaving the screen. */
    val installer by lazy { ToolInstaller(this, File(context.filesDir, "tool_install.json")) }

    /** v1.3.2: per-chat Termux banners (shown only after a command from that chat failed) + persisted dismissals. */
    private val bannerPrefs = context.getSharedPreferences("termux_banner", Context.MODE_PRIVATE)
    val banner = MutableStateFlow(com.pocketagent.app.termux.TermuxBanner.State(dismissed = com.pocketagent.app.termux.TermuxBanner.decodeDismissed(bannerPrefs.getStringSet("dismissed", null))))
    private fun setBanner(n: com.pocketagent.app.termux.TermuxBanner.State) {
        if (n.dismissed != banner.value.dismissed) bannerPrefs.edit().putStringSet("dismissed", com.pocketagent.app.termux.TermuxBanner.encodeDismissed(n.dismissed)).apply()
        banner.value = n
    }
    fun dismissBanner(chatId: Long, issue: com.pocketagent.app.termux.TermuxIssue) = setBanner(com.pocketagent.app.termux.TermuxBanner.dismiss(banner.value, chatId, issue))

    /** Records (or clears) the Termux issue a result shows; [chatId] = the chat the command came from (null = not a chat). */
    fun noteTermuxResult(r: CmdResult?, output: String = "", chatId: Long? = null) {
        if (r == null) return
        val issue = com.pocketagent.app.termux.TermuxIssues.detect(r.error, if (r.error != null) r.stdout.takeLast(2000) + r.stderr.takeLast(2000) + output.takeLast(2000) else null)
            // a command that ran but failed on shared storage (EPERM / EACCES) → Termux needs its storage permission
            ?: if (r.error == null && r.exitCode != null && r.exitCode != 0) com.pocketagent.app.termux.TermuxIssues.detectStorage(r.stdout.takeLast(4000) + "\n" + r.stderr.takeLast(2000) + "\n" + output.takeLast(4000)) else null
        val success = issue == null && r.error == null && r.exitCode != null
        if (issue != null) termuxIssue.value = issue
        else if (success) termuxIssue.value = null
        setBanner(com.pocketagent.app.termux.TermuxBanner.onRun(banner.value, chatId, issue, success))
    }

    fun output(id: String): String = buffers[id]?.toString() ?: ""

    // ------------------------------------------------------------------ status

    fun termuxStatus(): TermuxStatus {
        val pm = context.packageManager
        val info = try { pm.getPackageInfo(TermuxRunner.PKG, 0) } catch (e: PackageManager.NameNotFoundException) { null }
        val installer = info?.let {
            try { if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(TermuxRunner.PKG).installingPackageName else @Suppress("DEPRECATION") pm.getInstallerPackageName(TermuxRunner.PKG) } catch (_: Exception) { null }
        }
        val vc = info?.let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong() } ?: 0
        val kind = TermuxCheck.classify(info != null, vc, info?.versionName, installer)
        return TermuxStatus(kind, info?.versionName, vc, TermuxCheck.sourceLabel(installer), termux.hasPermission(), settings.state.value.termuxConnected && info != null)
    }

    /** Engine used for the next command, or null when none is usable. */
    fun activeEngine(): EngineKind? {
        val pref = settings.state.value.engine
        val t = termuxStatus().ready
        return when (pref) {
            // v1.3.4 (EXEC-11): Termux counts only with its RUN_COMMAND permission (otherwise every command would fail)
            "termux" -> if (termux.isInstalled() && termux.hasPermission()) EngineKind.TERMUX else null
            "builtin" -> if (builtin.available) EngineKind.BUILTIN else null
            else -> if (t) EngineKind.TERMUX else if (builtin.available) EngineKind.BUILTIN else null
        }
    }

    fun shellAvailable(): Boolean = activeEngine() != null

    /** Short description for the agent's system prompt. */
    fun describeForAgent(): String = when (activeEngine()) {
        EngineKind.TERMUX -> "available via run_command (Termux, bash, native speed). Projects live on shared storage: run scripts as `sh ./gradlew` / `bash x.sh` (no exec bit). Install tools with install_package (pkg)."
        EngineKind.BUILTIN -> "available via run_command (built-in Alpine Linux in proot, /bin/sh; slower for file-heavy work). Install tools with install_package (apk). The project is at /projects/<name>."
        null -> "NOT available (no execution engine set up). Do not call run_command/run_diagnostics/install_package; explain how to verify instead."
    }

    // ------------------------------------------------------------------ test connection

    /** Runs `echo ok` through RUN_COMMAND (result PendingIntent); marks Termux connected on success. */
    suspend fun testTermux(): CmdResult {
        val r = termux.run("echo ok", TermuxRunner.HOME, 15)
        val ok = r.error == null && r.stdout.trim().endsWith("ok")
        noteTermuxResult(r)
        settings.update { it.copy(termuxConnected = ok) }
        return r
    }

    /**
     * If Termux is installed and permitted but not marked connected (e.g. after upgrading or setting it up in Termux), probe it
     * quietly. v1.3.4 (EXEC-12): again on every return to the app, at most once a minute (it used to be once per process).
     */
    @Volatile private var probedAt = 0L
    fun autoProbe() {
        val now = System.currentTimeMillis()
        if (now - probedAt < 60_000) return; probedAt = now
        if (termux.isInstalled() && termux.hasPermission() && !settings.state.value.termuxConnected) scope.launch { runCatching { testTermux() } }
    }

    /** Polls testTermux until it succeeds (user is toggling allow-external-apps in Termux) or [attempts] run out. */
    suspend fun waitForTermux(attempts: Int = 40, everyMs: Long = 3000, budgetMs: Long = WAIT_BUDGET_MS, onAttempt: (Int, CmdResult) -> Unit = { _, _ -> }): Boolean {
        // v1.3.4 (EXEC-13): a real time budget (the wizard promises ~2 minutes; 40 slow attempts used to take up to 12)
        val end = System.currentTimeMillis() + budgetMs
        for (i in 0 until attempts) {
            val r = testTermux(); onAttempt(i + 1, r)
            if (settings.state.value.termuxConnected) return true
            if (System.currentTimeMillis() + everyMs >= end) return false
            delay(everyMs)
        }
        return false
    }

    val runRoot: File @Suppress("DEPRECATION") get() = File(Environment.getExternalStorageDirectory(), "PocketAgent/.run")

    /** Whether streamed Termux runs work (app can write the shared run dir). */
    fun termuxStreamingPossible(): Boolean = projects.sharedAccessGranted()

    // ------------------------------------------------------------------ run

    /**
     * Runs [cmd] with cwd [cwdHost] (null = engine home). Streams chunks to [onChunk].
     * keepRunning: no timeout; returns after [detachAfterSec] with the output so far while the process keeps running.
     */
    suspend fun run(project: String?, cmd: String, cwdHost: File?, timeoutSec: Int, keepRunning: Boolean = false, source: String = "user",
                    engine: EngineKind? = activeEngine(), detachAfterSec: Int = 15, chatId: Long? = null, onStart: (String) -> Unit = {}, onChunk: (String) -> Unit = {}): Pair<String, CmdResult> {
        // v1.3.4 (EXEC-06): 16 hex digits (64 bits) instead of 8 characters
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val started = System.currentTimeMillis()
        val info = RunInfo(id, project, cmd, engine, source, keepRunning)
        val buf = OutputBuffer(); buffers[id] = buf
        val cancel = CompletableDeferred<Unit>(); cancels[id] = cancel
        runs.update { (listOf(info) + it).take(40) }
        // v1.3.4 (EXEC-18): output of runs that fell off the 40-run list is dropped too
        runs.value.map { it.id }.toSet().let { keep -> buffers.keys.retainAll(keep + id) }
        onStart(id)
        // v1.3.4 (EXEC-16): a run (also keep_running / Terminal tab) keeps the foreground service, so Android does not kill it
        runCatching { com.pocketagent.app.service.AgentService.ensureStarted(context) }
        val emit: (String) -> Unit = { s -> if (s.isNotEmpty()) { buf.append(s); tick.update { it + 1 }; onChunk(s) } }

        val job = scope.async {
            try {
                when (engine) {
                    null -> CmdResult("", "", null, "No execution engine is set up. Open Settings → Execution to connect Termux or install the built-in Linux.")
                    EngineKind.TERMUX -> runTermux(id, cmd, cwdHost, timeoutSec, keepRunning, cancel, emit)
                    EngineKind.BUILTIN -> runBuiltin(id, cmd, cwdHost, timeoutSec, keepRunning, cancel, emit)
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { CmdResult("", "", null, "${e.javaClass.simpleName}: ${e.message}") }
        }
        job.invokeOnCompletion { t ->
            val r = if (t == null) job.getCompleted() else null
            val state = when { cancel.isCompleted && r?.error?.startsWith("Timed out") != true -> "cancelled"; r == null -> "failed"; r.error?.startsWith("Timed out") == true -> "timeout"; r.ok -> "done"; else -> "failed" }
            runs.update { l -> l.map { if (it.id == id) it.copy(state = state, exitCode = r?.exitCode, error = r?.error ?: t?.message) else it } }
            if (engine == EngineKind.TERMUX && state != "cancelled") noteTermuxResult(r, buf.toString().takeLast(6000), chatId)
            cancels.remove(id); tick.update { it + 1 }
        }
        if (keepRunning) {
            val r = withTimeoutOrNull(detachAfterSec * 1000L) { job.await() }
            if (r == null) {
                val so = buf.toString()
                return id to CmdResult(so, "", null, null, System.currentTimeMillis() - started).copy(stdout = so + "\n[still running in background — process id $id; stop it with stop_process(\"$id\") or from the Terminal tab]")
            }
            return id to r.withOutput(buf.toString(), started)
        }
        return try { id to job.await().withOutput(buf.toString(), started) }
        catch (e: CancellationException) { stop(id); throw e }
    }

    private fun CmdResult.withOutput(out: String, started: Long) = if (stdout.isEmpty() && stderr.isEmpty()) copy(stdout = out, durationMs = System.currentTimeMillis() - started) else copy(durationMs = System.currentTimeMillis() - started)

    fun stop(id: String) { cancels[id]?.complete(Unit) }
    fun running(): List<RunInfo> = runs.value.filter { it.state == "running" }
    fun clearFinished() { runs.update { l -> l.filter { it.state == "running" } }; buffers.keys.retainAll(runs.value.map { it.id }.toSet()) }

    // ------------------------------------------------------------------ Termux

    private suspend fun runTermux(id: String, cmd: String, cwdHost: File?, timeoutSec: Int, keep: Boolean, cancel: CompletableDeferred<Unit>, emit: (String) -> Unit): CmdResult {
        if (!termux.isInstalled()) return CmdResult("", "", null, "Termux is not installed (Settings → Execution).")
        if (!termux.hasPermission()) return CmdResult("", "", null, com.pocketagent.app.termux.TermuxIssues.M_PERMISSION + " Permission com.termux.permission.RUN_COMMAND not granted (Settings → Execution).")
        val cwdT = if (cwdHost == null) TermuxRunner.HOME else PathMapper.toTermux(cwdHost.absolutePath)
            ?: return CmdResult("", "", null, "This project is in app-private storage that Termux cannot read. Settings → Execution → Project folder → Move projects to the shared folder, then retry.")
        // v1.3.1: the result PendingIntent is the primary channel; the shared-folder log is an opt-in legacy fallback.
        // v1.3.2: plain commands (no project folder) never use it, so they never need storage access.
        return if (com.pocketagent.app.termux.TermuxStorage.useSharedChannel(settings.state.value.termuxSharedIpc, cwdHost != null, termuxStreamingPossible())) runTermuxShared(id, cmd, cwdT, timeoutSec, keep, cancel, emit)
            else runTermuxHome(id, cmd, cwdT, timeoutSec, keep, cancel, emit)
    }

    /**
     * v1.3.1: runs [cmd] through RUN_COMMAND with its log in Termux's own home (no shared storage needed). Live output comes
     * from small RUN_COMMAND polls; the final result bundle carries the exit code and the log's tail.
     */
    private suspend fun runTermuxHome(id: String, cmd: String, cwdT: String, timeoutSec: Int, keep: Boolean, cancel: CompletableDeferred<Unit>, emit: (String) -> Unit): CmdResult = coroutineScope {
        val tDir = TermuxHomeRun.runDir(id)
        val script = TermuxHomeRun.wrap(cmd, tDir, cwdT, mapOf("TERM" to "xterm-256color", "POCKET_AGENT_RUN" to id))
        val lock = kotlinx.coroutines.sync.Mutex()
        val utf8 = Utf8Chunks()
        var shown = 0L                       // log bytes already emitted
        val answeredF = java.util.concurrent.atomic.AtomicBoolean(false)   // Termux answered at least once (a poll or the final result)
        val runningF = java.util.concurrent.atomic.AtomicBoolean(false)    // the wrapper started the command (pid file seen)
        var termRes = termux.sendBackgroundResult(script, cwdT)
        val start = System.currentTimeMillis()
        val poller = launch {
            var every = 1500L
            while (isActive) {
                delay(every)
                if (termRes.isCompleted) break
                val r = termux.run(TermuxHomeRun.pollScript(tDir, shown), TermuxRunner.HOME, 12)
                val p = if (r.error == null) TermuxHomeRun.parsePoll(r.stdout) else null
                if (p == null) { every = 3000L; continue }
                answeredF.set(true)
                if (p.running) runningF.set(true)
                lock.withLock { if (!termRes.isCompleted && p.bytes.isNotEmpty()) { shown += p.bytes.size; emit(utf8.feed(p.bytes)) } }
                every = if (System.currentTimeMillis() - start > 60_000) 3000L else if (p.bytes.size >= TermuxHomeRun.POLL_BYTES) 300L else 1500L
            }
        }
        var sentAt = start
        var woke = false
        var killedFor: String? = null        // "Cancelled" / "Timed out…" once a kill was sent
        var killedAt = 0L
        var result: CmdResult? = null
        try {
            while (result == null) {
                delay(200)
                if (termRes.isCompleted) {
                    answeredF.set(true)
                    val r = termRes.getCompleted()
                    poller.cancelAndJoin()
                    val f = r?.takeIf { it.error == null }?.let { TermuxHomeRun.parseFinal(it.stdout) }
                    result = lock.withLock {
                        when {
                            r == null -> CmdResult("", "", null, killedFor ?: "Cancelled")
                            f != null -> {
                                val (skipped, bytes) = TermuxHomeRun.rest(shown, f)
                                if (skipped > 0) { emit(utf8.flush()); utf8.reset(); emit("\n[… $skipped bytes of output not shown …]\n") }
                                emit(utf8.feed(bytes)); emit(utf8.flush())
                                CmdResult("", "", f.exitCode, killedFor)
                            }
                            r.error != null -> CmdResult("", "", r.exitCode, r.error + (r.stderr.trim().takeIf { it.isNotEmpty() }?.let { "\n" + it.take(1500) } ?: ""))
                            // the wrapper itself failed (e.g. Termux home not writable): show what Termux printed
                            else -> { emit(r.stdout); if (r.stderr.isNotEmpty()) emit(r.stderr); CmdResult("", "", r.exitCode, killedFor) }
                        }
                    }
                    break
                }
                if (killedFor != null) {
                    // kill sent: wait a little for the final result (it carries the output), then give up
                    if (System.currentTimeMillis() - killedAt > 6000) { poller.cancelAndJoin(); result = CmdResult("", "", null, killedFor) }
                    continue
                }
                if (cancel.isCompleted || (!keep && System.currentTimeMillis() - start > timeoutSec * 1000L)) {
                    val why = if (cancel.isCompleted) "Cancelled" else "Timed out after ${timeoutSec}s"
                    // v1.3.4 (EXEC-01): the kill's own answer is checked; "may still be running" is said instead of assumed dead
                    killedFor = why + killNote(termuxKill(tDir))
                    killedAt = System.currentTimeMillis(); continue
                }
                if (!answeredF.get() && !runningF.get() && System.currentTimeMillis() - sentAt > 12_000) {
                    if (!woke && com.pocketagent.app.PocketAgentApp.instance.agent.appInForeground) {
                        // no answer at all: Termux is probably not running / blocked in the background → open it once and retry
                        woke = true
                        emit("[Termux did not answer — opening Termux and retrying once…]\n")
                        termux.bringToFront()
                        if (!answeredF.get() && !runningF.get()) { termRes = termux.sendBackgroundResult(script, cwdT); sentAt = System.currentTimeMillis() }
                    } else {
                        poller.cancelAndJoin()
                        result = CmdResult("", "", null, com.pocketagent.app.termux.TermuxIssues.M_NO_RESPONSE +
                            " Termux did not answer within 12 s" + (if (woke) " (even after opening it)" else "") +
                            ". Android or the battery saver is probably blocking Termux in the background: allow Termux to run in the background (battery: No restrictions, Autostart on Xiaomi) and to display over other apps.")
                    }
                }
            }
        } finally { poller.cancel() }
        result!!
    }

    /** Legacy (≤ v1.3) channel: output tailed from the shared folder; needs Termux's storage permission (termux-setup-storage). */
    private suspend fun runTermuxShared(id: String, cmd: String, cwdT: String, timeoutSec: Int, keep: Boolean, cancel: CompletableDeferred<Unit>, emit: (String) -> Unit): CmdResult {
        val hostDir = File(runRoot, id).apply { mkdirs() }
        val tDir = PathMapper.toTermux(hostDir.absolutePath)!!
        val script = CommandWrapper.wrap(cmd, tDir, cwdT, mapOf("TERM" to "xterm-256color", "POCKET_AGENT_RUN" to id))
        // v1.2 device fix: every failure mode gets its own exact message (marker → TermuxIssues.detect) instead of one generic text
        var termRes = termux.sendBackgroundResult(script, cwdT)
        val tailer = LogTailer(File(hostDir, "log"))
        val exitF = File(hostDir, "exit")
        val pidF = File(hostDir, "pid")
        val start = System.currentTimeMillis()
        var sentAt = start
        var woke = false
        var answeredAt = 0L
        var result: CmdResult? = null
        try {
            while (result == null) {
                delay(250)
                emit(tailer.poll())
                val ec = if (exitF.exists()) CommandWrapper.parseExit(exitF.readText()) else null
                if (ec != null) { emit(tailer.drain()); result = CmdResult("", "", ec) ; break }
                val started = pidF.exists() || tailer.offset > 0L
                if (termRes.isCompleted) {
                    val r = termRes.getCompleted()
                    if (answeredAt == 0L) answeredAt = System.currentTimeMillis()
                    if (r?.error != null) {
                        delay(500); emit(tailer.drain())
                        if (!exitF.exists()) result = CmdResult("", "", r.exitCode, r.error + (r.stderr.trim().takeIf { it.isNotEmpty() }?.let { "\n$it" } ?: ""))
                    } else if (started && !exitF.exists() && System.currentTimeMillis() - answeredAt > 8000) {
                        // v1.3.4 (EXEC-03): Termux says the wrapper ended but the exit file never appeared: end with what we know
                        emit(tailer.drain())
                        result = CmdResult("", "", r?.exitCode, if (r?.exitCode == null) "The command ended but its exit status could not be read from the shared folder." else null)
                    } else if (!started && System.currentTimeMillis() - answeredAt > 3000) {
                        // Termux ran our wrapper but nothing reached the shared folder → it cannot write there
                        result = CmdResult("", "", r?.exitCode, com.pocketagent.app.termux.TermuxIssues.M_NO_OUTPUT +
                            " Termux ran the command but its output never reached the shared folder (${hostDir.absolutePath}). Termux needs its storage permission: open Termux, run termux-setup-storage and tap Allow (or Settings → Apps → Termux → Permissions → Files permission / Files and media → Allow)." +
                            ((r?.stderr.orEmpty() + "\n" + r?.stdout.orEmpty()).trim().takeIf { it.isNotEmpty() }?.let { "\n" + it.take(1500) } ?: ""))
                    }
                }
                if (result != null) break
                if (cancel.isCompleted || (!keep && System.currentTimeMillis() - start > timeoutSec * 1000L)) {
                    val why = if (cancel.isCompleted) "Cancelled" else "Timed out after ${timeoutSec}s"
                    val k = termuxKill(tDir)
                    delay(300); emit(tailer.drain())
                    result = CmdResult("", "", null, why + killNote(k)); break
                }
                if (!started && !termRes.isCompleted && System.currentTimeMillis() - sentAt > 10_000) {
                    if (!woke && com.pocketagent.app.PocketAgentApp.instance.agent.appInForeground) {
                        // no answer at all: Termux is probably not running / blocked in the background → open it once and retry
                        woke = true
                        emit("[Termux did not answer — opening Termux and retrying once…]\n")
                        termux.bringToFront()
                        if (!pidF.exists()) { termRes = termux.sendBackgroundResult(script, cwdT); sentAt = System.currentTimeMillis() }
                    } else {
                        result = CmdResult("", "", null, com.pocketagent.app.termux.TermuxIssues.M_NO_RESPONSE +
                            " Termux did not answer within 10 s" + (if (woke) " (even after opening it)" else "") +
                            ". Android or the battery saver is probably blocking Termux in the background: allow Termux to run in the background (battery: No restrictions, Autostart on Xiaomi) and to display over other apps.")
                    }
                }
            }
        } finally {
            // v1.3.4 (EXEC-02): the folder is removed once the command really ended (exit file), else much later
            if (!keep || result != null) scope.launch { delay(if (exitF.exists()) 5000 else 120_000); hostDir.deleteRecursively() }
        }
        return result!!
    }

    /** Runs the checked kill script through RUN_COMMAND and returns what it found (null = Termux did not answer). */
    private suspend fun termuxKill(tDir: String): CommandWrapper.KillState? {
        val r = termux.run(CommandWrapper.killScript(tDir), TermuxRunner.HOME, 15)
        return CommandWrapper.parseKill(r.stdout)
    }

    private fun killNote(k: CommandWrapper.KillState?): String = when (k) {
        CommandWrapper.KillState.DEAD -> " (process killed)"
        CommandWrapper.KillState.NOPID -> " (stopped before it started)"
        CommandWrapper.KillState.ALIVE -> " — the process did not stop and may still be running in Termux (check with `ps` in Termux)"
        null -> " — Termux did not confirm the kill; the process may still be running in Termux"
    }

    // ------------------------------------------------------------------ built-in

    private suspend fun runBuiltin(id: String, cmd: String, cwdHost: File?, timeoutSec: Int, keep: Boolean, cancel: CompletableDeferred<Unit>, emit: (String) -> Unit): CmdResult {
        if (!builtin.available) return CmdResult("", "", null, "The built-in Linux engine is not bundled for this device ABI (${Build.SUPPORTED_ABIS.firstOrNull()}).")
        if (!builtin.installed) {
            emit("[Built-in Linux: downloading Alpine minirootfs (first use)…]\n")
            builtin.install { emit("[$it]\n") }
        }
        val pb = builtin.processBuilder(cmd, cwdHost)
        builtin.activeRuns.incrementAndGet()
        try { return runBuiltinProcess(pb, timeoutSec, keep, cancel, emit) } finally { builtin.activeRuns.decrementAndGet() }
    }

    private suspend fun runBuiltinProcess(pb: ProcessBuilder, timeoutSec: Int, keep: Boolean, cancel: CompletableDeferred<Unit>, emit: (String) -> Unit): CmdResult {
        val p = withContext(Dispatchers.IO) { pb.redirectErrorStream(true).start() }
        val reader = scope.launch {
            val buf = ByteArray(8192); var carry = ByteArray(0)
            // v1.2: kill()/destroy() closes the pipe while we read → InterruptedIOException; treat as end of stream
            try {
                p.inputStream.use { ins ->
                    while (true) {
                        val n = ins.read(buf); if (n < 0) break
                        val all = carry + buf.copyOf(n); val cut = LogTailer.completeUtf8Prefix(all)
                        carry = all.copyOfRange(cut, all.size); emit(String(all, 0, cut, Charsets.UTF_8))
                    }
                }
            } catch (_: java.io.IOException) {}
            if (carry.isNotEmpty()) emit(String(carry, Charsets.UTF_8))
        }
        val start = System.currentTimeMillis()
        while (true) {
            if (!p.isAlive) break
            // v1.3.4 (EXEC-04): the whole process tree is stopped and the reader wait is bounded (a child holding the pipe
            // no longer makes Stop hang)
            if (cancel.isCompleted) { val left = kill(p); withTimeoutOrNull(3000) { reader.join() }; reader.cancel(); return CmdResult("", "", null, "Cancelled" + treeNote(left)) }
            if (!keep && System.currentTimeMillis() - start > timeoutSec * 1000L) { val left = kill(p); withTimeoutOrNull(3000) { reader.join() }; reader.cancel(); return CmdResult("", "", null, "Timed out after ${timeoutSec}s" + treeNote(left)) }
            delay(200)
        }
        withTimeoutOrNull(3000) { reader.join() }
        return CmdResult("", "", p.exitValue())
    }

    private fun treeNote(left: Int) = if (left == 0) " (process killed)" else " ($left child process${if (left > 1) "es" else ""} could not be stopped)"

    /**
     * Stops proot and everything it started: the descendants are collected from /proc while proot is still their parent
     * (once it dies they are re-parented and lost), proot gets TERM (with --kill-on-exit it kills its tracees), then every
     * survivor gets KILL. Returns how many processes are still alive.
     */
    private suspend fun kill(p: Process): Int = withContext(Dispatchers.IO) {
        val pid = com.pocketagent.app.util.ProcTree.pidOf(p)
        val tree = HashSet<Int>()
        fun collect() { if (pid != null) tree += com.pocketagent.app.util.ProcTree.descendants(pid, com.pocketagent.app.util.ProcTree.snapshot()) }
        collect()
        p.destroy()
        repeat(20) { if (!p.isAlive) return@repeat; collect(); delay(100) }
        if (p.isAlive) { collect(); p.destroyForcibly() }
        val myPid = android.os.Process.myPid()
        tree.filter { it != myPid && File("/proc/$it").exists() }.forEach { runCatching { android.os.Process.killProcess(it) } }
        delay(200)
        tree.count { it != myPid && File("/proc/$it").exists() }
    }
}

/** Bundled proot + Alpine Linux rootfs. */
class BuiltinLinux(private val context: Context, private val projects: ProjectRepo) {
    private val libDir = File(context.applicationInfo.nativeLibraryDir)
    val proot = File(libDir, "libproot.so")
    val home = File(context.filesDir, "linux")
    val rootfs = File(home, "rootfs")
    private val marker = File(home, "installed.txt")

    val available: Boolean get() = proot.exists()
    val installed: Boolean get() = marker.exists() && File(rootfs, "bin/busybox").exists()
    val installedVersion: String? get() = if (marker.exists()) marker.readText().trim() else null
    val progress = MutableStateFlow<String?>(null)
    /** v1.3.4 (EXEC-07): one install / uninstall at a time; commands running in the rootfs right now. */
    private val installLock = kotlinx.coroutines.sync.Mutex()
    val activeRuns = AtomicInteger(0)

    fun sizeBytes(): Long = if (rootfs.exists()) rootfs.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0

    /**
     * v1.3.4 (EXEC-22): only the project the command belongs to is mounted (at /projects/<name>, the same path as before), not
     * every project; commands outside a project see no project folder. /sdcard stays mounted when shared storage is allowed.
     */
    fun binds(cwdHost: File? = null): List<Pair<String, String>> {
        val b = ArrayList<Pair<String, String>>()
        val root = projects.root.absoluteFile
        val project = cwdHost?.absoluteFile?.let { c -> generateSequence(c) { it.parentFile }.firstOrNull { it.parentFile == root } }
        if (project != null) b += project.absolutePath to "/projects/${project.name}"
        if (projects.sharedAccessGranted()) @Suppress("DEPRECATION") b += Environment.getExternalStorageDirectory().absolutePath to "/sdcard"
        return b
    }

    fun processBuilder(cmd: String, cwdHost: File?): ProcessBuilder {
        val binds = binds(cwdHost)
        val cwd = if (cwdHost == null) "/root" else PathMapper.toGuest(cwdHost.absolutePath, binds)
            ?: throw IllegalStateException("The folder ${cwdHost.absolutePath} is not reachable inside the built-in Linux (only /projects and /sdcard are mounted).")
        val tmp = File(context.cacheDir, "proot-tmp").apply { mkdirs() }
        val args = ArrayList<String>()
        args += proot.absolutePath
        args += listOf("--kill-on-exit", "--link2symlink", "-0", "-r", rootfs.absolutePath,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/dev/urandom:/dev/random", "-b", "${tmp.absolutePath}:/dev/shm")
        binds.forEach { (h, g) -> args += listOf("-b", "$h:$g") }
        args += listOf("-w", cwd, "/usr/bin/env", "-i", "HOME=/root", "USER=root", "LANG=C.UTF-8", "TERM=xterm-256color",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "/bin/sh", "-c", cmd)
        val pb = ProcessBuilder(args).directory(context.filesDir)
        val env = pb.environment()
        env["LD_LIBRARY_PATH"] = libDir.absolutePath
        env["PROOT_TMP_DIR"] = tmp.absolutePath
        File(libDir, "libproot-loader.so").takeIf { it.exists() }?.let { env["PROOT_LOADER"] = it.absolutePath }
        File(libDir, "libproot-loader32.so").takeIf { it.exists() }?.let { env["PROOT_LOADER_32"] = it.absolutePath }
        return pb
    }

    /**
     * Downloads and extracts the pinned Alpine minirootfs for this device. v1.3.4: one install at a time (a second caller waits
     * and then finds it installed), pinned version + SHA-256 checked fail-closed, symlink-safe extraction.
     */
    suspend fun install(onProgress: (String) -> Unit = {}) = installLock.withLock { withContext(Dispatchers.IO) {
        if (installed && installedVersion == AlpineReleases.PINNED_VERSION) return@withContext
        if (installed) { onProgress("Alpine $installedVersion already installed"); return@withContext }
        val say: (String) -> Unit = { progress.value = it; onProgress(it) }
        try {
            val abi = Build.SUPPORTED_ABIS.firstOrNull { AlpineReleases.archFor(it) != null } ?: error("Unsupported ABI ${Build.SUPPORTED_ABIS.joinToString()}")
            val arch = AlpineReleases.archFor(abi)!!
            val rel = AlpineReleases.pinned(arch) ?: error("No pinned Alpine release for $arch")
            val base = AlpineReleases.pinnedBaseUrl(arch)
            val tgz = File(context.cacheDir, rel.file)
            say("download ${rel.file}")
            val md = MessageDigest.getInstance("SHA-256")
            Http.execute(Request.Builder().url(base + rel.file).build()) { r ->
                check(r.isSuccessful) { "HTTP ${r.code}" }
                val body = r.body ?: error("empty response")
                val total = body.contentLength().takeIf { it > 0 } ?: rel.size ?: -1
                body.byteStream().use { ins -> tgz.outputStream().use { os ->
                    val buf = ByteArray(65536); var n = 0L; var lastPct = -1
                    while (true) { val k = ins.read(buf); if (k < 0) break; os.write(buf, 0, k); md.update(buf, 0, k); n += k
                        if (rel.size != null && n > rel.size * 2) error("download larger than expected")
                        if (total > 0) { val pct = (n * 100 / total).toInt(); if (pct / 10 != lastPct / 10) { lastPct = pct; say("download $pct%") } } }
                } }
            }
            val sum = md.digest().joinToString("") { "%02x".format(it) }
            if (!AlpineReleases.verify(rel, sum)) { tgz.delete(); error("SHA-256 mismatch for ${rel.file} (expected ${rel.sha256}, got $sum): download refused") }
            say("extract")
            val tmp = File(home, "rootfs.tmp"); tmp.deleteRecursively(); home.mkdirs()
            tgz.inputStream().use { TarExtractor.extractTarGz(it, tmp) { st -> say("extract ${st.files} files") } }
            File(tmp, "etc/resolv.conf").apply { delete(); writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n") }
            File(tmp, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
            File(tmp, "root").mkdirs(); File(tmp, "tmp").mkdirs()
            rootfs.deleteRecursively(); check(tmp.renameTo(rootfs)) { "rename failed" }
            tgz.delete()
            marker.writeText(rel.version)
            say("Alpine ${rel.version} ready")
        } finally { progress.value = null }
    } }

    /** v1.3.4 (EXEC-07): not while a command runs inside it or an install is in progress. Returns false when refused. */
    suspend fun uninstall(): Boolean = installLock.withLock {
        if (activeRuns.get() > 0) return@withLock false
        withContext(Dispatchers.IO) { marker.delete(); rootfs.deleteRecursively() }
        true
    }
}
