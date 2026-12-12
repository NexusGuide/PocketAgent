package com.pocketagent.app

import com.pocketagent.app.agent.*
import com.pocketagent.app.index.CodeIndex
import com.pocketagent.app.util.*
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** v1.4 batch 1: to-do tool, ask_user, steering from the composer, ignore files, strings. */
class V14Batch1Test {
    private fun tmp(prefix: String) = Files.createTempDirectory(prefix).toFile()

    // ================================================================== 1. todo_write

    @Test fun todoParseNormalizesAndValidates() {
        val (items, err) = Todos.parse("""{"items":[{"id":"1","text":"Read the code","status":"completed"},
            {"id":"2","text":"  Fix   the bug ","status":"in-progress"},{"id":"3","text":"Run tests"}]}""")
        assertNull(err)
        assertEquals(listOf(TodoItem.DONE, TodoItem.IN_PROGRESS, TodoItem.PENDING), items!!.map { it.status })
        assertEquals("Fix the bug", items[1].text)
        // aliases: todos / content, missing ids get positions
        val (alias, _) = Todos.parse("""{"todos":[{"content":"a","status":"pending"},{"content":"b","status":"done"}]}""")
        assertEquals(listOf("1", "2"), alias!!.map { it.id })
        // errors the model can act on
        assertNotNull(Todos.parse("""{"items":[{"id":"1","text":"a"},{"id":"1","text":"b"}]}""").second)          // duplicate id
        assertNotNull(Todos.parse("""{"items":[{"id":"1","text":"a","status":"maybe"}]}""").second)               // bad status
        assertNotNull(Todos.parse("""{"items":[{"id":"1","text":"  "}]}""").second)                              // empty text
        assertNotNull(Todos.parse("""{"nope":1}""").second)
        assertNotNull(Todos.parse("not json").second)
        assertNotNull(Todos.parse("""{"items":[${(1..31).joinToString(",") { """{"id":"$it","text":"t"}""" }}]}""").second)
        // an empty list clears it
        assertEquals(emptyList<TodoItem>(), Todos.parse("""{"items":[]}""").first)
    }

    @Test fun todoLabelsRenderAndResult() {
        val l = listOf(TodoItem("1", "a", TodoItem.DONE), TodoItem("2", "b", TodoItem.DONE), TodoItem("3", "c", TodoItem.DONE),
            TodoItem("4", "d", TodoItem.IN_PROGRESS), TodoItem("5", "e"), TodoItem("6", "f"), TodoItem("7", "g"))
        assertEquals("۳ از ۷ انجام شد", Todos.progressLabel(l, fa = true))
        assertEquals("3 of 7 done", Todos.progressLabel(l, fa = false))
        assertEquals("d", Todos.current(l)?.text)
        assertEquals("e", Todos.current(l.map { if (it.isActive) it.copy(status = TodoItem.DONE) else it })?.text)
        assertNull(Todos.current(l.map { it.copy(status = TodoItem.DONE) }))
        assertTrue(Todos.allDone(l.map { it.copy(status = TodoItem.DONE) }))
        val r = Todos.render(l)
        assertTrue(r, r.startsWith("- [x] 1. a") && "- [~] 4. d (in progress)" in r && "- [ ] 7. g" in r)
        val res = Todos.toolResult(l)
        assertTrue(res, res.startsWith("To-do list saved (3/7 done)"))
        assertTrue(Todos.toolResult(l.map { it.copy(status = TodoItem.IN_PROGRESS) }).contains("exactly one in progress"))
        assertEquals("To-do list cleared.", Todos.toolResult(emptyList()))
    }

    @Test fun todoStorePersistsPerChat() {
        val dir = tmp("todos")
        val a = TodoStore(dir)
        val items = listOf(TodoItem("1", "یک", TodoItem.DONE), TodoItem("2", "two", TodoItem.IN_PROGRESS))
        a.put(7, items)
        a.put(8, listOf(TodoItem("1", "other")))
        assertEquals(items, a.lists.value[7])
        // a new store (app restart / process death) reads it back from disk
        val b = TodoStore(dir)
        assertEquals(items, b.get(7))
        assertEquals("other", b.get(8).single().text)
        assertEquals(emptyList<TodoItem>(), b.get(9))
        b.put(7, emptyList()); assertFalse(File(dir, "7.json").exists())
        b.delete(8); assertFalse(File(dir, "8.json").exists()); assertNull(b.lists.value[8])
        dir.deleteRecursively()
    }

    @Test fun todosSurviveCompactionAndAreInTheSystemContext() {
        val l = listOf(TodoItem("1", "Write the parser", TodoItem.DONE), TodoItem("2", "Add tests", TodoItem.IN_PROGRESS))
        val input = Todos.compactionInput("old summary", "USER: hi", l)
        assertTrue(input, input.startsWith("Previous summary:\nold summary"))
        assertTrue(input, "Current to-do list" in input && "- [x] 1. Write the parser" in input && "- [~] 2. Add tests (in progress)" in input)
        assertTrue(input.endsWith("Conversation to summarize:\nUSER: hi"))
        assertFalse(Todos.compactionInput(null, "t", emptyList()).contains("to-do"))
        val sys = Todos.systemSection(l)
        assertTrue(sys.startsWith("# Current to-do list") && "- [~] 2. Add tests" in sys)
        assertEquals("", Todos.systemSection(emptyList()))
    }

    @Test fun interactiveToolsPerMode() {
        fun names(m: AgentMode) = ToolSpecs.forMode(m).map { it.name }
        assertTrue("todo_write" in names(AgentMode.AGENT) && "ask_user" in names(AgentMode.AGENT))
        assertTrue("todo_write" in names(AgentMode.PLAN) && "ask_user" in names(AgentMode.PLAN))
        assertFalse("todo_write" in names(AgentMode.ASK) || "ask_user" in names(AgentMode.ASK))
        assertFalse("write_file" in names(AgentMode.PLAN))
        assertTrue(ToolSpecs.allowed(AgentMode.PLAN, "ask_user") && ToolSpecs.allowed(AgentMode.PLAN, "read_file"))
        assertFalse(ToolSpecs.allowed(AgentMode.PLAN, "write_file") || ToolSpecs.allowed(AgentMode.ASK, "todo_write"))
        assertTrue("todo_write" in ToolSpecs.NOT_FOR_SUBAGENTS && "ask_user" in ToolSpecs.NOT_FOR_SUBAGENTS && "spawn_subagent" in ToolSpecs.NOT_FOR_SUBAGENTS)
        val all = names(AgentMode.AGENT); assertEquals(all.size, all.toSet().size)
    }

    @Test fun runViewHidesTodoStepsAndPinsTheCard() {
        val user = RunMsg(1, "user", "do it", createdAt = 1)
        val msgs = listOf(RunMsg(2, "assistant", "", hasToolCalls = true), RunMsg(3, "tool", "To-do list saved", toolName = "todo_write"),
            RunMsg(4, "tool", "ok", toolName = "read_file"), RunMsg(5, "tool", "To-do list saved", toolName = "todo_write"))
        val r = RunSummary.build(user, msgs, running = true)
        assertTrue(r.hasTodos)
        assertEquals(1, r.toolSteps)
        assertTrue(r.steps.none { it is RunSummary.ToolStep && it.msg.toolName == "todo_write" })
        assertEquals("به‌روزرسانی فهرست کارها", StepLabels.tool("todo_write", "{}", UiLang.FA))
        assertFalse(RunSummary.build(user, listOf(RunMsg(3, "tool", "bad", toolName = "todo_write", isError = true)), false).hasTodos)
    }

    // ================================================================== 2. ask_user

    private val askArgs = """{"question":"کدام دیتابیس؟","options":["SQLite","Room","  Room  ",""],"allow_free_text":true}"""

    @Test fun askUserParseAndValidate() {
        val (q, err) = AskUser.parse(askArgs)
        assertNull(err)
        assertEquals(listOf("SQLite", "Room"), q!!.options)        // trimmed, de-duplicated, blanks dropped
        assertTrue(q.allowFreeText); assertFalse(q.multiSelect)
        assertNotNull(AskUser.parse("""{"question":"x","options":["only one"]}""").second)
        assertNotNull(AskUser.parse("""{"question":"x","options":["1","2","3","4","5","6","7"]}""").second)
        assertNotNull(AskUser.parse("""{"options":["a","b"]}""").second)
        assertNotNull(AskUser.parse("""{"question":"x","options":["a","${"b".repeat(81)}"]}""").second)
        // defaults: free text on, single choice
        val d = AskUser.parse("""{"question":"x","options":["a","b"]}""").first!!
        assertTrue(d.allowFreeText && !d.multiSelect)
        // answers must fit the question
        assertEquals(AskUserAnswer(listOf("Room")), AskUser.validate(q, AskUserAnswer(listOf("Room"))))
        assertNull(AskUser.validate(q, AskUserAnswer(listOf("Postgres"))))                    // not an option
        assertNull(AskUser.validate(q, AskUserAnswer(listOf("SQLite", "Room"))))              // single choice
        assertNull(AskUser.validate(q, AskUserAnswer()))                                      // empty
        assertEquals("خودم", AskUser.validate(q, AskUserAnswer(text = " خودم "))!!.text)
        val noText = AskUser.parse("""{"question":"x","options":["a","b"],"allow_free_text":false,"multi_select":true}""").first!!
        assertNull(AskUser.validate(noText, AskUserAnswer(text = "typed")))
        assertEquals(listOf("a", "b"), AskUser.validate(noText, AskUserAnswer(listOf("b", "a")))!!.selected)   // option order
    }

    @Test fun askUserResultIsTheToolResult() {
        val q = AskUser.parse(askArgs).first!!
        val stored = AskUser.result(q, AskUserAnswer(listOf("Room"), "با migration"))
        // the card reads the answer back; the model never sees the tag line
        assertEquals(AskUserAnswer(listOf("Room"), "با migration"), AskUser.answerOf(stored))
        val model = AskUser.forModel(stored)
        assertFalse(model.contains("answer-json"))
        assertTrue(model, model.startsWith("The user answered the question “کدام دیتابیس؟”: Room") && "The user also wrote: با migration" in model)
        assertNull(AskUser.answerOf(AskUser.expired(15)))
        assertTrue(AskUser.expired(15).contains("15 min"))
        assertEquals("plain", AskUser.forModel("plain"))
        assertEquals("پرسش: کدام دیتابیس؟", StepLabels.tool("ask_user", askArgs, UiLang.FA))
        assertEquals("منتظر پاسخ شما…", StepLabels.action("awaiting_answer", UiLang.FA))
    }

    @Test fun askUserBrokerAnswersAndTimesOut() = runBlocking<Unit> {
        val b = QuestionBroker()
        // answered while waiting → the run continues with the answer
        b.open(1)
        val waiting = async { b.await(1, 5_000) }
        delay(30)
        assertTrue(b.isWaiting(1))
        assertTrue(b.answer(1, AskUserAnswer(listOf("Room"))))
        assertEquals(QuestionBroker.Outcome.Answered(AskUserAnswer(listOf("Room"))), waiting.await())
        assertFalse(b.answer(1, AskUserAnswer(listOf("again"))))          // already answered: nobody waits
        // forgotten question → timed out (like approvals), nothing left waiting
        assertEquals(QuestionBroker.Outcome.TimedOut, b.await(2, 50))
        assertFalse(b.isWaiting(2)); assertTrue(b.ids().isEmpty())
        // an answer that arrives before the run awaits is kept
        b.open(3); assertTrue(b.answer(3, AskUserAnswer(text = "early")))
        assertEquals(QuestionBroker.Outcome.Answered(AskUserAnswer(text = "early")), b.await(3, 1_000))
        // timeouts follow the approval timeouts (15 min background task, 60 min chat)
        assertEquals(15L, ApprovalTimeout.minutes(true)); assertEquals(60L, ApprovalTimeout.minutes(false))
    }

    @Test fun runViewShowsQuestionsAsCards() {
        val user = RunMsg(1, "user", "plan it", createdAt = 1)
        val pending = RunMsg(3, "tool", "", toolName = "ask_user", toolArgs = askArgs, changeStatus = "pending")
        val r = RunSummary.build(user, listOf(RunMsg(2, "assistant", "", hasToolCalls = true), pending), running = true)
        assertEquals(RunSummary.State.AWAITING, r.state)
        assertEquals(listOf(3L), r.questions.map { it.id })
        assertEquals(0, r.toolSteps)
        val done = RunSummary.build(user, listOf(pending.copy(changeStatus = AskUser.ANSWERED, content = "x"), RunMsg(4, "assistant", "Plan: …")), running = false)
        assertEquals(RunSummary.State.DONE, done.state)
        assertTrue(done.questions.isEmpty()); assertEquals(listOf(3L), done.asked.map { it.id })
    }

    // ================================================================== 3. steering

    @Test fun steerQueueInjectsAtTheNextStep() {
        val q = SteerQueue()
        assertNull(q.add(1, "   "))
        val a = q.add(1, "use Room instead")!!
        q.add(1, "and add tests")
        q.add(2, "other chat")
        assertEquals(listOf("use Room instead", "and add tests"), q.pending.value[1]!!.map { it.text })
        // the next step takes everything for this chat, in order, as one user message
        val drained = q.drain(1)
        assertEquals("use Room instead\n\nand add tests", SteerQueue.join(drained))
        assertTrue(q.drain(1).isEmpty())
        assertFalse(q.has(1)); assertTrue(q.has(2))
        assertNull(q.pending.value[1])
        // × on a bubble removes it before delivery
        val b = q.add(1, "oops")!!
        assertEquals("oops", q.remove(1, b.id)?.text)
        assertNull(q.remove(1, a.id))
        assertFalse(q.has(1))
    }

    @Test fun steerLeftoversAfterTheRun() {
        val q = SteerQueue()
        assertEquals(SteerQueue.Leftover.NONE, q.leftoverAction(1, "done"))
        q.add(1, "late message")
        assertEquals(SteerQueue.Leftover.SEND, q.leftoverAction(1, "done"))
        assertEquals(SteerQueue.Leftover.SEND, q.leftoverAction(1, "failed"))
        assertEquals(SteerQueue.Leftover.BACK_TO_COMPOSER, q.leftoverAction(1, "stopped"))
    }

    // ================================================================== 4. ignore files

    private fun project(): File = tmp("ign").also { r ->
        fun w(p: String, t: String = "x") { File(r, p).apply { parentFile?.mkdirs() }.writeText(t) }
        w(".gitignore", "# comment\n*.log\n!keep.log\nbuild/\n/out\nsecret-*.txt\ndocs/**/draft.md\ntmp/*\n!tmp/keep.txt\n")
        w(".cursorignore", "vendor/\n")
        w(".pocketagentignore", "big.bin\n!important.log\n")
        w("app/.gitignore", "local.txt\n/generated\n")
        w("a.log"); w("keep.log"); w("important.log"); w("src/Main.kt", "fun main() { val needle = 1 }"); w("src/debug.log")
        w("build/out.txt", "needle"); w("app/build/x.txt"); w("out/o.txt"); w("app/out/kept.txt", "needle")
        w("secret-1.txt"); w("docs/a/b/draft.md"); w("docs/draft.md"); w("docs/readme.md")
        w("tmp/junk.txt"); w("tmp/keep.txt"); w("vendor/lib.js", "needle"); w("big.bin")
        w("app/local.txt"); w("app/generated/G.kt"); w("app/src/generated/H.kt"); w("local.txt")
    }

    @Test fun ignoreMatchingSemantics() {
        val r = project()
        val ig = IgnoreRules(r)
        fun ign(p: String, dir: Boolean = false) = ig.isIgnored(p, dir)
        assertTrue(ign("a.log") && ign("src/debug.log"))                 // name at any depth
        assertFalse(ign("keep.log"))                                      // negation
        assertFalse(ign("important.log"))                                 // a later file (.pocketagentignore) re-includes
        assertTrue(ign("build", true) && ign("build/out.txt") && ign("app/build/x.txt"))   // dir pattern, any depth, contents
        assertFalse(ign("build"))                                         // "build/" matches folders only
        assertTrue(ign("out", true) && ign("out/o.txt"))                  // anchored
        assertFalse(ign("app/out/kept.txt"))                              // …only at the root
        assertTrue(ign("secret-1.txt"))
        assertTrue(ign("docs/a/b/draft.md") && ign("docs/draft.md"))      // middle **
        assertFalse(ign("docs/readme.md"))
        assertTrue(ign("tmp/junk.txt")); assertFalse(ign("tmp/keep.txt")) // dir/* + negation
        assertTrue(ign("vendor/lib.js") && ign("big.bin"))                // .cursorignore, .pocketagentignore
        assertTrue(ign("app/local.txt")); assertFalse(ign("local.txt"))   // nested .gitignore applies below its folder only
        assertTrue(ign("app/generated/G.kt")); assertFalse(ign("app/src/generated/H.kt"))   // anchored to its own folder
        assertFalse(ign("src/Main.kt") || ign(".gitignore"))
        r.deleteRecursively()
    }

    @Test fun ignoreExcludedFolderCannotBeReincluded() {
        val r = tmp("ign2")
        File(r, ".gitignore").writeText("logs/\n!logs/keep.txt\nnode_modules\n")
        File(r, "logs").mkdirs(); File(r, "logs/keep.txt").writeText("x")
        File(r, "deep/node_modules/p").mkdirs(); File(r, "deep/node_modules/p/i.js").writeText("x")
        File(r, ".git/info").mkdirs(); File(r, ".git/info/exclude").writeText("*.tmp\n"); File(r, "a.tmp").writeText("x")
        val ig = IgnoreRules(r)
        assertTrue(ig.isIgnored("logs/keep.txt", false))                  // as git: a file in an excluded folder stays excluded
        assertTrue(ig.isIgnored("deep/node_modules/p/i.js", false))
        assertTrue(ig.isIgnored("a.tmp", false))                          // .git/info/exclude
        assertFalse(ig.isIgnored(".git/logs/HEAD", false))                // git's own folder is never ignored ("logs/" above)
        assertFalse(ig.isIgnored(".git/x.tmp", false))
        assertTrue(ig.isIgnored(File(r, "a.tmp")))
        assertFalse(ig.isIgnored(File("/somewhere/else.txt")))
        // globs
        assertTrue(Regex(IgnoreRules.globToRegex("a?c[0-9]")).matches("abc5"))
        assertFalse(Regex(IgnoreRules.globToRegex("[!a]x")).matches("ax"))
        assertNull(IgnoreRules.parseLine("   ")); assertNull(IgnoreRules.parseLine("# x"))
        assertTrue(IgnoreRules.parseLine("\\#hash")!!.matches("#hash", false))
        assertTrue(IgnoreRules.parseLine("!x")!!.negate)
        r.deleteRecursively()
    }

    @Test fun ignoredFilesStayOutOfWalksSearchAndListing() = runBlocking<Unit> {
        val r = project()
        val files = IgnoreRules(r).files(r, setOf(".git")).map { it.relativeTo(r).invariantSeparatorsPath }.toSet()
        assertTrue("src/Main.kt" in files && "keep.log" in files && "tmp/keep.txt" in files && "app/out/kept.txt" in files)
        listOf("a.log", "build/out.txt", "vendor/lib.js", "big.bin", "app/local.txt", "docs/draft.md").forEach { assertFalse(it, it in files) }
        // walking a sub-folder that is itself ignored gives nothing
        assertTrue(IgnoreRules(r).files(File(r, "vendor")).toList().isEmpty())
        val ex = ToolExecutor(r, { null }, { "" to "" }, { _, _ -> true })
        val hits = ex.execute("search_code", """{"pattern":"needle","literal":true}""").text
        assertTrue(hits, "src/Main.kt" in hits && "app/out/kept.txt" in hits)
        assertFalse(hits, "vendor/lib.js" in hits || "build/out.txt" in hits)
        val ls = ex.execute("list_dir", """{"path":".","recursive":true}""").text
        assertTrue(ls, "vendor/ (ignored)" in ls && "Main.kt" in ls)
        assertFalse(ls, "lib.js" in ls || "a.log" in ls || "big.bin" in ls)
        assertTrue(ls, "ignored file" in ls)
        assertTrue(ex.execute("list_dir", """{"path":"vendor"}""").text.contains("ignored"))
        // code index (codebase_search) skips ignored files
        val idx = CodeIndex(r, File(tmp("idx"), "i.json"))
        idx.update()
        val found = idx.search("needle", 20).map { it.path }.toSet()
        assertTrue(found.toString(), "src/Main.kt" in found)
        assertFalse(found.toString(), "vendor/lib.js" in found || "build/out.txt" in found)
        r.deleteRecursively()
    }

    @Test fun checkpointsHonourIgnoreFiles() {
        val r = project()
        val cp = Checkpoints(tmp("cp"))
        assertTrue(cp.create(r, 1, 10))
        val names = java.util.zip.ZipFile(cp.file(1, 10)).use { z -> z.entries().toList().map { it.name }.toSet() }
        assertTrue("src/Main.kt" in names && ".gitignore" in names)
        assertFalse(names.toString(), "vendor/lib.js" in names || "a.log" in names || "big.bin" in names || "build/out.txt" in names)
        // a restore neither deletes nor touches ignored files created afterwards
        File(r, "src/New.kt").writeText("new"); File(r, "fresh.log").writeText("log"); File(r, "vendor/new.js").writeText("v")
        File(r, "src/Main.kt").writeText("changed")
        cp.restore(r, 1, 10)
        assertFalse(File(r, "src/New.kt").exists())
        assertTrue(File(r, "fresh.log").exists() && File(r, "vendor/new.js").exists() && File(r, "big.bin").exists())
        assertEquals("fun main() { val needle = 1 }", File(r, "src/Main.kt").readText())
        r.deleteRecursively()
    }

    // ================================================================== 5. strings

    @Test fun newStringsExistInBothLanguagesWithTheSameArguments() {
        val keys = listOf("todo_progress", "todo_expand", "todo_collapse", "ask_title", "ask_notif_title", "ask_free_hint", "ask_send", "ask_multi_hint",
            "ask_answered", "ask_expired", "ask_cancelled", "ask_invalid", "ask_composer_hint", "queued_label", "queued_remove", "queue_send",
            "composer_steer_hint", "steer_returned", "status_awaiting_answer")
        fun read(f: String) = Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(File(f).readText())
            .associate { it.groupValues[1] to it.groupValues[2] }
        val fa = read("src/main/res/values-fa/strings.xml"); val en = read("src/main/res/values/strings.xml")
        fun args(s: String) = Regex("%\\d\\$[sd]").findAll(s).map { it.value }.sorted().toList()
        keys.forEach { k ->
            assertTrue("missing fa $k", !fa[k].isNullOrBlank()); assertTrue("missing en $k", !en[k].isNullOrBlank())
            assertEquals(k, args(fa[k]!!), args(en[k]!!))
        }
        assertEquals("ایجنت یک سؤال دارد", fa["ask_notif_title"])
        assertEquals("در صف — بعد از قدم فعلی می‌رسه", fa["queued_label"])
        assertTrue(Bidi.hasRtl(fa["todo_progress"]!!))
    }
}
