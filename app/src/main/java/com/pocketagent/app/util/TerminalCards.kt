package com.pocketagent.app.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

// Pure logic behind the chat's terminal / file / step-group cards (unit-tested in TermuxBgTest).

/** The command a tool step ran, cleaned for display: no `cmd=` prefix, no JSON quotes or escaped backslashes. */
object CommandDisplay {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cmdField = Regex("\"(?:cmd|command)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")

    /** Tools shown as terminal cards. */
    val TERMINAL_TOOLS = setOf("run_command", "run_diagnostics", "install_package")

    fun clean(raw: String): String {
        var s = raw.trim()
        s = s.replace(Regex("^(cmd|command)\\s*[=:]\\s*"), "")
        if (s.length >= 2 && ((s.startsWith('"') && s.endsWith('"')) || (s.startsWith('\'') && s.endsWith('\'') && s.count { it == '\'' } == 2))) s = s.substring(1, s.length - 1)
        // JSON-style escapes that leaked into the text (\" \\ \n \t)
        if (s.contains('\\')) s = unescape(s)
        return s.trim()
    }

    private fun unescape(s: String): String {
        val sb = StringBuilder(s.length); var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    '"' -> { sb.append('"'); i += 2; continue }
                    '\\' -> { sb.append('\\'); i += 2; continue }
                    'n' -> { sb.append('\n'); i += 2; continue }
                    't' -> { sb.append('\t'); i += 2; continue }
                    '/' -> { sb.append('/'); i += 2; continue }
                    else -> { sb.append(c).append(n); i += 2; continue }
                }
            }
            sb.append(c); i++
        }
        return sb.toString()
    }

    /** Command line of a terminal tool call from its JSON arguments; [diagnostics] is the configured diagnostics command. */
    fun fromToolArgs(toolName: String?, argsJson: String?, diagnostics: String? = null): String? {
        val o = argsJson?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
        fun str(k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull
        return when (toolName) {
            "run_command" -> (str("cmd") ?: str("command") ?: argsJson?.let { a -> cmdField.find(a)?.groupValues?.get(1) })?.let { clean(it) }
            "install_package" -> when (val n = o?.get("names")) {
                is JsonArray -> n.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                is JsonPrimitive -> n.contentOrNull?.split(Regex("[\\s,]+"))
                else -> null
            }?.filter { it.isNotBlank() }?.let { "pkg install " + it.joinToString(" ") }
            "run_diagnostics" -> diagnostics?.let { clean(it) }
            else -> null
        }
    }

    /** Short "key: value" summary of other tools' arguments (values unescaped, never `k=` JSON dumps). */
    fun argsSummary(argsJson: String?, max: Int = 60): String {
        val o = argsJson?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return ""
        return o.entries.joinToString("  ") { (k, v) ->
            val t = when (v) { is JsonPrimitive -> v.contentOrNull ?: ""; is JsonArray -> v.joinToString(" ") { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }; else -> v.toString() }
            if (o.size == 1) t.replace('\n', ' ') else "$k: " + t.replace('\n', ' ')
        }.let { if (it.length > max) it.take(max - 1) + "…" else it }
    }
}

/** A finished terminal step parsed from the tool result text ([com.pocketagent.app.termux.CmdResult.render]). */
data class TerminalResult(
    val exitCode: Int?, val error: String?, val durationMs: Long?, val stdout: String, val stderr: String, val declined: Boolean = false,
) {
    val ok get() = error == null && !declined && (exitCode == null || exitCode == 0)
    /** Output to show: stdout then stderr, never the "exit code:" / "--- stdout ---" scaffolding. */
    val output: String get() = listOf(stdout, stderr).filter { it.isNotBlank() }.joinToString("\n").trimEnd()

    companion object {
        private val exitRe = Regex("^exit code: (-?\\d+)\\s*$")
        private val durRe = Regex("^duration: (\\d+) ms\\s*$")

        fun parse(content: String, isError: Boolean = false): TerminalResult {
            if (isError && content.startsWith("User declined")) return TerminalResult(null, null, null, "", "", declined = true)
            var exit: Int? = null; var err: String? = null; var dur: Long? = null
            val out = StringBuilder(); val errOut = StringBuilder()
            var section = 0 // 0 header, 1 stdout, 2 stderr
            var sawHeader = false
            for (line in content.lines()) {
                when {
                    line == "--- stdout ---" -> { section = 1; sawHeader = true }
                    line == "--- stderr ---" -> { section = 2; sawHeader = true }
                    section == 0 && line.startsWith("ERROR: ") -> { err = line.removePrefix("ERROR: "); sawHeader = true }
                    section == 0 && exitRe.matches(line) -> { exit = exitRe.find(line)!!.groupValues[1].toInt(); sawHeader = true }
                    section == 0 && durRe.matches(line) -> { dur = durRe.find(line)!!.groupValues[1].toLong(); sawHeader = true }
                    section == 0 && line == "(no output)" -> sawHeader = true
                    section == 2 -> errOut.appendLine(line)
                    else -> out.appendLine(line)
                }
            }
            // a plain message (e.g. "Command execution is unavailable.") is the error itself
            if (!sawHeader && isError) return TerminalResult(null, content.trim(), null, "", "")
            return TerminalResult(exit, err, dur, out.toString().trimEnd('\n'), errOut.toString().trimEnd('\n'))
        }

        fun formatDuration(ms: Long): String = when {
            ms < 1000 -> "$ms ms"
            ms < 60_000 -> String.format(java.util.Locale.US, "%.1f s", ms / 1000.0)
            else -> "${ms / 60_000}m " + String.format(java.util.Locale.US, "%02ds", (ms / 1000) % 60)
        }
    }
}

/** Groups consecutive tool steps so the chat shows "N steps" (expandable) instead of a long list of cards. */
object StepGrouping {
    sealed class Item<T> {
        abstract val key: Any
        data class Single<T>(val item: T, override val key: Any) : Item<T>()
        data class Group<T>(val items: List<T>, override val key: Any) : Item<T>()
    }

    /** Runs of ≥ [minRun] consecutive items with [isStep] become one Group; everything else stays Single. */
    fun <T> group(items: List<T>, minRun: Int = 2, key: (T) -> Any, isStep: (T) -> Boolean): List<Item<T>> {
        val out = ArrayList<Item<T>>()
        var run = ArrayList<T>()
        fun flush() {
            if (run.size >= minRun) out += Item.Group(run.toList(), "g-" + key(run.first()))
            else run.forEach { out += Item.Single(it, key(it)) }
            run = ArrayList()
        }
        for (it in items) if (isStep(it)) run += it else { flush(); out += Item.Single(it, key(it)) }
        flush()
        return out
    }
}

/** Apply is offered only for real code blocks that name a target file (not for shell, output, logs or prose). */
object ApplyRules {
    private val notCode = setOf("text", "txt", "plain", "plaintext", "output", "console", "terminal", "log", "logs", "sh-session", "shell-session",
        "bash", "sh", "shell", "zsh", "fish", "powershell", "ps", "cmd", "bat", "diff", "patch", "md", "markdown", "mermaid", "tree", "ansi")

    fun eligible(lang: String?, path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val l = lang?.trim()?.lowercase().orEmpty()
        if (l in notCode) return false
        val file = path.substringAfterLast('/')
        // a target must look like a file (has an extension or is a known extension-less file)
        return file.contains('.') || file in setOf("Dockerfile", "Makefile", "Gemfile", "Procfile", "Jenkinsfile")
    }
}

/** Compact card data for file-reading tools. */
data class FileStep(val path: String, val lines: Int?, val range: String?) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val FILE_TOOLS = setOf("read_file", "list_dir")

        fun from(toolName: String?, argsJson: String?, content: String): FileStep? {
            if (toolName !in FILE_TOOLS) return null
            val o = argsJson?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
            fun s(k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull
            val path = s("path")?.ifBlank { null } ?: "."
            val a = s("start_line"); val b = s("end_line")
            val range = if (a != null || b != null) "${a ?: 1}–${b ?: "…"}" else null
            val lines = if (toolName == "read_file" && content.isNotEmpty()) content.trimEnd('\n').count { it == '\n' } + 1 else null
            return FileStep(path, lines, range)
        }
    }
}
