package com.pocketagent.app.util

import com.pocketagent.app.exec.Ansi

/** One compiler / linter / test problem, with a project-relative path. Lines/columns are 1-based. */
data class Diagnostic(val path: String, val line: Int, val column: Int?, val severity: Severity, val message: String, val source: String = "") {
    enum class Severity { ERROR, WARNING, INFO }
}

/**
 * Parses diagnostics out of raw build output (pure, unit-tested). Recognised formats:
 *  - GCC/Clang/Go/ESLint-unix/Swift/Ruff/mypy:  path:line[:col]: [error|warning|note]: message
 *  - Kotlin (kotlinc / Gradle):                e: file:///abs/Foo.kt:12:5 message   ·   w: /abs/Foo.kt: (12, 5): message
 *  - TypeScript (tsc):                          src/a.ts(12,5): error TS2322: message
 *  - Rust (rustc/cargo):                        error[E0308]: message  ⏎  --> src/main.rs:12:5
 *  - Java (javac):                              Foo.java:12: error: message
 *  - Python tracebacks:                         File "x.py", line 12, in f   (+ the last "XxxError: msg" line)
 *  - Dart/Flutter analyze:                      error • message • lib/a.dart:12:5 • code
 * Paths are made relative to [projectRoot] when absolute; duplicates are removed.
 */
object DiagnosticsParser {
    private val kotlin1 = Regex("^([ewi]): (?:file://)?(/?[^:\\s]+\\.kts?):(\\d+):(\\d+):? (.+)$")
    private val kotlin2 = Regex("^([ewi]): (/?[^:\\s]+\\.kts?): \\((\\d+), (\\d+)\\): (.+)$")
    private val tsc = Regex("^(.+?\\.[A-Za-z]{1,5})\\((\\d+),(\\d+)\\): (error|warning|info) (\\w+\\d*: )?(.+)$")
    private val rustHead = Regex("^(error|warning)(\\[\\w+\\])?: (.+)$")
    private val rustLoc = Regex("^\\s*--> (.+?):(\\d+):(\\d+)$")
    private val dart = Regex("^\\s*(error|warning|info) • (.+?) • (.+?):(\\d+):(\\d+) • (\\S+)$")
    private val pyFile = Regex("^\\s*File \"(.+?)\", line (\\d+)")
    private val pyErr = Regex("^([A-Za-z_][\\w.]*(?:Error|Exception|Warning)): (.*)$")
    private val gcc = Regex("^(\\.{0,2}/?[^\\s:()][^:()]*?\\.[A-Za-z0-9]{1,6}):(\\d+)(?::(\\d+))?:\\s*(?:(fatal error|error|warning|note|info|E\\d+|W\\d+|F\\d+)\\s*:?\\s*)?(.+)$")

    fun parse(output: String, projectRoot: String? = null, max: Int = 500): List<Diagnostic> {
        val out = LinkedHashMap<String, Diagnostic>()
        fun add(d: Diagnostic) { if (out.size < max) out.putIfAbsent("${d.path}:${d.line}:${d.column}:${d.message}", d) }
        val lines = Ansi.strip(output).replace("\r\n", "\n").lines()
        var pendingRust: Pair<Diagnostic.Severity, String>? = null
        var pyLast: Pair<String, Int>? = null
        for (raw in lines) {
            val line = raw.trimEnd()
            if (line.isBlank()) continue
            var m = kotlin1.find(line) ?: kotlin2.find(line)
            if (m != null) { add(Diagnostic(rel(m.groupValues[2], projectRoot), m.groupValues[3].toInt(), m.groupValues[4].toInt(), sevLetter(m.groupValues[1]), m.groupValues[5].trim(), "kotlin")); continue }
            m = tsc.find(line)
            if (m != null) { add(Diagnostic(rel(m.groupValues[1], projectRoot), m.groupValues[2].toInt(), m.groupValues[3].toInt(), sevWord(m.groupValues[4]), (m.groupValues[5] + m.groupValues[6]).trim(), "tsc")); continue }
            m = dart.find(line)
            if (m != null) { add(Diagnostic(rel(m.groupValues[3], projectRoot), m.groupValues[4].toInt(), m.groupValues[5].toInt(), sevWord(m.groupValues[1]), m.groupValues[2].trim(), "dart")); continue }
            m = rustHead.find(line)
            if (m != null) { pendingRust = sevWord(m.groupValues[1]) to (m.groupValues[2] + " " + m.groupValues[3]).trim(); continue }
            m = rustLoc.find(line)
            if (m != null) {
                val p = pendingRust
                if (p != null) { add(Diagnostic(rel(m.groupValues[1], projectRoot), m.groupValues[2].toInt(), m.groupValues[3].toInt(), p.first, p.second, "rust")); pendingRust = null }
                continue
            }
            m = pyFile.find(line)
            if (m != null) { pyLast = m.groupValues[1] to m.groupValues[2].toInt(); continue }
            m = pyErr.find(line)
            if (m != null) {
                val loc = pyLast
                if (loc != null && !loc.first.startsWith("<") && !loc.first.contains("site-packages") && !loc.first.startsWith("/usr/")) {
                    add(Diagnostic(rel(loc.first, projectRoot), loc.second, null, if (m.groupValues[1].endsWith("Warning")) Diagnostic.Severity.WARNING else Diagnostic.Severity.ERROR,
                        (m.groupValues[1] + ": " + m.groupValues[2]).trim(), "python"))
                    pyLast = null
                }
                continue
            }
            m = gcc.find(line)
            if (m != null) {
                val path = m.groupValues[1]
                if (path.startsWith("http") || path.contains("://") || path.startsWith("at ")) continue
                val kind = m.groupValues[4]
                val msg = m.groupValues[5].trim()
                if (kind.isEmpty() && !looksLikeProblem(msg)) continue
                add(Diagnostic(rel(path, projectRoot), m.groupValues[2].toInt(), m.groupValues[3].toIntOrNull(), sevWord(kind.ifEmpty { "error" }), msg, "gcc"))
            }
        }
        return out.values.toList()
    }

    /** Lines like `a.go:3:5: undefined: x` have no severity word; accept them unless they look like grep output of code. */
    private fun looksLikeProblem(msg: String): Boolean = msg.isNotBlank() && msg.length < 400 &&
        !msg.startsWith("//") && !msg.startsWith("#") && (msg.first().isLetter() || msg.startsWith("'") || msg.startsWith("\""))

    private fun sevLetter(c: String) = when (c) { "e" -> Diagnostic.Severity.ERROR; "w" -> Diagnostic.Severity.WARNING; else -> Diagnostic.Severity.INFO }
    private fun sevWord(w: String) = when {
        w.startsWith("warn", true) || w.startsWith("W") && w.drop(1).all { it.isDigit() } && w.length > 1 -> Diagnostic.Severity.WARNING
        w == "note" || w == "info" -> Diagnostic.Severity.INFO
        else -> Diagnostic.Severity.ERROR
    }

    /** Makes [path] relative to [root] (also strips ./ and Termux/proot prefixes that map to the same tail). */
    fun rel(path: String, root: String?): String {
        var p = path.trim().removePrefix("file://")
        if (root != null) {
            val r = root.trimEnd('/')
            if (p.startsWith("$r/")) return p.removePrefix("$r/")
            // the engine may see the project under a different prefix (/projects/<name>/…, ~/storage/shared/…): match on the project folder name
            val name = r.substringAfterLast('/')
            val i = p.indexOf("/$name/")
            if (p.startsWith("/") && i >= 0) return p.substring(i + name.length + 2)
        }
        while (p.startsWith("./")) p = p.substring(2)
        return p
    }

    fun summary(list: List<Diagnostic>): String {
        val e = list.count { it.severity == Diagnostic.Severity.ERROR }
        val w = list.count { it.severity == Diagnostic.Severity.WARNING }
        return "$e error(s), $w warning(s)"
    }
}
