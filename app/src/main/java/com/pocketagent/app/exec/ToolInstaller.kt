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

    /** Installs [selected] one after another (index refreshed first). */
    fun install(selected: List<String>) {
        val engine = exec.activeEngine() ?: return
        if (_state.value.running) return
        val todo = PackageCommands.DEV_TOOLS.filter { it in selected }
        if (todo.isEmpty()) return
        cancelled = false
        set({ it.copy(engine = engineKey(engine), log = "").queue(todo).copy(phase = "update") }, save = true)
        job = scope.launch {
            try {
                val upd = if (engine == EngineKind.BUILTIN) "apk update" else "export DEBIAN_FRONTEND=noninteractive; pkg update -y -o Dpkg::Options::=--force-confnew"
                runStep(engine, upd, null)
                for (name in todo) {
                    if (cancelled) break
                    if (_state.value.pkg(name)?.ticked == true) continue
                    set({ it.copy(phase = name).started(name) }, save = true)
                    val cmd = if (engine == EngineKind.BUILTIN) PackageCommands.alpine(PackageCommands.toAlpine(listOf(name)))
                        else PackageCommands.termux(listOf(name)).replace("pkg install -y", "pkg install -y -o APT::Status-Fd=1")
                    val r = runStep(engine, cmd, name)
                    when {
                        cancelled -> set({ it.finished(name, false, "cancelled") }, save = true)
                        r?.ok == true -> set({ it.finished(name, true) }, save = true)
                        else -> set({ it.finished(name, false, r?.error ?: r?.exitCode?.let { c -> "exit $c" }) }, save = true)
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    set({ s -> s.copy(running = false, phase = null, packages = s.packages.map { if (it.status == PkgState.QUEUED) it.copy(status = PkgState.PENDING) else it }) }, save = true)
                }
            }
        }
    }

    private suspend fun runStep(engine: EngineKind, cmd: String, pkg: String?): com.pocketagent.app.termux.CmdResult? {
        val split = LogText.LineSplitter()
        set({ it.appendLog("$ " + cmd.substringAfter("export DEBIAN_FRONTEND=noninteractive; ") + "\n") })
        fun handle(line: String) {
            if (pkg != null) InstallOutput.percent(line)?.let { p -> set({ it.progress(pkg, p) }) }
            if (!InstallOutput.isNoise(line)) set({ it.appendLog(line + "\n") })
        }
        val (_, r) = exec.run(null, cmd, null, 1800, source = "setup", engine = engine, onStart = { currentRun = it }) { chunk -> split.feed(chunk).forEach(::handle) }
        split.flush()?.let(::handle)
        currentRun = null
        // RUN_COMMAND failures (no output at all) still belong in the log
        if (r.error != null) set({ it.appendLog("✗ " + r.error + "\n") })
        return r
    }

    fun cancel() { cancelled = true; currentRun?.let { exec.stop(it) } }

    fun clearLog() = set({ it.copy(log = "") }, save = true)
}
