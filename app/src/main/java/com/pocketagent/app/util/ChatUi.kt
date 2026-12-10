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
