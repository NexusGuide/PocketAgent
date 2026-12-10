package com.pocketagent.app.util

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Text-direction helpers for mixed Persian/English content (pure Kotlin, unit-tested). */
object Bidi {
    private val codeSpan = Regex("`[^`]*`")
    private val url = Regex("https?://\\S+")

    /** True for characters of right-to-left scripts (Arabic/Persian, Hebrew, Syriac, Thaana, NKo and their presentation forms). */
    fun isRtlChar(c: Char): Boolean {
        val d = Character.getDirectionality(c)
        return d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC ||
            d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_OVERRIDE
    }

    private fun isLtrChar(c: Char): Boolean {
        val d = Character.getDirectionality(c)
        return d == Character.DIRECTIONALITY_LEFT_TO_RIGHT || d == Character.DIRECTIONALITY_LEFT_TO_RIGHT_EMBEDDING ||
            d == Character.DIRECTIONALITY_LEFT_TO_RIGHT_OVERRIDE
    }

    /**
     * Direction of a markdown paragraph/list item from its first strong character, ignoring inline code and URLs
     * (so "`npm install` را اجرا کن" is RTL). Returns null when the text has no strong character (digits, symbols only).
     */
    fun isRtl(markdown: String): Boolean? {
        val t = url.replace(codeSpan.replace(markdown, " "), " ")
        for (c in t) {
            if (isRtlChar(c)) return true
            if (isLtrChar(c)) return false
        }
        return null
    }

    /** True when the text contains any RTL-script letter (used to pick the Vazirmatn font). */
    fun hasRtl(s: String): Boolean = s.any { isRtlChar(it) }

    const val LRI = '\u2066'
    const val PDI = '\u2069'

    /** Wraps [s] in Left-to-Right Isolate … Pop Directional Isolate so it keeps its own order inside RTL text. */
    fun ltrIsolate(s: String): String = if (s.isEmpty()) s else "$LRI$s$PDI"

    private fun isLatinOrDigit(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || (c.isLetter() && isLtrChar(c))
    private const val RUN_INNER = "._-/\\:#@=+*'\"()[]{}<>$%&|~^,;!?`"
    private const val TRAIL_STRIP = " .,:;!?،؛'\"`"

    /**
     * Ranges [start, end) of left-to-right runs inside RTL text: Latin words/identifiers with the symbols between them
     * ("loadAll()", "app.js", "npm run build"), without trailing sentence punctuation; unbalanced closing brackets are dropped.
     */
    fun ltrRuns(text: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        var i = 0
        while (i < text.length) {
            if (!isLatinOrDigit(text[i]) || text[i].isDigit()) { i++; continue }   // runs start at a Latin letter
            var j = i
            while (j < text.length) {
                val c = text[j]
                if (isLatinOrDigit(c) || c in RUN_INNER) { j++; continue }
                if (c == ' ') {
                    var k = j; while (k < text.length && text[k] == ' ') k++
                    if (k < text.length && (isLatinOrDigit(text[k]) || text[k] in "-./(\"'")) { j = k; continue }
                }
                break
            }
            var e = j
            while (e > i) {
                val c = text[e - 1]
                if (c in TRAIL_STRIP) { e--; continue }
                if (c in ")]}") {
                    val open = when (c) { ')' -> '('; ']' -> '['; else -> '{' }
                    val seg = text.substring(i, e)
                    if (seg.count { it == open } < seg.count { it == c }) { e--; continue }
                }
                break
            }
            if (e > i) out += i until e
            i = maxOf(j, i + 1)
        }
        return out
    }

    /**
     * Inserts LRI…PDI around LTR runs and the given [extra] ranges (inline code) of an RTL paragraph.
     * Returns the new text and offset mappers for span starts and ends.
     */
    class Isolated(val text: String, private val marks: List<Int>) {
        /** span start: moves past every mark inserted at or before it */
        fun start(i: Int) = i + marks.count { it <= i }
        /** span end: does not include a mark inserted exactly at it */
        fun end(i: Int) = i + marks.count { it < i }
    }

    fun isolate(text: String, extra: List<IntRange> = emptyList()): Isolated {
        val ranges = (ltrRuns(text).filter { r -> extra.none { x -> r.first <= x.last && x.first <= r.last } } + extra.filter { !it.isEmpty() })
            .sortedBy { it.first }
        val merged = ArrayList<IntRange>()
        for (r in ranges) { val l = merged.lastOrNull(); if (l != null && r.first <= l.last) merged[merged.size - 1] = l.first..maxOf(l.last, r.last) else merged += r }
        if (merged.isEmpty()) return Isolated(text, emptyList())
        val sb = StringBuilder(); val marks = ArrayList<Int>(); var last = 0
        for (r in merged) {
            sb.append(text, last, r.first).append(LRI); marks += r.first
            sb.append(text, r.first, r.last + 1).append(PDI); marks += r.last + 1
            last = r.last + 1
        }
        sb.append(text, last, text.length)
        return Isolated(sb.toString(), marks)
    }

    private const val FA_DIGITS = "۰۱۲۳۴۵۶۷۸۹"

    /** Converts ASCII digits to Persian digits ("12" -> "۱۲"). */
    fun persianDigits(s: String): String = buildString(s.length) { s.forEach { append(if (it in '0'..'9') FA_DIGITS[it - '0'] else it) } }

    /** List marker for a markdown item: "•"/"◦" for bullets, "3." (or "۳." for RTL Persian) for ordered items, ☑/☐ for tasks. */
    fun listMarker(ordered: Boolean, number: Int, depth: Int, checked: Boolean?, rtl: Boolean): String = when {
        checked == true -> "☑"
        checked == false -> "☐"
        ordered -> (if (rtl) persianDigits(number.toString()) else number.toString()) + "."
        else -> if (depth % 2 == 0) "•" else "◦"
    }
}

/** Groups chats by recency for the drawer: Today, Yesterday, Previous 7 days, then one group per month. */
object DateGroups {
    sealed class Bucket : Comparable<Bucket> {
        abstract val order: Long
        override fun compareTo(other: Bucket) = order.compareTo(other.order)
        object Today : Bucket() { override val order = 0L; override fun toString() = "Today" }
        object Yesterday : Bucket() { override val order = 1L; override fun toString() = "Yesterday" }
        object Week : Bucket() { override val order = 2L; override fun toString() = "Week" }
        /** Older chats; newer months sort first. */
        data class Month(val ym: YearMonth) : Bucket() { override val order = 3L + (999_999L - (ym.year * 12L + ym.monthValue - 1)) }
    }

    fun bucketOf(time: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): Bucket {
        val d = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(d, today)
        return when {
            days <= 0 -> Bucket.Today           // today (and clock-skewed future timestamps)
            days == 1L -> Bucket.Yesterday
            days < 7 -> Bucket.Week
            else -> Bucket.Month(YearMonth.from(d))
        }
    }

    /** Groups items (already sorted newest first) keeping their order inside each group; groups are ordered by recency. */
    fun <T> group(items: List<T>, now: Long, zone: ZoneId = ZoneId.systemDefault(), time: (T) -> Long): List<Pair<Bucket, List<T>>> =
        items.groupBy { bucketOf(time(it), now, zone) }.toList().sortedBy { it.first }

}

/** Plain-text / Markdown export of chat messages (selection copy, share, drawer export). */
object ChatExport {
    data class Msg(val role: String, val content: String)

    /** Text for copying selected messages: contents separated by a blank line; single message = its content only. */
    fun plain(msgs: List<Msg>): String = msgs.filter { it.content.isNotBlank() }.joinToString("\n\n") { it.content.trim() }

    /** Markdown transcript with role headers; tool/system rows are skipped. */
    fun markdown(title: String, msgs: List<Msg>, userLabel: String, assistantLabel: String): String = buildString {
        append("# ").append(title.ifBlank { "Chat" }).append("\n\n")
        msgs.filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() }.forEach { m ->
            append("**").append(if (m.role == "user") userLabel else assistantLabel).append(":**\n\n")
            append(m.content.trim()).append("\n\n")
        }
    }.trimEnd() + "\n"
}
