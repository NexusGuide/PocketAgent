package com.pocketagent.app.util

/** One frame of a stack trace that points into the project (project-relative path, 1-based line). */
data class StackFrame(val path: String, val line: Int, val function: String? = null)

/**
 * v1.2 agent-assisted debugging (no breakpoints): run a file, find the stack trace in its output and map it to
 * file:line in the project, innermost (most relevant) frame first. Python, Node/JS/TS, Java/Kotlin, Go, Rust, Dart.
 */
object StackTraces {
    private val py = Regex("^\\s*File \"([^\"]+)\", line (\\d+)(?:, in (\\S+))?")
    private val node = Regex("^\\s*at (?:(.+?) \\()?(?:file://)?([^()\\s]+?\\.(?:m?js|cjs|ts|tsx|jsx)):(\\d+):(\\d+)\\)?\\s*$")
    private val jvm = Regex("^\\s*at ([\\w.$<>]+)\\(([\\w$]+\\.(?:java|kt|kts|scala)):(\\d+)\\)")
    private val go = Regex("^\\s+(/?[^\\s:]+\\.go):(\\d+)(?: \\+0x[0-9a-f]+)?\\s*$")
    private val rust = Regex("^\\s*(?:at |--> )?((?:\\./)?(?:src|tests|examples)/[^\\s:]+\\.rs):(\\d+)(?::\\d+)?")
    private val dart = Regex("^#\\d+\\s+(\\S+) \\((?:file://)?([^()]+?\\.dart):(\\d+)(?::\\d+)?\\)")

    /** Command that runs [relPath] (by extension), or null. */
    fun runCommand(relPath: String): String? {
        val q = ShellQuoteLite.q(relPath)
        return when (relPath.substringAfterLast('.', "").lowercase()) {
            "py" -> "python3 -X faulthandler $q"
            "js", "mjs", "cjs" -> "node --enable-source-maps $q"
            "ts" -> "npx --yes tsx $q"
            "sh", "bash" -> "bash -x $q"
            "rb" -> "ruby $q"
            "go" -> "go run $q"
            "dart" -> "dart run $q"
            "kts" -> "kotlinc -script $q"
            "java" -> "java $q"
            else -> null
        }
    }

    fun parse(output: String, projectRoot: String? = null, max: Int = 30): List<StackFrame> {
        val out = ArrayList<StackFrame>()
        var pyBlock = false
        for (raw in Ansi(output).lines()) {
            val l = raw.trimEnd()
            py.find(l)?.let { m -> pyBlock = true; add(out, m.groupValues[1], m.groupValues[2], m.groupValues[3].ifEmpty { null }, projectRoot); return@let }
            node.find(l)?.let { m -> add(out, m.groupValues[2], m.groupValues[3], m.groupValues[1].ifEmpty { null }, projectRoot) }
            jvm.find(l)?.let { m -> add(out, m.groupValues[2], m.groupValues[3], m.groupValues[1], projectRoot, jvmFile = true) }
            go.find(l)?.let { m -> add(out, m.groupValues[1], m.groupValues[2], null, projectRoot) }
            rust.find(l)?.let { m -> add(out, m.groupValues[1], m.groupValues[2], null, projectRoot) }
            dart.find(l)?.let { m -> add(out, m.groupValues[2], m.groupValues[3], m.groupValues[1], projectRoot) }
        }
        // Python prints the innermost frame last; the others innermost first
        val frames = if (pyBlock) out.reversed() else out
        return frames.filterNot { isLibrary(it.path) }.distinct().take(max)
    }

    private fun add(out: MutableList<StackFrame>, path: String, line: String, fn: String?, root: String?, jvmFile: Boolean = false) {
        val n = line.toIntOrNull() ?: return
        val p = DiagnosticsParser.rel(path, root)
        out += StackFrame(if (jvmFile) p else p, n, fn)
    }

    private fun isLibrary(p: String) = p.startsWith("<") || p.contains("node_modules/") || p.contains("site-packages/") || p.contains("/usr/lib/") ||
        p.startsWith("internal/") || p.startsWith("node:") || p.contains("/rustc/") || p.contains("/.cargo/registry/") || p.startsWith("/data/data/com.termux/files/usr/")

    private object ShellQuoteLite { fun q(s: String) = "'" + s.replace("'", "'\\''") + "'" }
    private fun Ansi(s: String) = com.pocketagent.app.exec.Ansi.strip(s)
}
