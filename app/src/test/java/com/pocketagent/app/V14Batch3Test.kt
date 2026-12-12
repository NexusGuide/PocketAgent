package com.pocketagent.app

import com.pocketagent.app.agent.*
import com.pocketagent.app.git.*
import com.pocketagent.app.llm.LlmErrors
import com.pocketagent.app.llm.LlmException
import com.pocketagent.app.llm.ProviderConfig
import com.pocketagent.app.llm.ProviderType
import com.pocketagent.app.llm.ToolSpec
import com.pocketagent.app.service.ScheduleWork
import com.pocketagent.app.util.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.time.*

/** v1.4 batch 3: Agent Review, PR surface, custom sub-agents, scheduled tasks, model-call retry. */
class V14Batch3Test {
    private fun tmp(prefix: String) = Files.createTempDirectory(prefix).toFile()

    // ================================================================== 1. Agent Review

    @Test fun findingParsingAndValidation() {
        val (f, err) = Review.parseFinding("""{"file":"./src/A.kt","start_line":12,"end_line":10,"severity":"Critical","title":"  NPE when\n list is empty ","explanation":"crashes","suggested_fix":"check isEmpty"}""", 0)
        assertNull(err); f!!
        assertEquals("f1", f.id); assertEquals("src/A.kt", f.file); assertEquals(12, f.startLine); assertEquals(12, f.endLine)   // end < start → start
        assertEquals("high", f.severity); assertEquals("NPE when list is empty", f.title); assertEquals("check isEmpty", f.fix)
        // aliases, numeric strings, diff prefixes
        val (g, _) = Review.parseFinding("""{"path":"b/app/x.py","line":"7","severity":"nit","title":"t","description":"d"}""", 4)
        assertEquals("app/x.py", g!!.file); assertEquals(7, g.startLine); assertEquals("low", g.severity); assertEquals("f5", g.id)
        assertEquals("medium", Review.parseFinding("""{"file":"a","start_line":1,"severity":"warning","title":"t","explanation":"e"}""", 0).first!!.severity)
        // errors the model can act on
        assertTrue(Review.parseFinding("""{"start_line":1,"severity":"high","title":"t","explanation":"e"}""", 0).second!!.contains("file"))
        assertTrue(Review.parseFinding("""{"file":"a","severity":"high","title":"t","explanation":"e"}""", 0).second!!.contains("start_line"))
        assertTrue(Review.parseFinding("""{"file":"a","start_line":1,"severity":"urgent","title":"t","explanation":"e"}""", 0).second!!.contains("severity"))
        assertTrue(Review.parseFinding("""{"file":"a","start_line":1,"severity":"low","title":"","explanation":"e"}""", 0).second!!.contains("title"))
        assertTrue(Review.parseFinding("""{"file":"a","start_line":0,"severity":"low","title":"t","explanation":"e"}""", 0).second!!.contains("≥ 1"))
        assertNotNull(Review.parseFinding("""{"file":"../etc/passwd","start_line":1,"severity":"low","title":"t","explanation":"e"}""", 0).second)
        assertNotNull(Review.parseFinding("not json", 0).second)
    }

    private fun fnd(id: String, file: String, line: Int, sev: String, status: String = Review.Status.OPEN, title: String = id) =
        Review.Finding(id, file, line, line, sev, title, "e", "", status)

    @Test fun findingGroupingAndCounts() {
        val list = listOf(fnd("1", "b.kt", 5, "low"), fnd("2", "a.kt", 9, "high"), fnd("3", "a.kt", 2, "high"), fnd("4", "z.kt", 1, "medium"),
            fnd("5", "a.kt", 1, "high", Review.Status.DISMISSED), fnd("6", "c.kt", 3, "low", Review.Status.FIXED))
        val g = Review.group(list)
        assertEquals(listOf(Review.Severity.HIGH, Review.Severity.MEDIUM, Review.Severity.LOW), g.map { it.first })
        assertEquals(listOf("3", "2"), g[0].second.map { it.id })            // by file, then line; dismissed left out
        assertEquals(listOf("6", "1").sorted(), g[2].second.map { it.id }.sorted())
        assertEquals(listOf("1", "6"), g[2].second.map { it.id })            // b.kt before c.kt
        assertEquals(mapOf(Review.Severity.HIGH to 2, Review.Severity.MEDIUM to 1, Review.Severity.LOW to 2), Review.counts(list))
        assertTrue(Review.group(listOf(fnd("x", "a", 1, "low", Review.Status.DISMISSED))).isEmpty())
        // duplicates: same file, overlapping lines, same title
        val a = fnd("a", "a.kt", 3, "high", title = "Leak")
        assertTrue(Review.isDuplicate(fnd("b", "a.kt", 3, "low", title = "leak"), listOf(a)))
        assertFalse(Review.isDuplicate(fnd("b", "a.kt", 30, "low", title = "leak"), listOf(a)))
    }

    @Test fun reviewStoreSessionsAndFixFlow() {
        val dir = tmp("rev")
        val s = ReviewStore(dir)
        val input = Review.Input(Review.Scope.WORKING, "diff --git a/x b/x\n+1")
        val t0 = System.currentTimeMillis()
        val sess = s.start(7, input, now = t0)
        assertEquals(sess.id, s.active(7, now = t0 + 1000)?.id)
        assertNull(s.active(7, now = t0 + Review.ACTIVE_MS + 1))   // abandoned long ago → not active
        val (f1, e1) = s.add(7, """{"file":"x","start_line":1,"severity":"high","title":"Bug","explanation":"e"}""")
        assertNull(e1); assertEquals("f1", f1!!.id)
        assertTrue(s.add(7, """{"file":"x","start_line":1,"severity":"high","title":"bug","explanation":"again"}""").second!!.contains("Already reported"))
        assertNotNull(s.add(8, """{"file":"x","start_line":1,"severity":"high","title":"B","explanation":"e"}""").second)   // no review in chat 8
        // persisted, survives a new store instance
        assertEquals(1, ReviewStore(dir).get(7, sess.id)!!.findings.size)
        s.setStatus(7, sess.id, "f1", Review.Status.FIXING)
        assertTrue(s.hasFixing(7))
        assertEquals(1, s.completeFixing(7, ok = true))
        assertEquals(Review.Status.FIXED, s.get(7, sess.id)!!.findings[0].status)
        s.finish(7, sess.id)
        assertNull(s.active(7, now = t0 + 1000))
        assertTrue(s.add(7, """{"file":"y","start_line":2,"severity":"low","title":"N","explanation":"e"}""").second!!.contains("No review"))
        // a new review closes the old one; only the last KEEP sessions are kept
        repeat(ReviewStore.KEEP + 2) { i -> s.start(7, input, now = 5000L + i) }
        assertEquals(ReviewStore.KEEP, s.all(7).size)
        assertEquals(1, s.all(7).count { !it.done })
        // fix request text
        val (display, ctx) = Review.fixRequest(Review.Finding("f1", "src/A.kt", 3, 5, "high", "عنوان", "توضیح", "fix it"), fa = true)
        assertTrue(display.startsWith("درستش کن")); assertTrue(ctx.contains("lines=\"3-5\"")); assertTrue(ctx.contains("Fix ONLY this finding"))
        assertEquals(Review.note("r1"), Review.MARKER + "r1"); assertEquals("r1", Review.parseNote(Review.note("r1")))
    }

    @Test fun reviewArgsPromptAndGuidelines() {
        assertEquals(null to null, Review.parseArgs(""))
        assertEquals(Review.Scope.BRANCH to "focus on auth", Review.parseArgs("branch focus on auth"))
        assertEquals(Review.Scope.WORKING to null, Review.parseArgs("working"))
        assertEquals(Review.Scope.WORKING to "security only", Review.parseArgs("security only"))
        // /review becomes the dedicated pass (scope picked in the UI when not typed)
        val a = SlashCommands.resolve("/review", SlashCommands.builtins) as SlashCommands.Action.Review
        assertNull(a.scope); assertEquals("/review", a.display)
        val b = SlashCommands.resolve("/review branch null checks", SlashCommands.builtins) as SlashCommands.Action.Review
        assertEquals(Review.Scope.BRANCH, b.scope); assertEquals("null checks", b.extra)

        val root = tmp("guide")
        assertNull(Review.guidelines(root))
        File(root, "BUGBOT.md").writeText("Flag every TODO")
        File(root, ".pocketagent").mkdirs(); File(root, ".pocketagent/review.md").writeText("No print statements")
        val gl = Review.guidelines(root)!!
        assertTrue(gl.contains("Flag every TODO") && gl.contains("No print statements") && gl.contains(Untrusted.TAG))
        val big = "diff --git a/a.kt b/a.kt\n" + "+x\n".repeat(40_000)
        val p = Review.prompt(Review.Input(Review.Scope.BRANCH, big, "main", "feat", 3, listOf("a.kt")), gl, "auth")
        assertTrue(p.contains("feat since it left main (3 commit(s)")); assertTrue(p.contains("truncated=\"true\"")); assertTrue(p.contains("Extra focus from the user: auth"))
        assertTrue(p.length < Review.MAX_DIFF_CHARS + 10_000)
        assertEquals(listOf("a.kt", "b/c.kt"), Review.filesIn("diff --git a/a.kt b/a.kt\n+1\ndiff --git a/b/c.kt b/b/c.kt\n"))
        // tools of a review run: read-only + report_finding, never writes / commands
        val names = ToolSpecs.forReview().map { it.name }.toSet()
        assertTrue(Review.TOOL in names && "read_file" in names && "git_diff" in names)
        assertTrue(names.none { it in setOf("write_file", "edit_file", "run_command", "git_commit", "git_push", "delete_file", "schedule_task") })
        assertFalse(ToolSpecs.allowedInReview("edit_file")); assertTrue(ToolSpecs.allowedInReview(Review.TOOL))
        // auto review only after an Agent run that changed files in a repo, never after review / fix runs
        assertTrue(Review.shouldAutoReview(true, AgentMode.AGENT, false, false, false, 2, true))
        assertFalse(Review.shouldAutoReview(false, AgentMode.AGENT, false, false, false, 2, true))
        assertFalse(Review.shouldAutoReview(true, AgentMode.PLAN, false, false, false, 2, true))
        assertFalse(Review.shouldAutoReview(true, AgentMode.AGENT, false, false, true, 2, true))
        assertFalse(Review.shouldAutoReview(true, AgentMode.AGENT, false, false, false, 0, true))
        assertFalse(Review.shouldAutoReview(true, AgentMode.AGENT, false, false, false, 1, false))
    }

    @Test fun reviewScopeDiffsAgainstRealRepo() = runBlocking<Unit> {
        val root = tmp("rscope")
        org.eclipse.jgit.api.Git.init().setDirectory(root).setInitialBranch("main").call().use { g ->
            File(root, "a.txt").writeText("one\n"); File(root, ".gitignore").writeText("build/\n")
            g.add().addFilepattern(".").call()
            g.commit().setMessage("init").setAuthor("t", "t@t").setCommitter("t", "t@t").call()
            // nothing changed yet
            assertTrue(GitService.workingDiff(root).isBlank())
            // unstaged edit + staged new file + untracked file + ignored file + secret file
            File(root, "a.txt").writeText("one\ntwo\n")
            File(root, "staged.txt").writeText("s\n"); g.add().addFilepattern("staged.txt").call()
            File(root, "new.txt").writeText("n\n")
            File(root, "build").mkdirs(); File(root, "build/out.txt").writeText("ignored\n")
            File(root, ".env").writeText("TOKEN=secret\n")
            val d = GitService.workingDiff(root)
            assertTrue(d.contains("+two")); assertTrue(d.contains("staged.txt")); assertTrue(d.contains("new.txt"))
            assertFalse(d.contains("out.txt")); assertFalse(d.contains("TOKEN=secret"))
            assertEquals(setOf("a.txt", "staged.txt", "new.txt"), Review.filesIn(d).toSet())
            // branch scope: commit on a feature branch
            g.add().addFilepattern(".").call()
            g.commit().setMessage("wip").setAuthor("t", "t@t").setCommitter("t", "t@t").call()
            g.checkout().setCreateBranch(true).setName("feat").call()
            File(root, "a.txt").writeText("one\ntwo\nthree\n"); g.add().addFilepattern("a.txt").call()
            g.commit().setMessage("three").setAuthor("t", "t@t").setCommitter("t", "t@t").call()
            val b = GitService.branchDiff(root)
            assertEquals("main", b.base); assertEquals(1, b.commits); assertTrue(b.diff.contains("+three")); assertFalse(b.diff.contains("+two"))
            assertTrue(GitService.workingDiff(root).isBlank())
            // rangeDiff: what a push of feat would send compared to main
            val rd = GitService.rangeDiff(root, "refs/heads/main", "refs/heads/feat")
            assertEquals(1, rd.commits.size); assertTrue(rd.commits[0].endsWith("three")); assertTrue(rd.diff.contains("+three"))
            assertTrue(GitService.rangeDiff(root, "refs/remotes/origin/feat", "HEAD").commits.isEmpty())   // unknown ref → empty
        }
        assertTrue(Review.nothingText(Review.Scope.WORKING, null, true).contains("git"))
        assertTrue(Review.nothingText(Review.Scope.BRANCH, Review.Input(Review.Scope.BRANCH, "", null), false).contains("main"))
    }

    @Test fun runViewHidesFindingRowsAndShowsCards() {
        fun m(id: Long, role: String, content: String = "", tool: String? = null, err: Boolean = false) =
            RunMsg(id, role, content, toolName = tool, isError = err, hasToolCalls = role == "assistant" && content.isEmpty(), createdAt = id * 1000)
        val msgs = listOf(m(2, "assistant", ""), m(3, "tool", "Recorded finding f1", Review.TOOL), m(4, "tool", "Recorded finding f2", Review.TOOL),
            m(5, "tool", "bad", Review.TOOL, err = true), m(6, "assistant", "Ready to commit."), m(7, "system", Review.note("rX")),
            m(8, "system", PrComments.note(PrComments.Target("o", "r", 4, "fix/a"))))
        val s = RunSummary.build(m(1, "user", "/review"), msgs, running = false)
        assertEquals(0, s.toolSteps); assertEquals(2, s.findingsReported); assertEquals(listOf("rX"), s.reviews)
        assertEquals(listOf(PrComments.Target("o", "r", 4, "fix/a")), s.prPushes); assertTrue(s.notes.isEmpty())
        assertEquals("Reviewing…", StepLabels.action("report_finding", UiLang.EN))
        assertEquals("تلاش دوباره… ۲", StepLabels.action("retrying:2", UiLang.FA))
        assertEquals("Retrying… 3", StepLabels.action("retrying:3", UiLang.EN))
    }

    // ================================================================== 2. PR surface

    private val pullJson = """{"number":12,"title":"Add login","state":"open","draft":true,"user":{"login":"ana"},
        "head":{"ref":"feat/login","sha":"abc123","repo":{"full_name":"o/r"}},"base":{"ref":"main","repo":{"full_name":"o/r"}},
        "body":"Fixes #3","html_url":"https://github.com/o/r/pull/12","updated_at":"2026-12-01T10:00:00Z","mergeable":null,
        "mergeable_state":"unknown","merged":false,"comments":2,"review_comments":3,"additions":10,"deletions":2,"changed_files":3}"""

    @Test fun prParsing() {
        val p = GhParse.pull(Json.parseToJsonElement(pullJson))
        assertEquals(12, p.number); assertTrue(p.draft); assertEquals("feat/login", p.head); assertEquals("abc123", p.headSha); assertTrue(p.sameRepo)
        assertNull(p.mergeable); assertEquals(10, p.additions)
        val fork = GhParse.pull(Json.parseToJsonElement(pullJson.replace("\"head\":{\"ref\":\"feat/login\",\"sha\":\"abc123\",\"repo\":{\"full_name\":\"o/r\"}}", "\"head\":{\"ref\":\"x\",\"sha\":\"s\",\"repo\":{\"full_name\":\"fork/r\"}}")))
        assertFalse(fork.sameRepo)
        // check runs: newest per name; states; overall
        val checks = GhParse.checkRuns(Json.parseToJsonElement("""{"total_count":3,"check_runs":[
            {"id":1,"name":"build","status":"completed","conclusion":"failure"},
            {"id":5,"name":"build","status":"completed","conclusion":"success","html_url":"u"},
            {"id":2,"name":"lint","status":"in_progress","conclusion":null}]}"""))
        assertEquals(listOf("build" to GhCheck.State.SUCCESS, "lint" to GhCheck.State.PENDING), checks.map { it.name to it.state })
        assertEquals(GhCheck.State.PENDING, GhParse.overall(checks))
        assertEquals(GhCheck.State.FAILURE, GhParse.overall(checks + GhCheck("t", "completed", "timed_out", null)))
        assertEquals(GhCheck.State.SUCCESS, GhParse.overall(listOf(GhCheck("a", "completed", "skipped", null), GhCheck("b", "completed", "success", null))))
        assertNull(GhParse.overall(emptyList()))
        val st = GhParse.statuses(Json.parseToJsonElement("""{"statuses":[{"context":"ci/x","state":"error"},{"context":"ci/x","state":"success"},{"context":"ci/y","state":"pending"}]}"""))
        assertEquals(listOf(GhCheck.State.FAILURE, GhCheck.State.PENDING), st.map { it.state })
        // review comments (inline + replies), conversation (general + review bodies, oldest first)
        val inline = GhParse.reviewComments(Json.parseToJsonElement("""[
            {"id":10,"user":{"login":"bob"},"body":"use val","path":"a.kt","line":4,"created_at":"2026-12-01T01:00:00Z"},
            {"id":11,"user":{"login":"ana"},"body":"ok","path":"a.kt","line":null,"original_line":4,"in_reply_to_id":10,"created_at":"2026-12-01T02:00:00Z"}]"""))
        assertEquals(2, inline.size); assertEquals(4, inline[1].line); assertEquals(10L, inline[1].inReplyTo); assertTrue(inline[0].inline)
        val conv = GhParse.conversation(
            GhParse.issueComments(Json.parseToJsonElement("""[{"id":1,"user":{"login":"c"},"body":"later","created_at":"2026-12-03T00:00:00Z"}]""")),
            GhParse.reviews(Json.parseToJsonElement("""[{"id":2,"user":{"login":"r"},"body":"please fix","state":"CHANGES_REQUESTED","submitted_at":"2026-12-02T00:00:00Z"},{"id":3,"user":{"login":"r"},"body":"","state":"APPROVED"}]""")))
        assertEquals(listOf("please fix", "later"), conv.map { it.body }); assertEquals("CHANGES_REQUESTED", conv[0].reviewState)
        // the agent prompt: comments framed as untrusted, replies folded, bots skipped, no push
        val pr = GhParse.pull(Json.parseToJsonElement(pullJson))
        val prompt = PrComments.prompt(pr, inline, conv + GhComment(9, "ci[bot]", "coverage 80%"))
        assertTrue(prompt.contains(Untrusted.TAG)); assertTrue(prompt.contains("[a.kt:4] @bob: use val")); assertTrue(prompt.contains("↳ @ana: ok"))
        assertFalse(prompt.contains("coverage 80%")); assertTrue(prompt.contains("Do NOT push"))
        assertEquals(PrComments.Target("o", "r", 12, "feat/login"), PrComments.parseNote(PrComments.note(PrComments.Target("o", "r", 12, "feat/login"))))
        assertTrue("git_push" in PrComments.BLOCKED_TOOLS && "github_create_pr" in PrComments.BLOCKED_TOOLS)
    }

    @Test fun prApiWithMockedHttpAndErrorMapping() = runBlocking<Unit> {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("[$pullJson]"))
        server.enqueue(MockResponse().setBody("""{"check_runs":[{"id":1,"name":"ci","status":"completed","conclusion":"success"}]}"""))
        server.enqueue(MockResponse().setBody("""{"statuses":[]}"""))
        server.enqueue(MockResponse().setBody("""{"sha":"x","merged":true,"message":"Pull Request successfully merged"}"""))
        server.enqueue(MockResponse().setBody(pullJson.replace("\"number\":12", "\"number\":13")))
        server.enqueue(MockResponse().setResponseCode(405).setBody("""{"message":"Pull Request is not mergeable"}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}"""))   // GET with token → 401 …
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))         // … retried anonymously → 404
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"API rate limit exceeded for 1.2.3.4"}"""))
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"message":"Validation Failed","errors":[{"message":"A pull request already exists for o:feat."}]}"""))
        server.start()
        try {
            val base = server.url("").toString().trimEnd('/')
            val api = GitHubApi("tok", base, anonymousFallback = true)
            val list = api.pulls("o", "r")
            assertEquals(12, list.single().number)
            var r = server.takeRequest()
            assertTrue(r.path!!.startsWith("/repos/o/r/pulls?state=open")); assertEquals("Bearer tok", r.getHeader("Authorization"))
            assertEquals(GhCheck.State.SUCCESS, api.checks("o", "r", "abc").single().state)
            assertEquals("/repos/o/r/commits/abc/check-runs?per_page=100", server.takeRequest().path)
            server.takeRequest()
            assertEquals(true to "Pull Request successfully merged", api.merge("o", "r", 12, MergeMethod.SQUASH, "abc"))
            r = server.takeRequest()
            assertEquals("PUT", r.method); assertEquals("/repos/o/r/pulls/12/merge", r.path)
            val body = Json.parseToJsonElement(r.body.readUtf8()).jsonObject
            assertEquals("squash", body["merge_method"]!!.jsonPrimitive.content); assertEquals("abc", body["sha"]!!.jsonPrimitive.content)
            val opened = api.openPull("o", "r", "T", "B", "feat/login", "main")
            assertEquals(13, opened.number)
            r = server.takeRequest(); assertEquals("POST", r.method)
            assertEquals(true, Json.parseToJsonElement(r.body.readUtf8()).jsonObject["draft"]!!.jsonPrimitive.boolean)   // draft by default
            val e405 = runCatching { api.merge("o", "r", 12, MergeMethod.MERGE) }.exceptionOrNull()!!
            assertEquals(GhProblem.NOT_MERGEABLE, GhErrors.classify(e405))
            val e404 = runCatching { GitHubApi("bad", base, anonymousFallback = true).pull("o", "r", 1) }.exceptionOrNull()!!
            assertEquals(404, (e404 as GhHttpException).code)
            assertEquals(GhProblem.NOT_FOUND, GhErrors.classify(e404, signedIn = true)); assertEquals(GhProblem.SIGN_IN, GhErrors.classify(e404, signedIn = false))
            assertEquals(GhProblem.RATE_LIMIT, GhErrors.classify(runCatching { api.pulls("o", "r") }.exceptionOrNull()!!))
            assertEquals(GhProblem.ALREADY_EXISTS, GhErrors.classify(runCatching { api.openPull("o", "r", "T", "", "feat", "main") }.exceptionOrNull()!!))
        } finally { server.shutdown() }
        assertEquals(GhProblem.SIGN_IN, GhErrors.classify(GhHttpException(401, "GitHub 401")))
        assertEquals(GhProblem.NO_PERMISSION, GhErrors.classify(GhHttpException(403, "GitHub 403: Resource not accessible by integration")))
        assertEquals(GhProblem.NO_COMMITS, GhErrors.classify(GhHttpException(422, "No commits between main and feat")))
        assertEquals(GhProblem.STALE, GhErrors.classify(GhHttpException(409, "Head branch was modified")))
        assertEquals(GhProblem.NETWORK, GhErrors.classify(SocketTimeoutException("t")))
        GhProblem.entries.forEach { p -> assertTrue(GhErrors.text(p, true).isNotBlank() && GhErrors.text(p, false).isNotBlank()) }
        assertTrue(GhErrors.text(GhProblem.SIGN_IN, true).contains("GitHub"))
    }

    @Test fun prResolveStorePersists() {
        val f = File(tmp("prr"), "pr.json")
        val s = PrResolveStore(f)
        s.put(PrResolveStore.Entry(5, "o", "r", 12, "feat"))
        assertEquals(false, PrResolveStore(f).get(5)!!.pushed)
        s.markPushed(5)
        assertTrue(PrResolveStore(f).get(5)!!.pushed)
        assertNull(s.get(6))
    }

    // ================================================================== 3. Custom sub-agents

    private fun spec(n: String) = ToolSpec(n, "", buildJsonObject { })

    @Test fun customAgentParsingLoadingAndToolFiltering() {
        val a = CustomAgents.parse("---\nname: verifier\ndescription: Checks the work\nmodel: openrouter/deepseek/deepseek-chat\nreadonly: true\n---\nYou verify things.", "x.md", ".cursor/agents/x.md")!!
        assertEquals("verifier", a.name); assertTrue(a.readonly); assertEquals("openrouter/deepseek/deepseek-chat", a.model); assertEquals("You verify things.", a.prompt)
        val b = CustomAgents.parse("---\ndescription: d\nmodel: inherit\ntools:\n  - read_file\n  - search_code\n---\nbody", "explorer.md", "s")!!
        assertEquals("explorer", b.name); assertNull(b.model); assertFalse(b.readonly); assertEquals(listOf("read_file", "search_code"), b.tools)
        assertEquals(listOf("read_file", "edit_file"), CustomAgents.parse("---\ntools: [read_file, edit_file]\n---\nb", "t.md", "s")!!.tools)
        assertNull(CustomAgents.parse("---\nname: x\n---\n", "x.md", "s"))          // empty body
        assertNull(CustomAgents.parse("---\nname: ../evil\n---\nb", "x.md", "s"))   // bad name
        assertEquals("First line", CustomAgents.parse("# First line\nmore", "n.md", "s")!!.description)

        val root = tmp("agents")
        File(root, ".cursor/agents").mkdirs(); File(root, ".pocketagent/agents").mkdirs()
        File(root, ".cursor/agents/verifier.md").writeText("---\nname: verifier\ndescription: cursor one\n---\nA")
        File(root, ".pocketagent/agents/verifier.md").writeText("---\nname: Verifier\ndescription: pocket one\n---\nB")
        File(root, ".cursor/agents/big.md").writeText("---\nname: big\n---\n" + "x".repeat(CustomAgents.MAX_BYTES + 10))
        File(root, ".cursor/agents/notes.txt").writeText("ignored")
        val all = CustomAgents.load(root)
        assertEquals(1, all.size); assertEquals("pocket one", all[0].description)   // .pocketagent wins, big file skipped
        assertEquals("Verifier", CustomAgents.find(all, "verifier")!!.name)
        assertTrue(CustomAgents.load(null).isEmpty())

        // read-only: no write / command / push tools; an explicit list narrows further
        val tools = listOf("read_file", "edit_file", "write_file", "run_command", "git_push", "search_code", "git_diff", "http_request").map { spec(it) }
        assertEquals(listOf("read_file", "search_code", "git_diff"), CustomAgents.filterTools(a, tools).map { it.name })
        assertEquals(listOf("read_file", "search_code"), CustomAgents.filterTools(b, tools).map { it.name })
        assertEquals(tools, CustomAgents.filterTools(null, tools))
        assertFalse(CustomAgents.allows(a, "write_file")); assertFalse(CustomAgents.allows(b, "edit_file")); assertTrue(CustomAgents.allows(null, "edit_file"))
        val roAndList = a.copy(tools = listOf("read_file", "edit_file"))
        assertEquals(listOf("read_file"), CustomAgents.filterTools(roAndList, tools).map { it.name })   // readonly wins over the list
        // modes: read-only → Ask; never more permissive than the parent
        assertEquals(AgentMode.ASK, CustomAgents.mode(a, AgentMode.AGENT, AgentMode.AGENT))
        assertEquals(AgentMode.PLAN, CustomAgents.mode(b, AgentMode.AGENT, AgentMode.PLAN))
        assertEquals(AgentMode.AGENT, CustomAgents.mode(b, AgentMode.AGENT, AgentMode.AGENT))
        // prompt sections are framed as repository content
        assertTrue(CustomAgents.systemSection(all).contains(Untrusted.TAG)); assertTrue(CustomAgents.subPrompt(a).contains("read-only"))
        assertEquals("", CustomAgents.systemSection(emptyList()))
        // sub-agents get neither schedule_task nor report_finding
        assertTrue("schedule_task" in ToolSpecs.NOT_FOR_SUBAGENTS)
        assertTrue(ToolSpecs.all.single { it.name == "spawn_subagent" }.parameters.toString().contains("\"agent\""))
    }

    @Test fun customAgentModelResolution() {
        val ps = listOf(
            ProviderConfig("p1", ProviderType.OPENAI, "My OpenAI", "u", "k", "gpt-4o", listOf("gpt-4o", "gpt-4o-mini")),
            ProviderConfig("p2", ProviderType.OPENROUTER, "OR", "u", "k", "openai/gpt-4o-mini", listOf("deepseek/deepseek-chat", "anthropic/claude-haiku")),
            ProviderConfig("p3", ProviderType.DEEPSEEK, "DeepSeek", "u", "k", "deepseek-chat"))
        assertEquals(CustomAgents.ModelChoice(null, null), CustomAgents.resolveModel(null, ps, "p1"))
        assertEquals(CustomAgents.ModelChoice("p2", "deepseek/deepseek-chat"), CustomAgents.resolveModel("openrouter/deepseek/deepseek-chat", ps, "p1"))
        assertEquals(CustomAgents.ModelChoice("p1", "gpt-4o-mini"), CustomAgents.resolveModel("My OpenAI:gpt-4o-mini", ps, "p2"))
        assertEquals(CustomAgents.ModelChoice("p3", "deepseek-chat"), CustomAgents.resolveModel("deepseek-chat", ps, "p1"))     // default model of p3
        assertEquals(CustomAgents.ModelChoice("p1", "gpt-4o-mini"), CustomAgents.resolveModel("GPT-4o-mini", ps, "p1"))       // model list, parent first
        assertEquals(CustomAgents.ModelChoice("p2", "anthropic/claude-haiku"), CustomAgents.resolveModel("claude-haiku", ps, "p1"))
        val miss = CustomAgents.resolveModel("o9-ultra", ps, "p1")
        assertNull(miss.providerId); assertTrue(miss.note!!.contains("o9-ultra"))
    }

    // ================================================================== 4. Scheduled tasks

    private fun task(kind: String, zone: String, h: Int = 9, m: Int = 0, every: Int = 0, dow: Int = 1, at: Long = 0, anchor: Long = 0) =
        ScheduledTask("s1", "run tests", "proj", kind, atMillis = at, hour = h, minute = m, everyHours = every, dayOfWeek = dow, zone = zone, createdAt = anchor, anchorMillis = anchor)

    private fun ms(s: String, zone: String) = LocalDateTime.parse(s).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()
    private fun local(ms: Long, zone: String) = Instant.ofEpochMilli(ms).atZone(ZoneId.of(zone)).toLocalDateTime().toString()

    @Test fun scheduleComputationDailyWeeklyOnceTimezoneAndDst() {
        val ny = "America/New_York"
        // daily: later today, or tomorrow when the time passed (strictly after)
        assertEquals("2026-12-12T09:00", local(Schedules.next(task(Schedules.DAILY, ny), ms("2026-12-12T08:00", ny))!!, ny))
        assertEquals("2026-12-13T09:00", local(Schedules.next(task(Schedules.DAILY, ny), ms("2026-12-12T09:00", ny))!!, ny))
        // DST spring forward (2027-03-14 02:00 → 03:00 in New York): 09:00 stays 09:00 local, the day is 23 h long
        val before = Schedules.next(task(Schedules.DAILY, ny), ms("2027-03-13T10:00", ny))!!
        assertEquals("2027-03-14T09:00", local(before, ny))
        assertEquals(23 * 3_600_000L, before - ms("2027-03-13T09:00", ny))
        // a time inside the DST gap moves forward (02:30 → 03:30), never skipped
        assertEquals("2027-03-14T03:30", local(Schedules.next(task(Schedules.DAILY, ny, 2, 30), ms("2027-03-14T00:00", ny))!!, ny))
        // fall back (2026-11-01 01:00 happens twice): the earlier one, once
        val fb = Schedules.next(task(Schedules.DAILY, ny, 1, 30), ms("2026-11-01T00:00", ny))!!
        assertEquals("2026-11-01T01:30", local(fb, ny)); assertEquals(ZoneOffset.ofHours(-4), Instant.ofEpochMilli(fb).atZone(ZoneId.of(ny)).offset)
        assertEquals("2026-11-02T01:30", local(Schedules.next(task(Schedules.DAILY, ny, 1, 30), fb)!!, ny))
        // the task's own zone, not the device's: 09:00 Tehran = 05:30 UTC
        val teh = Schedules.next(task(Schedules.DAILY, "Asia/Tehran"), ms("2026-12-12T00:00", "UTC"))!!
        assertEquals("2026-12-12T05:30", local(teh, "UTC"))
        // weekly: next Monday 09:00 (2026-12-12 is a Saturday), same day when still ahead, next week when passed
        assertEquals("2026-12-14T09:00", local(Schedules.next(task(Schedules.WEEKLY, ny, dow = 1), ms("2026-12-12T12:00", ny))!!, ny))
        assertEquals("2026-12-12T18:00", local(Schedules.next(task(Schedules.WEEKLY, ny, 18, 0, dow = 6), ms("2026-12-12T12:00", ny))!!, ny))
        assertEquals("2026-12-19T09:00", local(Schedules.next(task(Schedules.WEEKLY, ny, dow = 6), ms("2026-12-12T12:00", ny))!!, ny))
        // once: in the future, then nothing
        val at = ms("2026-12-20T07:15", ny)
        assertEquals(at, Schedules.next(task(Schedules.ONCE, ny, at = at), ms("2026-12-12T00:00", ny)))
        assertNull(Schedules.next(task(Schedules.ONCE, ny, at = at), at))
        // every N hours counts real hours from the anchor (DST does not change the spacing)
        val anchor = ms("2027-03-13T22:00", ny)
        val h = task(Schedules.HOURS, ny, every = 6, anchor = anchor)
        assertEquals(anchor, Schedules.next(h, anchor - 1))
        assertEquals(anchor + 6 * 3_600_000L, Schedules.next(h, anchor))
        assertEquals(anchor + 12 * 3_600_000L, Schedules.next(h, anchor + 7 * 3_600_000L))
        assertEquals("2027-03-14T05:00", local(anchor + 6 * 3_600_000L, ny))   // 22:00 + 6 h across the gap
        // disabled / invalid → no run
        assertNull(Schedules.next(task(Schedules.DAILY, ny).copy(enabled = false), 0))
        assertNull(Schedules.next(task(Schedules.DAILY, ny, 25), 0))
        assertNotNull(Schedules.validate(task(Schedules.HOURS, ny, every = 0)))
        assertNotNull(Schedules.validate(task(Schedules.DAILY, "Mars/Base")))
        assertNull(Schedules.validate(task(Schedules.DAILY, ny)))
    }

    @Test fun scheduleToolArgsDescribeAndAfterRun() {
        val zone = ZoneId.of("Asia/Tehran")
        val now = ms("2026-12-12T16:00", "Asia/Tehran")
        val (d0, e) = Schedules.fromToolArgs("""{"prompt":"اجرای تست‌ها","schedule":"daily","time":"9:30","wifi_only":true}""", "proj", zone, now, "id1")
        assertNull(e); val d = d0!!
        assertEquals(Schedules.DAILY, d.kind); assertEquals(9 to 30, d.hour to d.minute); assertTrue(d.unmeteredOnly); assertEquals("agent", d.createdBy)
        assertEquals("2026-12-13T09:30", local(d.nextRunAt, "Asia/Tehran"))
        // once without date: today if still ahead, else tomorrow; past date refused
        assertEquals("2026-12-12T18:00", local(Schedules.fromToolArgs("""{"prompt":"p","schedule":"once","time":"18:00"}""", "p", zone, now, "i").first!!.atMillis, "Asia/Tehran"))
        assertEquals("2026-12-13T08:00", local(Schedules.fromToolArgs("""{"prompt":"p","schedule":"once","time":"08:00"}""", "p", zone, now, "i").first!!.atMillis, "Asia/Tehran"))
        assertTrue(Schedules.fromToolArgs("""{"prompt":"p","schedule":"once","time":"08:00","date":"2026-12-01"}""", "p", zone, now, "i").second!!.contains("past"))
        assertEquals(5, Schedules.fromToolArgs("""{"prompt":"p","schedule":"weekly","time":"10:00","weekday":"friday"}""", "p", zone, now, "i").first!!.dayOfWeek)
        assertEquals(6, Schedules.fromToolArgs("""{"prompt":"p","schedule":"weekly","time":"10:00","weekday":"شنبه"}""", "p", zone, now, "i").first!!.dayOfWeek)
        assertEquals(4, Schedules.fromToolArgs("""{"prompt":"p","schedule":"every_hours","every_hours":"4"}""", "p", zone, now, "i").first!!.everyHours)
        assertNotNull(Schedules.fromToolArgs("""{"prompt":"p","schedule":"every_hours","every_hours":500}""", "p", zone, now, "i").second)
        assertTrue(Schedules.fromToolArgs("""{"schedule":"daily","time":"9:00"}""", "p", zone, now, "i").second!!.contains("prompt"))
        assertTrue(Schedules.fromToolArgs("""{"prompt":"p","schedule":"daily"}""", "p", zone, now, "i").second!!.contains("HH:MM"))
        assertNotNull(Schedules.fromToolArgs("""{"prompt":"p","schedule":"monthly","time":"9:00"}""", "p", zone, now, "i").second)
        // plain-language description + approval message
        assertEquals("هر روز ساعت ۰۹:۳۰", Schedules.describe(d.copy(zone = java.util.TimeZone.getDefault().id), true))
        assertEquals("Every 6 hours", Schedules.describe(task(Schedules.HOURS, "UTC", every = 6), false))
        val msg = Schedules.approvalMessage(d, true)
        assertTrue(msg.startsWith("Why: ایجنت می‌خواد یه کار زمان‌بندی‌شده بسازه")); assertTrue(msg.substringAfter("\n\n").startsWith("اجرای تست‌ها"))
        assertEquals("schedule_task", PermPolicy.ALWAYS_ASK_TITLES.single())
        // always asks: every mode incl. Full auto, despite allowances
        PermMode.entries.forEach { m -> assertNotNull(PermPolicy.askingKindFor("schedule_task", m, PermKind.entries.toSet(), setOf(PermKind.SENSITIVE), PermKind.entries.toSet())) }
        assertTrue(PermPolicy.noChatAllow("schedule_task"))
        // after a run: log kept (max 20), next computed; a one-off turns itself off
        var t: ScheduledTask = d
        repeat(25) { i -> t = Schedules.afterRun(t, now + i, ScheduleLog(now + i, i % 2 == 0, "r$i", i.toLong())) }
        assertEquals(Schedules.MAX_LOG, t.log.size); assertEquals("r24", t.log.last().text); assertEquals(24L, t.lastChatId)
        assertTrue(t.enabled && t.nextRunAt > now)
        val once = Schedules.afterRun(task(Schedules.ONCE, "UTC", at = now + 1000), now + 1000, ScheduleLog(now, true, "queued"))
        assertFalse(once.enabled); assertEquals(0L, once.nextRunAt)
    }

    @Test fun scheduleStoreAndWorkRequest() {
        val f = File(tmp("sch"), "schedules.json")
        val s = ScheduleStore(f)
        val ny = "America/New_York"
        val t = task(Schedules.DAILY, ny).copy(unmeteredOnly = true, requiresCharging = true)
        s.put(t); s.put(t.copy(id = "s2", prompt = "x"))
        assertEquals(2, ScheduleStore(f).all().size)
        s.update("s1") { it.copy(enabled = false) }
        assertFalse(ScheduleStore(f).get("s1")!!.enabled)
        s.remove("s2"); assertNull(ScheduleStore(f).get("s2"))

        val now = ms("2026-12-12T08:00", ny)
        val req = ScheduleWork.request(t, now)!!
        val spec = req.workSpec
        assertEquals(3_600_000L, spec.initialDelay)
        assertEquals(androidx.work.NetworkType.UNMETERED, spec.constraints.requiredNetworkType)
        assertTrue(spec.constraints.requiresBatteryNotLow()); assertTrue(spec.constraints.requiresCharging())
        assertEquals("s1", spec.input.getString(ScheduleWork.KEY_ID))
        assertTrue(req.tags.contains(ScheduleWork.TAG) && req.tags.contains("${ScheduleWork.TAG}:s1"))
        assertEquals(androidx.work.NetworkType.CONNECTED, ScheduleWork.request(t.copy(unmeteredOnly = false, requiresCharging = false), now)!!.workSpec.constraints.requiredNetworkType)
        assertFalse(ScheduleWork.request(t.copy(requiresCharging = false), now)!!.workSpec.constraints.requiresCharging())
        assertNull(ScheduleWork.request(t.copy(enabled = false), now))
        assertNull(ScheduleWork.request(task(Schedules.ONCE, ny, at = now - 1), now))
        assertEquals("pa-schedule-s1", ScheduleWork.uniqueName("s1"))
        // schedule_task is an Agent-mode tool only
        assertTrue(ToolSpecs.forMode(AgentMode.AGENT).any { it.name == "schedule_task" })
        assertTrue(ToolSpecs.forMode(AgentMode.PLAN).none { it.name == "schedule_task" })
        assertFalse(ToolSpecs.allowed(AgentMode.ASK, "schedule_task"))
    }

    // ================================================================== 5. Model-call retry

    private class FakeHooks : NetRetry.Hooks {
        var clock = 0L; val waits = mutableListOf<Long>(); val attempts = mutableListOf<Int>()
        override fun waiting(attempt: Int, delayMs: Long, offline: Boolean, error: Throwable) { waits += delayMs; attempts += attempt }
        override fun now() = clock
        override suspend fun sleep(ms: Long) { clock += ms }
        override fun random() = 0.5
    }

    @Test fun modelRetryClassification() {
        listOf(500, 502, 503, 504, 529, 408, 429).forEach { assertEquals("$it", NetRetry.Kind.TRANSIENT, NetRetry.classify(LlmException("HTTP $it", it))) }
        listOf(400, 401, 403, 404, 402, 422).forEach { assertEquals("$it", NetRetry.Kind.FATAL, NetRetry.classify(LlmException("HTTP $it", it))) }
        // context-length errors are never retried, whatever the status
        assertEquals(NetRetry.Kind.FATAL, NetRetry.classify(LlmException("HTTP 400: This model's maximum context length is 128000 tokens", 400)))
        assertEquals(NetRetry.Kind.FATAL, NetRetry.classify(LlmException("HTTP 500: context_length_exceeded", 500)))
        assertEquals(NetRetry.Kind.FATAL, NetRetry.classify(LlmException("{\"type\":\"invalid_request_error\",\"message\":\"prompt is too long: 210000 tokens\"}")))
        // streamed error chunks: status read from the chunk, raw text unchanged
        val or = Json.parseToJsonElement("""{"message":"The model failed to generate a response","code":502,"type":"provider_unavailable"}""")
        val e1 = LlmErrors.fromStreamError(or)
        assertEquals(502, e1.code); assertEquals(or.toString(), e1.message); assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(e1))
        assertEquals(529, LlmErrors.code(Json.parseToJsonElement("""{"type":"overloaded_error","message":"Overloaded"}""")))
        assertEquals(429, LlmErrors.code(Json.parseToJsonElement("""{"error":{"code":"429","message":"Rate limit"}}""")))
        assertEquals(502, LlmErrors.code(Json.parseToJsonElement("""{"error":{"type":"provider_unavailable","message":"x"}}""")))
        assertEquals(401, LlmErrors.code(Json.parseToJsonElement("""{"type":"authentication_error","message":"invalid x-api-key"}""")))
        assertNull(LlmErrors.code(Json.parseToJsonElement("""{"message":"weird"}""")))
        assertEquals(NetRetry.Kind.FATAL, NetRetry.classify(LlmErrors.fromStreamError(Json.parseToJsonElement("""{"type":"authentication_error","message":"bad key"}"""))))
        // a code-less chunk still retries when it reads like a provider outage
        assertEquals(NetRetry.Kind.TRANSIENT, NetRetry.classify(LlmException("{\"message\":\"The model failed to generate a response\"}")))
    }

    @Test fun modelRetryBackoffBudgetAndOriginalError() = runBlocking<Unit> {
        // 2 s, 4 s, 8 s, 16 s … within about a minute, then the provider's own error (not a "network" wrapper)
        val h = FakeHooks()
        var calls = 0
        val err = LlmException("HTTP 502: {\"error\":{\"message\":\"The model failed to generate a response\",\"type\":\"provider_unavailable\"}}", 502)
        val thrown = runCatching { NetRetry.run(h, NetRetry.MODEL_BUDGET_MS) { calls++; throw err } }.exceptionOrNull()
        assertSame(err, thrown)
        assertEquals(listOf(2000L, 4000L, 8000L, 16000L, 30000L), h.waits)
        assertTrue(h.waits.sum() <= NetRetry.MODEL_BUDGET_MS); assertEquals(6, calls); assertEquals(listOf(1, 2, 3, 4, 5), h.attempts)
        // Retry-After is honoured
        val h2 = FakeHooks(); var n = 0
        assertEquals("ok", NetRetry.run(h2, NetRetry.MODEL_BUDGET_MS) { n++; if (n == 1) throw LlmException("HTTP 429", 429, 20); "ok" })
        assertEquals(listOf(20_000L), h2.waits)
        // no retry for 400 / 401 / context length
        val h3 = FakeHooks(); var c3 = 0
        runCatching { NetRetry.run(h3, NetRetry.MODEL_BUDGET_MS) { c3++; throw LlmException("HTTP 401", 401) } }
        runCatching { NetRetry.run(h3, NetRetry.MODEL_BUDGET_MS) { c3++; throw LlmException("HTTP 400: maximum context length exceeded", 400) } }
        assertEquals(2, c3); assertTrue(h3.waits.isEmpty())
        // a dead network is still reported as before (Exhausted)
        assertTrue(runCatching { NetRetry.run(FakeHooks(), 10_000) { throw SocketTimeoutException("t") } }.exceptionOrNull() is NetRetry.Exhausted)
        // Stop cancels a retry wait
        val job = kotlinx.coroutines.GlobalScope.launch {
            NetRetry.run(object : NetRetry.Hooks {}, NetRetry.MODEL_BUDGET_MS) { throw LlmException("HTTP 503", 503) }
        }
        kotlinx.coroutines.delay(200); job.cancel(); job.join()
        assertTrue(job.isCancelled)
    }
}
