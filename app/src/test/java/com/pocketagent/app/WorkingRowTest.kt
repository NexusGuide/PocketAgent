package com.pocketagent.app

import com.pocketagent.app.util.UiLang
import com.pocketagent.app.util.WorkingRow
import org.junit.Assert.*
import org.junit.Test

/** v1.3.2: the working row is driven by the run state only (device report: chat looked idle after streamed text). */
class WorkingRowTest {
    @Test fun visibleExactlyWhileRunning() {
        assertTrue(WorkingRow.visible(isRunning = true))
        assertFalse(WorkingRow.visible(isRunning = false))
    }

    @Test fun labels() {
        assertEquals("در حال فکر کردن…", WorkingRow.label(null, UiLang.FA))
        assertEquals("در حال فکر کردن…", WorkingRow.label("thinking", UiLang.FA))
        assertEquals("در حال نوشتن فایل…", WorkingRow.label("write_file", UiLang.FA))
        assertEquals("Writing a file…", WorkingRow.label("write_file", UiLang.EN))
        assertEquals("اجرای دستور…", WorkingRow.label("run_command", UiLang.FA))
        assertEquals("در حال اجرای ابزار: mcp_jira_search…", WorkingRow.label("mcp_jira_search", UiLang.FA))
        assertEquals("Running tool: web_search…", WorkingRow.label("🤖 web_search", UiLang.EN))
        assertEquals("منتظر تأیید شما…", WorkingRow.label("awaiting_approval", UiLang.FA))
    }

    @Test fun textHasElapsed() {
        assertEquals("Thinking… · 1m 5s", WorkingRow.text("thinking", UiLang.EN, 65_000))
        assertEquals("در حال فکر کردن… · ۱۹ث", WorkingRow.text(null, UiLang.FA, 19_400))
    }

    @Test fun scrollTargetIncludesWorkingRow() {
        assertEquals(3, WorkingRow.lastIndex(segments = 3, isRunning = true, emptyState = false))   // 3 segments + row → index 3
        assertEquals(2, WorkingRow.lastIndex(segments = 3, isRunning = false, emptyState = false))
        assertEquals(0, WorkingRow.lastIndex(segments = 0, isRunning = true, emptyState = false))   // new chat, first run: only the row
        assertEquals(0, WorkingRow.lastIndex(segments = 0, isRunning = false, emptyState = true))
        assertEquals(-1, WorkingRow.lastIndex(segments = 0, isRunning = false, emptyState = false))
    }
}
