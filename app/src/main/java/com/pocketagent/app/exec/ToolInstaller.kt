package com.pocketagent.app.exec

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Dev-tools installer with per-package progress. Runs in [ExecManager]'s app-wide scope, so the install keeps
 * going (and its state stays visible) when the user leaves the screen; the state is also saved to disk.
 * Packages are installed one by one, each with its own percentage and tick.
 */
class ToolInstaller(private val exec: ExecManager, private val stateFile: File) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.pocketagent.app.util.AppErrors.handler)
    private val _state = MutableStateFlow(
        (InstallSession.decode(runCatching { stateFile.readText() }.getOrNull()) ?: InstallSession()).afterRestart()
            .withPackages(PackageCommands.DEV_TOOLS))
    val state: StateFlow<InstallSession> = _state.asStateFlow()
    private var job: Job? = null
    @Volatile private var currentRun: String? = null
    @Volatile private var cancelled = false

    @Synchronized private fun set(f: (InstallSession) -> InstallSession, save: Boolean = false) {
        _state.value = f(_state.value).copy(updatedAt = System.currentTimeMillis())
        if (save) persist()
    }

    private fun persist() { runCatching { stateFile.parentFile?.mkdirs(); stateFile.writeText(_state.value.encode()) } }

    private fun engineKey(e: EngineKind?) = if (e == EngineKind.BUILTIN) "builtin" else "termux"

    /** Quietly checks which dev tools are already installed and ticks them (called when the screen opens). */
    fun detect(force: Boolean = false) {
        val engine = exec.activeEngine() ?: return
        val s = _state.value
        if (s.running || s.detecting) return
        if (!force && s.engine == engineKey(engine) && System.currentTimeMillis() - s.lastDetect < 20_000) return
        set({ it.copy(detecting = true, engine = engineKey(engine)) })
        scope.launch {
            val names = PackageCommands.DEV_TOOLS
            val script = if (engine == EngineKind.BUILTIN) PackageDetect.alpineScript(names) else PackageDetect.termuxScript(names)
            val r = try { exec.run(null, script, null, 60, source = "setup-check", engine = engine).second } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (r == null || (r.error != null && r.exitCode == null)) { set({ it.copy(detecting = false) }); return@launch }
            val installed = PackageDetect.parse(r.stdout + "\n" + r.stderr)
            set({ it.detected(installed, System.currentTimeMillis()) }, save = true)
        }
    }

    /**
     * v1.2: one preflight first (if Termux cannot run anything, show ONE clear card instead of N failed rows), then the
     * index update and ONE batch `pkg install -y a b c…` with live output; per-package ticks come from apt's status lines,
     * and a final detect pass settles what really got installed. [engineOverride] = install in the built-in Linux instead.
     */
    fun install(selected: List<String>, engineOverride: EngineKind? = null) {
        val engine = engineOverride ?: exec.activeEngine() ?: return
        if (_state.value.running) return
        val todo = PackageCommands.DEV_TOOLS.filter { it in selected }.filter { _state.value.pkg(it)?.ticked != true }
        if (todo.isEmpty()) return
        cancelled = false
        set({ it.copy(engine = engineKey(engine), log = "", blocker = null).queue(todo).copy(phase = "preflight") }, save = true)
        job = scope.launch {
            try {
                // 1) preflight
                val pre = runStep(engine, "echo pocket-agent-ok", null, timeout = 45)
                if (cancelled) return@launch
                if (pre == null || pre.error != null || !(pre.stdout + pre.stderr + _state.value.log).contains("pocket-agent-ok")) {
                    val why = pre?.error ?: pre?.exitCode?.let { "exit $it" } ?: "no result"
                    set({ it.unqueue().copy(blocker = why) }, save = true)
                    return@launch
                }
                // 2) index
                set({ it.copy(phase = "update") })
                val upd = if (engine == EngineKind.BUILTIN) "apk update" else "export DEBIAN_FRONTEND=noninteractive; pkg update -y -o Dpkg::Options::=--force-confnew"
                val u = runStep(engine, upd, null)
                if (cancelled) return@launch
                if (u?.error != null && com.pocketagent.app.termux.TermuxIssues.detect(u.error) != null) { set({ it.unqueue().copy(blocker = u.error) }, save = true); return@launch }
                // 3) one batch install
                todo.forEach { n -> set({ it.started(n) }) }
                set({ it.copy(phase = todo.joinToString(" ")) }, save = true)
                val cmd = if (engine == EngineKind.BUILTIN) PackageCommands.alpine(PackageCommands.toAlpine(todo))
                    else PackageCommands.termux(todo).replace("pkg install -y", "pkg install -y -o APT::Status-Fd=1")
                val r = runStep(engine, cmd, null, batch = todo.toSet())
                if (cancelled) { todo.forEach { n -> if (_state.value.pkg(n)?.ticked != true) set({ it.finished(n, false, "cancelled") }) }; return@launch }
                if (r?.ok == true) { todo.forEach { n -> if (_state.value.pkg(n)?.ticked != true) set({ it.finished(n, true) }) } }
                else {
                    // settle with a detect pass: what is installed now gets its tick, the rest fails with the real error
                    val script = if (engine == EngineKind.BUILTIN) PackageDetect.alpineScript(todo) else PackageDetect.termuxScript(todo)
                    val d = try { exec.run(null, script, null, 60, source = "setup-check", engine = engine).second } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                    val installed = d?.let { PackageDetect.parse(it.stdout + "\n" + it.stderr) } ?: emptySet()
                    val err = r?.error ?: r?.exitCode?.let { c -> "exit $c" } ?: "failed"
                    todo.forEach { n -> if (_state.value.pkg(n)?.ticked != true) set({ it.finished(n, n in installed, if (n in installed) null else err) }) }
                    if (r?.error != null && com.pocketagent.app.termux.TermuxIssues.detect(r.error) != null) set({ it.copy(blocker = r.error) })
                }
            } finally {
                withContext(NonCancellable) {
                    set({ s -> s.copy(running = false, phase = null, packages = s.packages.map { if (it.status == PkgState.QUEUED) it.copy(status = PkgState.PENDING) else it }) }, save = true)
                }
            }
        }
    }

    fun dismissBlocker() = set({ it.copy(blocker = null) }, save = true)

    private suspend fun runStep(engine: EngineKind, cmd: String, pkg: String?, batch: Set<String> = emptySet(), timeout: Int = 1800): com.pocketagent.app.termux.CmdResult? {
        val split = LogText.LineSplitter()
        set({ it.appendLog("$ " + cmd.substringAfter("export DEBIAN_FRONTEND=noninteractive; ") + "\n") })
        fun handle(line: String) {
            if (pkg != null) InstallOutput.percent(line)?.let { p -> set({ it.progress(pkg, p) }) }
            if (batch.isNotEmpty()) {
                InstallOutput.pmPackage(line)?.let { (n, p) -> if (n in batch) set({ it.progress(n, p) }) }
                InstallOutput.percent(line)?.takeIf { line.startsWith("dlstatus") }?.let { p -> batch.forEach { n -> set({ it.progress(n, p) }) } }
                InstallOutput.setUp(line)?.let { n -> if (n in batch) set({ it.finished(n, true) }, save = true) }
            }
            if (!InstallOutput.isNoise(line)) set({ it.appendLog(line + "\n") })
        }
        val (_, r) = exec.run(null, cmd, null, timeout, source = "setup", engine = engine, onStart = { currentRun = it }) { chunk -> split.feed(chunk).forEach(::handle) }
        split.flush()?.let(::handle)
        currentRun = null
        // RUN_COMMAND failures (no output at all) still belong in the log
        if (r.error != null) set({ it.appendLog("✗ " + r.error + "\n") })
        return r
    }

    fun cancel() { cancelled = true; currentRun?.let { exec.stop(it) } }

    fun clearLog() = set({ it.copy(log = "") }, save = true)
}
