package com.pocketagent.app

import com.pocketagent.app.data.AppDatabase
import com.pocketagent.app.util.Bidi
import com.pocketagent.app.util.ChatExport
import com.pocketagent.app.util.DateGroups
import com.pocketagent.app.util.Markdown
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/** v1.2 part 1: pure logic behind the UI polish (RTL list markers, drawer date groups, chat export, search escaping). */
class UiLogicTest {
    private val zone = ZoneId.of("Asia/Tehran")
    private fun at(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0) = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    // ---------------------------------------------------------------- Bidi / RTL bullets

    @Test fun rtlDetectionUsesFirstStrongCharacter() {
        assertEquals(true, Bidi.isRtl("سلام دنیا"))
        assertEquals(false, Bidi.isRtl("Hello دنیا"))
        assertEquals(true, Bidi.isRtl("**بلاتو** (Plateau)؟"))          // markup and brackets are neutral
        assertEquals(true, Bidi.isRtl("۱۲ مورد"))                        // Persian digits are weak → first letter decides
        assertEquals(true, Bidi.isRtl("`npm install` را اجرا کن"))      // inline code is ignored
        assertEquals(true, Bidi.isRtl("https://example.com را ببین"))   // URLs are ignored
        assertEquals(false, Bidi.isRtl("[docs](https://x.y) for details"))
        assertNull(Bidi.isRtl("123 - 456"))
        assertNull(Bidi.isRtl(""))
    }

    @Test fun hasRtlPicksPersianContent() {
        assertTrue(Bidi.hasRtl("Fix the باگ"))
        assertFalse(Bidi.hasRtl("Fix the bug 123"))
    }

    @Test fun listMarkersFollowDirection() {
        assertEquals("•", Bidi.listMarker(false, 0, 0, null, rtl = true))
        assertEquals("◦", Bidi.listMarker(false, 0, 1, null, rtl = false))
        assertEquals("3.", Bidi.listMarker(true, 3, 0, null, rtl = false))
        assertEquals("۱۲.", Bidi.listMarker(true, 12, 0, null, rtl = true))
        assertEquals("☑", Bidi.listMarker(false, 0, 0, true, rtl = true))
        assertEquals("☐", Bidi.listMarker(true, 2, 0, false, rtl = false))
        assertEquals("۰۱۲۳۴۵۶۷۸۹ abc", Bidi.persianDigits("0123456789 abc"))
    }

    @Test fun persianMarkdownListItemsAreRtl() {
        val blocks = Markdown.parse("کلمه غیر واضح است. منظورتان:\n\n- **بلاتو** (Plateau)؟\n- Platinum (پلاتین)\n1. اول\n")
        val items = blocks.filterIsInstance<Markdown.Block.ListBlock>().flatMap { it.items }
        assertEquals(listOf(true, false, true), items.map { Bidi.isRtl(it.text) })
    }

    // ---------------------------------------------------------------- drawer date groups

    @Test fun bucketsTodayYesterdayWeekMonth() {
        val now = at(2026, 12, 10, 11, 30)
        assertEquals(DateGroups.Bucket.Today, DateGroups.bucketOf(at(2026, 12, 10, 0, 5), now, zone))
        assertEquals(DateGroups.Bucket.Today, DateGroups.bucketOf(now + 60_000, now, zone))            // small clock skew
        assertEquals(DateGroups.Bucket.Yesterday, DateGroups.bucketOf(at(2026, 12, 9, 23, 59), now, zone))
        assertEquals(DateGroups.Bucket.Week, DateGroups.bucketOf(at(2026, 12, 4), now, zone))         // 6 days
        assertEquals(DateGroups.Bucket.Month(YearMonth.of(2026, 12)), DateGroups.bucketOf(at(2026, 12, 3), now, zone)) // 7 days
        assertEquals(DateGroups.Bucket.Month(YearMonth.of(2026, 11)), DateGroups.bucketOf(at(2026, 11, 30), now, zone))
        assertEquals(DateGroups.Bucket.Month(YearMonth.of(2025, 12)), DateGroups.bucketOf(at(2025, 12, 31), now, zone))
    }

    @Test fun midnightBoundaryUsesLocalCalendarDays() {
        val now = at(2026, 12, 10, 0, 10)                       // just after midnight
        assertEquals(DateGroups.Bucket.Yesterday, DateGroups.bucketOf(at(2026, 12, 9, 23, 50), now, zone))
    }

    @Test fun groupsAreOrderedAndKeepItemOrder() {
        val now = at(2026, 12, 10, 12)
        val items = listOf(at(2026, 12, 10, 11), at(2026, 12, 10, 9), at(2026, 12, 9), at(2026, 12, 6), at(2026, 11, 2), at(2026, 10, 30), at(2025, 6, 1))
        val g = DateGroups.group(items.shuffled(java.util.Random(7)).sortedDescending(), now, zone) { it }
        assertEquals(listOf(DateGroups.Bucket.Today, DateGroups.Bucket.Yesterday, DateGroups.Bucket.Week,
            DateGroups.Bucket.Month(YearMonth.of(2026, 11)), DateGroups.Bucket.Month(YearMonth.of(2026, 10)), DateGroups.Bucket.Month(YearMonth.of(2025, 6))), g.map { it.first })
        assertEquals(listOf(at(2026, 12, 10, 11), at(2026, 12, 10, 9)), g[0].second)
    }

    // ---------------------------------------------------------------- export / copy

    @Test fun plainCopyJoinsSelectedMessages() {
        val msgs = listOf(ChatExport.Msg("user", " سلام "), ChatExport.Msg("assistant", "Hi!\n"), ChatExport.Msg("assistant", "  "))
        assertEquals("سلام\n\nHi!", ChatExport.plain(msgs))
        assertEquals("only", ChatExport.plain(listOf(ChatExport.Msg("user", "only"))))
    }

    @Test fun markdownExportSkipsToolRows() {
        val md = ChatExport.markdown("Trip", listOf(ChatExport.Msg("user", "q"), ChatExport.Msg("tool", "{json}"), ChatExport.Msg("system", "⏹ stopped"),
            ChatExport.Msg("assistant", "a")), "You", "Pocket Agent")
        assertEquals("# Trip\n\n**You:**\n\nq\n\n**Pocket Agent:**\n\na\n", md)
        assertTrue(ChatExport.markdown("", emptyList(), "U", "A").startsWith("# Chat"))
    }

    // ---------------------------------------------------------------- search escaping

    @Test fun likePatternEscapesWildcards() {
        assertEquals("%abc%", AppDatabase.likePattern("abc"))
        assertEquals("%50\\%\\_off\\\\%", AppDatabase.likePattern("50%_off\\"))
    }
}
