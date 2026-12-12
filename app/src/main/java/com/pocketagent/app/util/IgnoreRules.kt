package com.pocketagent.app.util

import java.io.File

/**
 * v1.4: project ignore files — `.gitignore`, `.cursorignore` and `.pocketagentignore` (gitignore syntax), in the project
 * root and in any sub-folder, plus `.git/info/exclude` at the root. Used by the code index / codebase_search, search_code,
 * list_dir, @folder mentions, the file lists of the composer, checkpoints and export (on top of their fixed skip lists
 * and the secret-file filter, which stay).
 *
 * Semantics (as git):
 * - blank lines and `#` comments are skipped; `\#` / `\!` escape; trailing spaces are dropped unless escaped;
 * - `!pattern` re-includes what an earlier rule excluded — but nothing inside an excluded folder can be re-included;
 * - `dir/` matches folders only; a pattern with a `/` (other than at the end) is relative to the folder of its file,
 *   otherwise it matches the name at any depth; `*`, `?`, `[a-z]`, `[!x]` and a double star as a leading, trailing or
 *   middle path part (any number of folders);
 * - a deeper ignore file wins over a higher one; inside one folder the later file wins
 *   (.git/info/exclude < .gitignore < .cursorignore < .pocketagentignore) and inside a file the last matching line wins.
 *
 * One instance caches the parsed files of a walk; create a fresh one per operation (files can change).
 */
class IgnoreRules(root: File) {
    private val root: File = root.absoluteFile
    private val cache = HashMap<String, List<Rule>>()

    class Rule(val negate: Boolean, val dirOnly: Boolean, private val anchored: Boolean, private val regex: Regex) {
        /** [path] is relative to the folder of the rule's file ('/'-separated, no leading slash). */
        fun matches(path: String, isDir: Boolean): Boolean {
            if (dirOnly && !isDir) return false
            val subject = if (anchored) path else path.substringAfterLast('/')
            return regex.matches(subject)
        }
    }

    companion object {
        val FILES = listOf(".gitignore", ".cursorignore", ".pocketagentignore")

        /** Parses one ignore file's text. */
        fun parse(text: String): List<Rule> = text.lineSequence().mapNotNull { parseLine(it) }.toList()

        fun parseLine(raw: String): Rule? {
            var line = raw.removeSuffix("\r")
            // trailing spaces are ignored unless escaped with a backslash
            while (line.endsWith(" ") && !line.endsWith("\\ ")) line = line.dropLast(1)
            if (line.isEmpty() || line.startsWith("#")) return null
            var negate = false
            if (line.startsWith("!")) { negate = true; line = line.substring(1) }
            else if (line.startsWith("\\!") || line.startsWith("\\#")) line = line.substring(1)
            if (line.isEmpty()) return null
            var dirOnly = false
            if (line.endsWith("/") && !line.endsWith("\\/")) { dirOnly = true; line = line.trimEnd('/') }
            if (line.isEmpty()) return null
            val anchored = line.contains('/')
            line = line.removePrefix("/")
            if (line.isEmpty()) return null
            val re = runCatching { Regex(globToRegex(line)) }.getOrNull() ?: return null
            return Rule(negate, dirOnly, anchored, re)
        }

        /** gitignore glob → Java regex (matched against the whole relative path or name). */
        fun globToRegex(g: String): String {
            val sb = StringBuilder()
            var i = 0
            while (i < g.length) {
                val c = g[i]
                when {
                    c == '*' && g.startsWith("**", i) -> {
                        val atStart = i == 0 || g[i - 1] == '/'
                        val next = g.getOrNull(i + 2)
                        when {
                            atStart && next == '/' -> { sb.append("(?:.*/)?"); i += 3; continue }        // **/x and a/**/b
                            atStart && next == null -> { sb.append(".*"); i += 2; continue }           // a/** (everything inside)
                            else -> { sb.append("[^/]*"); i += 2; while (g.getOrNull(i) == '*') i++; continue }
                        }
                    }
                    c == '*' -> sb.append("[^/]*")
                    c == '?' -> sb.append("[^/]")
                    c == '[' -> {
                        val end = classEnd(g, i)
                        if (end < 0) sb.append("\\[") else {
                            var body = g.substring(i + 1, end)
                            val neg = body.startsWith("!") || body.startsWith("^")
                            if (neg) body = body.substring(1)
                            sb.append('[')
                            if (neg) sb.append('^')
                            body.forEach { ch -> if (ch == '\\' || ch == '[' || ch == ']' || ch == '&' || ch == '^') sb.append('\\').append(ch) else sb.append(ch) }
                            sb.append(']')
                            i = end
                        }
                    }
                    c == '\\' && i + 1 < g.length -> { sb.append(Regex.escape(g[i + 1].toString())); i++ }
                    else -> sb.append(Regex.escape(c.toString()))
                }
                i++
            }
            return sb.toString()
        }

        private fun classEnd(g: String, start: Int): Int {
            var j = start + 1
            if (j < g.length && (g[j] == '!' || g[j] == '^')) j++
            if (j < g.length && g[j] == ']') j++          // "[]abc]" — a leading ] is literal
            while (j < g.length) { if (g[j] == ']') return j; j++ }
            return -1
        }
    }

    /** Rules of the folder [relDir] ("" = root), in precedence order (later wins). */
    private fun rulesFor(relDir: String): List<Rule> = cache.getOrPut(relDir) {
        val dir = if (relDir.isEmpty()) root else File(root, relDir)
        val out = ArrayList<Rule>()
        if (relDir.isEmpty()) File(root, ".git/info/exclude").readSmall()?.let { out += parse(it) }
        FILES.forEach { n -> File(dir, n).takeUnless { SafeWalk.isLink(it) }?.readSmall()?.let { out += parse(it) } }
        out
    }

    private fun File.readSmall(): String? = takeIf { it.isFile && it.length() < 512_000 }?.let { runCatching { it.readText() }.getOrNull() }

    /** The decision for [rel] itself (its parent folders are not looked at): true / false / null = no rule matched. */
    private fun decide(rel: String, isDir: Boolean): Boolean? {
        // git's own folder is never subject to ignore rules (export keeps it whole)
        if (rel == ".git" || rel.startsWith(".git/")) return null
        var dir = rel.substringBeforeLast('/', "")
        while (true) {
            val rules = rulesFor(dir)
            if (rules.isNotEmpty()) {
                val sub = if (dir.isEmpty()) rel else rel.removePrefix("$dir/")
                for (k in rules.indices.reversed()) { val r = rules[k]; if (r.matches(sub, isDir)) return !r.negate }
            }
            if (dir.isEmpty()) return null
            dir = dir.substringBeforeLast('/', "")
        }
    }

    /** Whether [rel] ('/'-separated, relative to the root) is ignored, including through an ignored parent folder. */
    fun isIgnored(rel: String, isDir: Boolean): Boolean {
        val p = rel.trim('/')
        if (p.isEmpty() || p == ".") return false
        val parts = p.split('/')
        for (i in 1 until parts.size) if (decide(parts.subList(0, i).joinToString("/"), true) == true) return true
        return decide(p, isDir) == true
    }

    fun isIgnored(f: File): Boolean = relOf(f)?.let { isIgnored(it, f.isDirectory) } ?: false

    private val rootCanon: String by lazy { runCatching { root.canonicalPath }.getOrDefault(root.path) }

    private fun relUnder(path: String, rootPath: String): String? {
        if (path == rootPath) return ""
        if (!path.startsWith(rootPath.trimEnd(File.separatorChar) + File.separator)) return null
        return path.substring(rootPath.trimEnd(File.separatorChar).length + 1).replace(File.separatorChar, '/')
    }

    private fun relOf(f: File): String? = relUnder(f.absolutePath, root.path)
        ?: runCatching { relUnder(f.canonicalPath, rootCanon) }.getOrNull()

    /** Within a walk whose parent folders were already checked: only the entry's own decision. */
    private fun ownIgnored(f: File, isDir: Boolean): Boolean = relOf(f)?.let { decide(it, isDir) == true } ?: false

    /**
     * Files under [base] (default: the root) that are not ignored, symlinks never followed. Folders named in [skipNames]
     * and ignored folders are pruned (never entered).
     */
    fun files(base: File = root, skipNames: Set<String> = emptySet()): Sequence<File> {
        if (relOf(base) != "" && isIgnored(base)) return emptySequence()
        return SafeWalk.walk(base) { d -> d.name in skipNames || ownIgnored(d, true) }.filter { !ownIgnored(it, false) }
    }

    /** Folders (and with [withFiles] files) under [base] that are not ignored. */
    fun walk(base: File = root, skipNames: Set<String> = emptySet(), withFiles: Boolean = true): Sequence<File> {
        if (relOf(base) != "" && isIgnored(base)) return emptySequence()
        return SafeWalk.walk(base, dirs = true) { d -> d.name in skipNames || ownIgnored(d, true) }
            .filter { if (it.isDirectory) true else withFiles && !ownIgnored(it, false) }
    }
}
