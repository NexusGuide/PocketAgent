package com.pocketagent.app.util

/** Small CommonMark-ish parser for chat rendering (pure Kotlin, unit-tested). */
object Markdown {
    sealed class Block {
        data class Heading(val level: Int, val text: String) : Block()
        data class Paragraph(val text: String) : Block()
        data class Code(val lang: String, val info: String, val code: String) : Block()
        data class ListBlock(val items: List<Item>) : Block()
        data class Quote(val text: String) : Block()
        data class Table(val header: List<String>, val rows: List<List<String>>) : Block()
        object Rule : Block() { override fun toString() = "Rule" }
    }
    data class Item(val ordered: Boolean, val number: Int, val depth: Int, val text: String, val checked: Boolean? = null)

    enum class Style { BOLD, ITALIC, CODE, STRIKE, LINK }
    data class Span(val start: Int, val end: Int, val style: Style, val url: String? = null)
    data class Inline(val text: String, val spans: List<Span>)

    private val listRe = Regex("^(\\s*)([-*+]|(\\d+)[.)])\\s+(.*)$")
    private val tableSep = Regex("^\\s*\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$")

    fun parse(src: String): List<Block> {
        val lines = src.replace("\r\n", "\n").lines()
        val out = mutableListOf<Block>()
        val para = StringBuilder()
        fun flushPara() { if (para.isNotBlank()) out += Block.Paragraph(para.toString().trim()); para.setLength(0) }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val t = line.trim()
            when {
                t.startsWith("```") || t.startsWith("~~~") -> {
                    flushPara()
                    val fence = t.take(3)
                    val info = t.removePrefix(fence).trim()
                    val sb = StringBuilder(); i++
                    while (i < lines.size && !lines[i].trim().startsWith(fence)) { sb.append(lines[i]).append('\n'); i++ }
                    out += Block.Code(info.substringBefore(' ').substringBefore(':').lowercase(), info, sb.toString().trimEnd('\n'))
                }
                t.isEmpty() -> flushPara()
                Regex("^#{1,6}\\s").containsMatchIn(t) -> { flushPara(); val lvl = t.takeWhile { it == '#' }.length; out += Block.Heading(lvl, headingText(t.drop(lvl))) }
                Regex("^(\\*\\s*){3,}$|^(-\\s*){3,}$|^(_\\s*){3,}$").matches(t) -> { flushPara(); out += Block.Rule }
                t.startsWith(">") -> {
                    flushPara()
                    val sb = StringBuilder()
                    while (i < lines.size && lines[i].trim().startsWith(">")) { sb.append(lines[i].trim().removePrefix(">").trimStart()).append('\n'); i++ }
                    out += Block.Quote(sb.toString().trim()); continue
                }
                t.contains('|') && i + 1 < lines.size && tableSep.matches(lines[i + 1]) -> {
                    flushPara()
                    val header = splitRow(t); i += 2
                    val rows = mutableListOf<List<String>>()
                    while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) { rows += splitRow(lines[i].trim()); i++ }
                    out += Block.Table(header, rows); continue
                }
                listRe.matches(line) -> {
                    flushPara()
                    val items = mutableListOf<Item>()
                    while (i < lines.size) {
                        val m = listRe.find(lines[i])
                        if (m != null) {
                            val ordered = m.groupValues[3].isNotEmpty()
                            val depth = m.groupValues[1].replace("\t", "    ").length / 2
                            if (items.isNotEmpty() && depth == 0 && ordered != items.first().ordered) break
                            var text = m.groupValues[4]
                            var checked: Boolean? = null
                            Regex("^\\[([ xX])\\]\\s+").find(text)?.let { c -> checked = c.groupValues[1] != " "; text = text.substring(c.range.last + 1) }
                            items += Item(m.groupValues[3].isNotEmpty(), m.groupValues[3].toIntOrNull() ?: 0, m.groupValues[1].replace("\t", "    ").length / 2, text, checked)
                            i++
                        } else if (lines[i].isNotBlank() && lines[i].startsWith("  ") && items.isNotEmpty()) {
                            val last = items.removeAt(items.size - 1); items += last.copy(text = last.text + " " + lines[i].trim()); i++
                        } else break
                    }
                    out += Block.ListBlock(items); continue
                }
                else -> { if (para.isNotEmpty()) para.append('\n'); para.append(line.trimEnd()) }
            }
            i++
        }
        flushPara()
        return out
    }

    /** v1.3.4 (I18N-04): only a closing `#` sequence after a space is removed ("C#" and "F#" stay). */
    fun headingText(s: String): String = s.trim().replace(Regex("(^|\\s+)#+\\s*$"), "").trim()

    /** v1.3.4 (I18N-04): a table row split on `|`, except escaped `\|` and pipes inside `code`. */
    fun splitRow(s: String): List<String> {
        var t = s.trim()
        if (t.startsWith("|")) t = t.substring(1)
        if (t.endsWith("|") && !t.endsWith("\\|")) t = t.dropLast(1)
        val cells = ArrayList<String>(); val cur = StringBuilder(); var inCode = false; var i = 0
        while (i < t.length) {
            val c = t[i]
            when {
                c == '\\' && i + 1 < t.length && t[i + 1] == '|' -> { cur.append('|'); i += 2; continue }
                c == '`' -> { inCode = !inCode; cur.append(c) }
                c == '|' && !inCode -> { cells += cur.toString().trim(); cur.setLength(0) }
                else -> cur.append(c)
            }
            i++
        }
        cells += cur.toString().trim()
        return cells
    }

    /** Parses inline markup into plain text + style spans. */
    fun inline(src: String): Inline {
        val sb = StringBuilder()
        val spans = mutableListOf<Span>()
        var i = 0
        fun findClose(token: String, from: Int): Int {
            val j = src.indexOf(token, from)
            return if (j > from) j else -1
        }
        while (i < src.length) {
            val c = src[i]
            when {
                c == '\\' && i + 1 < src.length && src[i + 1] in "\\`*_[]()#+-.!~|" -> { sb.append(src[i + 1]); i += 2 }
                c == '`' -> {
                    val j = src.indexOf('`', i + 1)
                    if (j > i) { val s = sb.length; sb.append(src, i + 1, j); spans += Span(s, sb.length, Style.CODE); i = j + 1 } else { sb.append(c); i++ }
                }
                src.startsWith("**", i) || src.startsWith("__", i) -> {
                    val tok = src.substring(i, i + 2); val j = findClose(tok, i + 2)
                    if (j > 0) { val inner = inline(src.substring(i + 2, j)); val s = sb.length; append(sb, spans, inner); spans += Span(s, sb.length, Style.BOLD); i = j + 2 } else { sb.append(tok); i += 2 }
                }
                src.startsWith("~~", i) -> {
                    val j = findClose("~~", i + 2)
                    if (j > 0) { val inner = inline(src.substring(i + 2, j)); val s = sb.length; append(sb, spans, inner); spans += Span(s, sb.length, Style.STRIKE); i = j + 2 } else { sb.append("~~"); i += 2 }
                }
                (c == '*' || c == '_') && i + 1 < src.length && !src[i + 1].isWhitespace() && (c == '*' || i == 0 || !src[i - 1].isLetterOrDigit()) -> {
                    val j = src.indexOf(c, i + 1)
                    if (j > i + 1 && !src[j - 1].isWhitespace() && (c == '*' || j + 1 >= src.length || !src[j + 1].isLetterOrDigit())) {
                        val inner = inline(src.substring(i + 1, j)); val s = sb.length; append(sb, spans, inner); spans += Span(s, sb.length, Style.ITALIC); i = j + 1
                    } else { sb.append(c); i++ }
                }
                c == '[' -> {
                    val m = Regex("^\\[([^\\]]+)\\]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)").find(src.substring(i))
                    if (m != null) { val inner = inline(m.groupValues[1]); val s = sb.length; append(sb, spans, inner); spans += Span(s, sb.length, Style.LINK, m.groupValues[2]); i += m.value.length }
                    else { sb.append(c); i++ }
                }
                c == 'h' && (src.startsWith("http://", i) || src.startsWith("https://", i)) && (i == 0 || !src[i - 1].isLetterOrDigit()) -> {
                    val m = Regex("^https?://[^\\s<>()]+[^\\s<>().,;:!?'\"]").find(src.substring(i))
                    if (m != null) { val s = sb.length; sb.append(m.value); spans += Span(s, sb.length, Style.LINK, m.value); i += m.value.length } else { sb.append(c); i++ }
                }
                else -> { sb.append(c); i++ }
            }
        }
        return Inline(sb.toString(), spans)
    }

    private fun append(sb: StringBuilder, spans: MutableList<Span>, inner: Inline) {
        val off = sb.length
        sb.append(inner.text)
        inner.spans.forEach { spans += it.copy(start = it.start + off, end = it.end + off) }
    }

    /** Guesses a target file path for a code block: ```lang:path, ```lang path=..., or a first-line path comment. */
    fun codePath(block: Block.Code): String? {
        val info = block.info
        Regex("^[A-Za-z0-9+#-]*:([^\\s]+)").find(info)?.let { return it.groupValues[1] }
        Regex("(?:path|file|filename)=\"?([^\\s\"]+)").find(info)?.let { return it.groupValues[1] }
        info.split(' ').getOrNull(1)?.takeIf { it.contains('.') && !it.contains('=') }?.let { return it }
        val first = block.code.lineSequence().firstOrNull()?.trim() ?: return null
        return Regex("^(?://|#|<!--|/\\*|--)\\s*(?:file:|path:)?\\s*([A-Za-z0-9_./-]+\\.[A-Za-z0-9]+)\\s*(?:-->|\\*/)?$").find(first)?.groupValues?.get(1)
    }
}

/**
 * @-mentions in chat input: @file:path @folder:path @web:url @docs:url @git @diff @codebase @selection, and (v1.4 batch 2)
 * @terminal @branch @chat:id @rule:name
 */
object Mentions {
    data class Mention(val kind: String, val arg: String?, val raw: String)
    val kinds = listOf("file", "folder", "codebase", "git", "web", "docs", "selection", "terminal", "branch", "chat", "rule")
    const val KIND_ALT = "file|folder|web|docs|git|diff|codebase|selection|terminal|branch|chat|rule"
    private val re = Regex("(?<![\\w@])@($KIND_ALT)(?::(\\S+))?(?![\\w-])")

    fun parse(text: String): List<Mention> = re.findAll(text).map { m ->
        val k = if (m.groupValues[1] == "diff") "git" else m.groupValues[1]
        Mention(k, m.groupValues[2].ifEmpty { null }, m.value)
    }.distinctBy { it.kind + ":" + it.arg }.toList()

    /** The token being typed at the end of [text] (for autocomplete), e.g. "@fi" or "@file:src/Ma". */
    fun activeToken(text: String, cursor: Int = text.length): String? {
        val before = text.substring(0, cursor.coerceIn(0, text.length))
        val m = Regex("(?:^|\\s)(@[^\\s]*)$").find(before) ?: return null
        return m.groupValues[1]
    }

    /** Fuzzy subsequence score (higher = better); null when not a match. Used by quick-open and mentions. */
    fun fuzzyScore(query: String, candidate: String): Int? {
        if (query.isEmpty()) return 0
        val q = query.lowercase(); val c = candidate.lowercase()
        var qi = 0; var score = 0; var last = -2; var ci = 0
        while (ci < c.length && qi < q.length) {
            if (c[ci] == q[qi]) {
                score += if (ci == last + 1) 5 else 1
                if (ci == 0 || c[ci - 1] == '/' || c[ci - 1] == '.' || c[ci - 1] == '_' || c[ci - 1] == '-') score += 4
                last = ci; qi++
            }
            ci++
        }
        if (qi < q.length) return null
        val base = c.substringAfterLast('/')
        if (base.contains(q)) score += 15
        if (base.startsWith(q)) score += 10
        return score - c.length / 10
    }
}
