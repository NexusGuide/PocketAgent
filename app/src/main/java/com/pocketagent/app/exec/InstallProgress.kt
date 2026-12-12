package com.pocketagent.app.exec

import com.pocketagent.app.data.AppJson
import kotlinx.serialization.Serializable

// Pure state + parsing for the dev-tools installer (unit-tested in TermuxBgTest).

/** One package on the "Dev tools" install screen. */
@Serializable
data class PkgState(
    val name: String,
    /** pending | queued | installing | done | installed (was already there) | failed */
    val status: String = PENDING,
    val percent: Int = 0,
    val error: String? = null,
) {
    val ticked get() = status == DONE || status == INSTALLED
    companion object {
        const val PENDING = "pending"; const val QUEUED = "queued"; const val INSTALLING = "installing"
        const val DONE = "done"; const val INSTALLED = "installed"; const val FAILED = "failed"
    }
}

/**
 * The installer's whole state. Lives in [ToolInstaller] (app scope, not the composable) and is persisted as JSON,
 * so leaving the screen or a process restart does not lose ticks, percentages or the log.
 */
@Serializable
data class InstallSession(
    val engine: String = "termux",                 // termux | builtin
    val packages: List<PkgState> = emptyList(),
    val running: Boolean = false,
    /** "update" while the package index is refreshed, else the package being installed */
    val phase: String? = null,
    val detecting: Boolean = false,
    val lastDetect: Long = 0,
    val log: String = "",
    val updatedAt: Long = 0,
    /** v1.2: the preflight / engine failure that stopped the install (one card instead of N red rows) */
    val blocker: String? = null,
) {
    fun pkg(name: String) = packages.firstOrNull { it.name == name }
    val overallPercent: Int get() {
        val active = packages.filter { it.status != PkgState.PENDING }
        if (active.isEmpty()) return 0
        return active.sumOf { if (it.ticked) 100 else it.percent } / active.size
    }

    fun withPackages(names: List<String>): InstallSession {
        val known = packages.associateBy { it.name }
        return copy(packages = names.map { known[it] ?: PkgState(it) })
    }

    fun update(name: String, f: (PkgState) -> PkgState) = copy(packages = packages.map { if (it.name == name) f(it) else it })

    /** Selected packages start: already-installed ones keep their tick, the rest are queued at 0 %. */
    fun queue(selected: List<String>) = copy(running = true, phase = null, packages = packages.map {
        if (it.name in selected && !it.ticked) it.copy(status = PkgState.QUEUED, percent = 0, error = null) else it
    })

    /** Back to "not started" (preflight failed: nothing was attempted). */
    fun unqueue() = copy(running = false, phase = null, packages = packages.map { if (it.status == PkgState.QUEUED || it.status == PkgState.INSTALLING) it.copy(status = PkgState.PENDING, percent = 0, error = null) else it })

    fun started(name: String) = update(name) { it.copy(status = PkgState.INSTALLING, percent = maxOf(it.percent, 1), error = null) }

    /** Progress only moves forward (apt prints several phases; a late lower number must not make the bar jump back). */
    fun progress(name: String, p: Int) = update(name) { if (it.status == PkgState.INSTALLING) it.copy(percent = p.coerceIn(it.percent, 99)) else it }

    fun finished(name: String, ok: Boolean, error: String? = null) = update(name) {
        if (ok) it.copy(status = PkgState.DONE, percent = 100, error = null) else it.copy(status = PkgState.FAILED, error = error ?: "failed")
    }

    /** Result of the "already installed?" probe: ticks installed packages; a package that disappeared loses its tick. */
    fun detected(installed: Set<String>, now: Long) = copy(detecting = false, lastDetect = now, packages = packages.map {
        when {
            it.name in installed && it.status != PkgState.INSTALLING && it.status != PkgState.QUEUED -> it.copy(status = if (it.status == PkgState.DONE) PkgState.DONE else PkgState.INSTALLED, percent = 100, error = null)
            it.name !in installed && it.ticked -> it.copy(status = PkgState.PENDING, percent = 0)
            else -> it
        }
    })

    /** After a process restart nothing is running any more: interrupted packages become failed (retryable). */
    fun afterRestart() = if (!running && packages.none { it.status == PkgState.INSTALLING || it.status == PkgState.QUEUED }) copy(detecting = false) else copy(
        running = false, phase = null, detecting = false,
        packages = packages.map { if (it.status == PkgState.INSTALLING || it.status == PkgState.QUEUED) it.copy(status = PkgState.FAILED, error = INTERRUPTED) else it },
    )

    fun appendLog(s: String, max: Int = 120_000): InstallSession {
        val n = log + s
        return copy(log = if (n.length > max) LogText.tailLines(n, max) else n)
    }

    fun encode(): String = AppJson.encodeToString(serializer(), copy(log = LogText.tailLines(log, 40_000)))

    companion object {
        const val INTERRUPTED = "interrupted (the app was closed)"
        fun decode(s: String?): InstallSession? = s?.let { runCatching { AppJson.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

/**
 * Per-package percentage from package-manager output.
 * Termux/apt: commands run with `-o APT::Status-Fd=1`, which prints machine-readable lines:
 *   dlstatus:<n>:<percent>:<text>  (download → mapped to 0–50 %)
 *   pmstatus:<pkg>:<percent>:<text> (unpack/configure → 50–100 %)
 * Plain apt/apk lines are mapped to coarse phases as a fallback; apk's "(i/n) Installing x" gives i/n.
 */
object InstallOutput {
    private val status = Regex("^(dlstatus|pmstatus):[^:]*:([0-9.]+):")
    private val apk = Regex("^\\((\\d+)/(\\d+)\\)\\s+(Installing|Upgrading|Purging)")

    fun percent(line: String): Int? {
        val l = line.trim()
        status.find(l)?.let { m ->
            val p = m.groupValues[2].toDoubleOrNull() ?: return null
            return if (m.groupValues[1] == "dlstatus") (p / 2).toInt().coerceIn(0, 50) else (50 + p / 2).toInt().coerceIn(50, 99)
        }
        apk.find(l)?.let { m ->
            val i = m.groupValues[1].toInt(); val n = m.groupValues[2].toInt().coerceAtLeast(1)
            return (i * 100 / n).coerceIn(1, 99)
        }
        return when {
            l.startsWith("Reading package lists") -> 3
            l.startsWith("Building dependency tree") -> 5
            l.startsWith("Need to get") -> 8
            l.startsWith("Get:") -> 20
            l.startsWith("Fetched ") -> 50
            l.startsWith("Selecting previously unselected") -> 55
            l.startsWith("Unpacking ") -> 65
            l.startsWith("Setting up ") -> 85
            l.startsWith("Processing triggers") -> 95
            else -> null
        }
    }

    private val pm = Regex("^pmstatus:([^:]+):([0-9.]+):")
    private val settingUp = Regex("^Setting up ([A-Za-z0-9+._-]+)[: ]")

    /** Per-package progress of a batch install: "pmstatus:git:42.8:…" → ("git", 71). */
    fun pmPackage(line: String): Pair<String, Int>? = pm.find(line.trim())?.let { m ->
        val p = m.groupValues[2].toDoubleOrNull() ?: return null
        m.groupValues[1].substringBefore(':') to (50 + p / 2).toInt().coerceIn(50, 99)
    }

    /** "Setting up git (2.47.1) ..." → "git" (that package is installed). */
    fun setUp(line: String): String? = settingUp.find(line.trim())?.groupValues?.get(1)?.substringBefore(':')

    /** Machine-readable status lines are not shown in the log. */
    fun isNoise(line: String) = status.containsMatchIn(line.trim())

    /** True when apt/apk said the package is already present ("x is already the newest version"). */
    fun alreadyInstalled(line: String) = line.contains("is already the newest version")
}

/** Probe scripts for "which dev tools are already installed" and parsing of their output. */
object PackageDetect {
    const val MARK = "PA_INSTALLED "

    /** Termux: dpkg knows the package. Also accepts the tool on PATH (installed some other way). */
    fun termuxScript(names: List<String>): String = PackageCommands.validate(names).joinToString("; ") { n ->
        "if dpkg -s $n >/dev/null 2>&1; then echo '$MARK$n'; fi"
    }

    /** Alpine: a Termux name counts as installed when every mapped apk package is installed. */
    fun alpineScript(names: List<String>): String = PackageCommands.validate(names).joinToString("; ") { n ->
        val apks = PackageCommands.toAlpine(listOf(n)).joinToString(" ")
        "if apk info -e $apks >/dev/null 2>&1; then echo '$MARK$n'; fi"
    }

    fun parse(output: String): Set<String> = output.lineSequence().map { com.pocketagent.app.exec.Ansi.strip(it).trim() }
        .filter { it.startsWith(MARK) }.map { it.removePrefix(MARK).trim() }.filter { it.isNotEmpty() }.toSet()
}

/** Log helpers: keep whole lines (never start the visible log in the middle of a line). */
object LogText {
    /** The last ≤ [max] chars of [s], cut at a line start; a single over-long last line is kept whole. */
    fun tailLines(s: String, max: Int): String {
        if (s.length <= max) return s
        val start = s.length - max
        if (start > 0 && s[start - 1] == '\n') return s.substring(start)
        val nl = s.indexOf('\n', start)
        return if (nl < 0 || nl == s.length - 1) s.substring(s.lastIndexOf('\n', s.length - 2) + 1) else s.substring(nl + 1)
    }

    /** Splits streamed chunks into complete lines; the incomplete rest is carried to the next call. */
    class LineSplitter {
        private val carry = StringBuilder()
        fun feed(chunk: String): List<String> {
            carry.append(chunk)
            val out = ArrayList<String>()
            while (true) {
                val i = carry.indexOf("\n"); if (i < 0) break
                out += carry.substring(0, i).trimEnd('\r'); carry.delete(0, i + 1)
            }
            // apt redraws progress with \r: treat the last \r-segment as a line too
            return out
        }
        fun flush(): String? = carry.toString().takeIf { it.isNotEmpty() }?.also { carry.setLength(0) }
    }
}
