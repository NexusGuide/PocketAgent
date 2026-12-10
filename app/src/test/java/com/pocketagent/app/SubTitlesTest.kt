package com.pocketagent.app

import com.pocketagent.app.util.SubTitles
import org.junit.Assert.*
import org.junit.Test

/** v1.3.2: short sub-agent titles (device screenshot: three rows of identical raw prompts). */
class SubTitlesTest {
    private val raw = "Review GitHub repo NexusGuide/PocketAgent (use [ask] github_read_repo tool, repo=\"NexusGuide/PocketAgent\")"

    @Test fun stripsToolHintsBracketsAndQuotes() {
        val t = SubTitles.of("$raw. Focus on the agent loop.")
        assertFalse(t, t.contains("github_read_repo")); assertFalse(t.contains("[")); assertFalse(t.contains("(")); assertFalse(t.contains("\""))
        assertTrue(t, t.startsWith("Review GitHub repo"))
        assertTrue(t.length <= SubTitles.MAX)
        assertEquals("Fix the login bug", SubTitles.of("Fix the login bug. Then run `./gradlew test` using run_command."))
        assertEquals("Check build files", SubTitles.of("Check build files, using the read_file tool: app/build.gradle.kts"))
    }

    @Test fun explicitTitleWinsAndIsCut() {
        assertEquals("UI + build", SubTitles.of(raw, "UI + build"))
        assertEquals("رابط کاربری و بیلد", SubTitles.of(raw, " «رابط کاربری و بیلد» "))
        val long = SubTitles.of("x", "A very long explicit title that goes on and on beyond the limit")
        assertTrue(long, long.length <= SubTitles.MAX && long.endsWith("…"))
        assertEquals("Review x", SubTitles.of("Review x", "  "))
    }

    @Test fun persianFirstClause() {
        assertEquals("بررسی هسته و اجرا", SubTitles.of("بررسی هسته و اجرا: فایل‌های exec و termux را بخوان."))
    }

    @Test fun siblingsWithSharedOpeningGetDistinctTitles() {
        val tasks = listOf(
            "$raw. Part: core and execution — read exec/ and termux/.",
            "$raw. Part: agent and GitHub — read agent/ and git/.",
            "$raw. Part: UI and build — read ui/ and build.gradle.kts.",
        )
        val titles = SubTitles.forAll(tasks.map { it to null })
        assertEquals(3, titles.toSet().size)
        assertEquals(listOf("core and execution", "agent and GitHub", "UI and build"), titles)
    }

    @Test fun reallyIdenticalTasksAreNumbered() {
        val titles = SubTitles.forAll(List(3) { raw to null })
        assertEquals(3, titles.toSet().size)
        assertTrue(titles[0], titles[0].endsWith("#1")); assertTrue(titles[2].endsWith("#3"))
        // explicit titles are kept as given when distinct
        assertEquals(listOf("Core", "Agent + GitHub"), SubTitles.forAll(listOf(raw to "Core", raw to "Agent + GitHub")))
    }

    @Test fun duplicateDetectionIsWhitespaceAndCaseInsensitive() {
        assertEquals(SubTitles.normalized("Review  the repo\n now"), SubTitles.normalized("review the repo now "))
        assertNotEquals(SubTitles.normalized("Review core"), SubTitles.normalized("Review UI"))
    }
}
