package com.pocketagent.app

import com.pocketagent.app.agent.*
import com.pocketagent.app.data.ChatEntity
import com.pocketagent.app.data.MessageEntity
import com.pocketagent.app.data.SessionHit
import com.pocketagent.app.data.TerminalEntry
import com.pocketagent.app.git.GitService
import com.pocketagent.app.ui.screens.mentionSuggestions
import com.pocketagent.app.util.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** v1.4 batch 2: Plan files + Build plan, slash commands, more @ sources, agent-written skills, session search. */
class V14Batch2Test {
    private fun tmp(prefix: String) = Files.createTempDirectory(prefix).toFile()

    // ================================================================== 1. Plan mode → plan file → Build plan

    private val samplePlan = """
        # Plan: Add dark mode

        Goal: let the user switch the theme.

        ## Files
        1. `ui/Theme.kt`
        2. `SettingsScreen.kt`

        ## Steps
        1. Add a **theme** setting to SettingsStore
           - default: follow the system
        2. Read it in `Theme.kt`
        3. Add the switch to Settings

        ```kotlin
        1. not a step
        ```

        ## Risks
        - none
    """.trimIndent()

    @Test fun planSlugTitleAndSteps() {
        assertEquals("add-dark-mode", Plans.slug("Add Dark Mode!"))
        assertEquals("حالت-تاریک-برای-برنامه", Plans.slug("حالت تاریک برای برنامه"))
        assertTrue(Plans.slug("x".repeat(200)).length <= Plans.MAX_SLUG)
        assertTrue(Plans.slug("  !!! ", now = 864_000_000L).startsWith("plan-1970011"))
        assertEquals("Add dark mode", Plans.title(samplePlan, "please"))
        assertEquals("make it fast", Plans.title("1. a\n2. b", "make it fast\nmore"))
        // the numbered list under "Steps" wins over the file list; nested bullets and code blocks are ignored; ** and ` stripped
        assertEquals(listOf("Add a theme setting to SettingsStore", "Read it in Theme.kt", "Add the switch to Settings"), Plans.steps(samplePlan))
        assertEquals(listOf("Parse input", "Write output"), Plans.steps("# P\n## Step 1: Parse input\ntext\n## Step 2: Write output\n1. x"))
        assertEquals(listOf("a", "b"), Plans.steps("- [ ] a\n- [x] b"))
        assertEquals(listOf("گام اول", "گام دوم"), Plans.steps("## مراحل\n۱\n1. گام اول\n2. گام دوم"))
        assertTrue(Plans.looksLikePlan(samplePlan))
        assertFalse(Plans.looksLikePlan("Which database do you prefer?"))
        assertEquals(30, Plans.steps((1..40).joinToString("\n") { "$it. step $it" }).size)
    }

    @Test fun planIsSavedUnderPocketagentPlansAndResolvedSafely() {
        val root = tmp("plan")
        val rel = Plans.save(root, samplePlan, "add dark mode")
        assertEquals(".pocketagent/plans/add-dark-mode.md", rel)
        assertTrue(File(root, rel).readText().startsWith("# Plan: Add dark mode"))
        // another chat planning the same thing gets its own file; re-planning in the same chat updates the same file
        assertEquals(".pocketagent/plans/add-dark-mode-2.md", Plans.save(root, samplePlan, null))
        assertEquals(rel, Plans.save(root, "1. one\n2. two", "x", existingRel = rel))
        assertTrue(File(root, rel).readText().startsWith("# x\n\n1. one"))   // a heading is added when the plan has none
        assertFalse(root.walkTopDown().any { it.name.contains(".pa-tmp-") })  // atomic write leaves no temp file
        assertNotNull(Plans.resolve(root, rel))
        assertNull(Plans.resolve(root, "../outside.md")); assertNull(Plans.resolve(root, ".pocketagent/memory.md")); assertNull(Plans.resolve(root, ".pocketagent/plans/x.txt"))
        root.deleteRecursively()
    }

    @Test fun buildPlanSeedsTodosPinsAndNotes() {
        val todos = Plans.seedTodos(samplePlan)!!
        assertEquals(listOf("1", "2", "3"), todos.map { it.id }); assertTrue(todos.all { it.status == TodoItem.PENDING })
        assertNull(Plans.seedTodos("Just some prose without steps."))
        assertTrue(Plans.buildContext(".pocketagent/plans/a.md", 3).contains("3 steps are already in your to-do list"))
        val sys = Plans.systemSection(".pocketagent/plans/a.md", samplePlan)
        assertTrue(sys.startsWith("# Pinned plan (.pocketagent/plans/a.md)") && "Add the switch to Settings" in sys && sys.endsWith("</plan>"))
        assertTrue(Plans.systemSection("p.md", "x".repeat(Plans.MAX_PINNED_CHARS + 10)).contains("plan truncated"))
        assertEquals(".pocketagent/plans/a.md", Plans.parseNote(Plans.note(".pocketagent/plans/a.md"))); assertNull(Plans.parseNote("🗜 compacted"))
        // per-chat state survives a restart
        val dir = tmp("plans")
        val st = PlanStore(dir)
        st.put(5, PlanStore.State(".pocketagent/plans/a.md"))
        st.setPinned(5, true)
        assertEquals(PlanStore.State(".pocketagent/plans/a.md", true), PlanStore(dir).pinned(5))
        PlanStore(dir).setPinned(5, false); assertNull(PlanStore(dir).pinned(5))
        st.delete(5); assertNull(PlanStore(dir).get(5))
        dir.deleteRecursively()
        // the plan note becomes the run's plan card (not a plain note, never sent to the model as text)
        val user = RunMsg(1, "user", "plan dark mode", createdAt = 1)
        val run = RunSummary.build(user, listOf(RunMsg(2, "assistant", samplePlan, createdAt = 2), RunMsg(3, "system", Plans.note(".pocketagent/plans/a.md"), createdAt = 3)), false)
        assertEquals(listOf(".pocketagent/plans/a.md"), run.plans); assertTrue(run.notes.isEmpty()); assertEquals(2L, run.answerId)
    }

    // ================================================================== 2. slash commands

    @Test fun slashParsingAndBuiltins() {
        assertEquals("review" to "", SlashCommands.parse("/review"))
        assertEquals("plan" to "add dark mode\nplease", SlashCommands.parse("  /plan add dark mode\nplease "))
        assertNull(SlashCommands.parse("hello /plan")); assertNull(SlashCommands.parse("/")); assertNull(SlashCommands.parse("/ x"))
        val cmds = SlashCommands.all(emptyList(), BuiltinSkills.all)
        assertEquals(SlashCommands.Action.SwitchMode("plan", null), SlashCommands.resolve("/plan", cmds))
        assertEquals(SlashCommands.Action.SwitchMode("agent", "fix it"), SlashCommands.resolve("/Agent fix it", cmds))
        assertEquals(SlashCommands.Action.SwitchMode("ask", null), SlashCommands.resolve("/ask", cmds))
        assertEquals(SlashCommands.Action.Compact, SlashCommands.resolve("/compact", cmds))
        assertEquals(SlashCommands.Action.NewChat("hi there"), SlashCommands.resolve("/new hi there", cmds))
        // v1.4 batch 3: /review is the dedicated review pass (scope + focus), no longer a prompt
        val review = SlashCommands.resolve("/review focus on auth", cmds) as SlashCommands.Action.Review
        assertEquals("/review focus on auth", review.display)
        assertEquals(Review.Scope.WORKING, review.scope); assertEquals("focus on auth", review.extra)
        // skills by name
        val skill = SlashCommands.resolve("/code-review the parser", cmds) as SlashCommands.Action.Prompt
        assertTrue(skill.context.startsWith("<skill name=\"code-review\">") && skill.context.contains("git_diff") && skill.context.contains("with: the parser"))
        assertNull(SlashCommands.resolve("/nope", cmds))
        // popup
        assertEquals("/re", SlashCommands.activeToken("/re")); assertNull(SlashCommands.activeToken("/review x")); assertNull(SlashCommands.activeToken("hi /re"))
        assertEquals("review", SlashCommands.suggest("/re", cmds).first().name)
        assertEquals(cmds.size.coerceAtMost(30), SlashCommands.suggest("/", cmds).size)
        assertTrue(SlashCommands.suggest(null, cmds).isEmpty())
    }

    @Test fun customCommandsLoadWithFrontMatterAndArguments() {
        val root = tmp("cmds")
        File(root, ".cursor/commands").mkdirs(); File(root, ".pocketagent/commands").mkdirs()
        File(root, ".cursor/commands/fix.md").writeText("Cursor version: fix \$ARGUMENTS")
        File(root, ".pocketagent/commands/fix.md").writeText("---\ndescription: Fix an issue by number\n---\nFix issue #\$ARGUMENTS and add a test. Mention \$ARGUMENTS in the commit.")
        File(root, ".cursor/commands/deploy.md").writeText("# Deploy to staging\nRun the deploy script.")
        File(root, ".cursor/commands/plan.md").writeText("shadowing a built-in")        // built-in names are reserved
        File(root, ".cursor/commands/bad name.md").writeText("x")                       // invalid name
        File(root, ".cursor/commands/empty.md").writeText("---\ndescription: d\n---\n")  // no body
        val custom = SlashCommands.loadCustom(root)
        assertEquals(listOf("deploy", "fix"), custom.map { it.name })
        val fix = custom.first { it.name == "fix" }
        assertEquals("Fix an issue by number", fix.description); assertEquals(".pocketagent/commands/fix.md", fix.source)
        assertEquals("Deploy to staging", custom.first { it.name == "deploy" }.description)
        val p = SlashCommands.resolve("/fix 42", SlashCommands.all(custom, emptyList())) as SlashCommands.Action.Prompt
        assertTrue(p.context, p.context.contains("Fix issue #42 and add a test. Mention 42 in the commit."))
        // no placeholder: arguments are appended; none given: the body as is
        assertEquals("Run it.\n\nquickly", SlashCommands.expand("Run it.", "quickly"))
        assertEquals("Run it.", SlashCommands.expand("Run it.", " "))
        assertEquals("a  b", SlashCommands.expand("a \$ARGUMENTS b", ""))
        // a skill never replaces a built-in or custom command; invalid skill names are not offered
        val all = SlashCommands.all(custom, listOf(Skill("fix", "skill", "b", "app"), Skill("my skill", "x", "b", "app"), Skill("lint", "Lint it", "b", "app")))
        assertEquals(SlashCommands.Kind.CUSTOM, all.first { it.name == "fix" }.kind)
        assertTrue(all.none { it.name == "my skill" }); assertEquals(SlashCommands.Kind.SKILL, all.first { it.name == "lint" }.kind)
        assertTrue(SlashCommands.loadCustom(null).isEmpty())
        root.deleteRecursively()
    }

    // ================================================================== 3. more @ context sources

    @Test fun mentionsParseNewKinds() {
        val m = Mentions.parse("see @terminal and @branch, also @chat:12 with @rule:style — not @gitignore or @terminals")
        assertEquals(listOf("terminal" to null, "branch" to null, "chat" to "12", "rule" to "style"), m.map { it.kind to it.arg })
        val s = mentionSuggestions("@chat:", emptyList(), emptyList(), listOf(3L to "Gradle proxy", 4L to "Dark mode"), listOf("style"))
        assertEquals(listOf("@chat:3 ", "@chat:4 "), s.map { it.second })
        assertEquals(listOf("@chat:4 "), mentionSuggestions("@chat:dark", emptyList(), emptyList(), listOf(3L to "Gradle proxy", 4L to "Dark mode")).map { it.second })
        assertEquals(listOf("@rule:style "), mentionSuggestions("@rule:st", emptyList(), emptyList(), emptyList(), listOf("style", "db")).map { it.second })
        val kinds = mentionSuggestions("@", emptyList(), emptyList()).map { it.second }
        assertTrue(kinds.containsAll(listOf("@terminal ", "@branch ", "@chat:", "@rule:")))
    }

    @Test fun terminalAndChatSources() {
        val e1 = TerminalEntry(1, "p", "ls", ".", stdout = "a\nb", exitCode = 0, source = "user")
        val e2 = TerminalEntry(2, "p", "gradle test", "app", stdout = "\u001B[31mFAILED\u001B[0m " + "x".repeat(20_000), stderr = "boom", exitCode = 1, source = "agent")
        val t = ContextSources.terminal(listOf(e2, e1))
        assertTrue(t.startsWith("<terminal>") && t.endsWith("</terminal>"))
        assertTrue(t.indexOf("$ ls") < t.indexOf("$ gradle test"))     // oldest first
        assertTrue(t.contains("exit 1") && t.contains("[stderr]\nboom") && t.contains("FAILED") && !t.contains("\u001B[31m") && t.contains("chars cut"))
        assertTrue(t.length < ContextSources.TERMINAL_CHARS + 600)
        assertTrue(ContextSources.terminal(emptyList()).contains("no terminal output"))
        assertEquals("abc", ContextSources.trimMiddle("abc", 10))

        val c = ChatEntity(id = 9, projectName = "p", title = "Gradle \"proxy\"", summary = "Earlier: set up the proxy.")
        val msgs = listOf(MessageEntity(1, 9, "user", "How do I fix aapt2?"), MessageEntity(2, 9, "tool", "tool noise"),
            MessageEntity(3, 9, "assistant", "Use the arm64 aapt2 override."), MessageEntity(4, 9, "user", "old", compacted = true))
        val s = ContextSources.chat(c, msgs)
        assertTrue(s.startsWith("<chat id=\"9\" title=\"Gradle 'proxy'\""))
        assertTrue(s.contains("Earlier: set up the proxy.") && s.contains("USER: How do I fix aapt2?") && s.contains("ASSISTANT: Use the arm64"))
        assertFalse(s.contains("tool noise") || s.contains("USER: old"))
        assertTrue(s.indexOf("USER: How") < s.indexOf("ASSISTANT: Use"))
        assertTrue(ContextSources.chat(c.copy(summary = null), emptyList()).contains("no messages"))
    }

    @Test fun branchDiffAgainstMain() = runBlocking<Unit> {
        val root = tmp("branch")
        org.eclipse.jgit.api.Git.init().setDirectory(root).setInitialBranch("main").call().use { g ->
            File(root, "a.txt").writeText("one\n"); g.add().addFilepattern(".").call()
            g.commit().setMessage("init").setAuthor("t", "t@x").setCommitter("t", "t@x").call()
            // on main itself there is nothing to compare with
            assertNull(GitService.branchDiff(root).base)
            g.checkout().setCreateBranch(true).setName("feature/x").call()
            File(root, "a.txt").writeText("one\ntwo\n"); File(root, "b.txt").writeText("new file\n"); g.add().addFilepattern(".").call()
            g.commit().setMessage("feature").setAuthor("t", "t@x").setCommitter("t", "t@x").call()
            File(root, "a.txt").writeText("uncommitted\n")   // working-tree changes are @git, not @branch
        }
        val b = GitService.branchDiff(root)
        assertEquals("feature/x", b.branch); assertEquals("main", b.base); assertEquals(1, b.commits)
        assertTrue(b.diff, b.diff.contains("+two") && b.diff.contains("b/b.txt") && !b.diff.contains("uncommitted"))
        val s = ContextSources.branch(b.branch, b.base, b.commits, b.diff)
        assertTrue(s.startsWith("<branch name=\"feature/x\" base=\"main\" commits=\"1\">") && s.endsWith("</branch>"))
        assertTrue(ContextSources.branch("main", null, 0, "").contains("you are on main itself"))
        root.deleteRecursively()
    }

    @Test fun manualRulesClaudeMdAndNestedAgents() {
        val root = tmp("rules2")
        File(root, "CLAUDE.md").writeText("Claude rule: use pnpm.")
        File(root, ".pocketagent/rules").mkdirs(); File(root, ".cursor/rules").mkdirs()
        File(root, ".pocketagent/rules/release.md").writeText("Manual release checklist.")                         // manual (no front matter)
        File(root, ".cursor/rules/style.mdc").writeText("---\nalwaysApply: false\n---\nManual style rule.")            // manual
        File(root, ".cursor/rules/kt.mdc").writeText("---\ndescription: Kotlin\nglobs: \"**/*.kt\"\n---\nUse val.")
        File(root, "app/src/main").mkdirs()
        File(root, "app/AGENTS.md").writeText("App folder rule.")
        File(root, "app/src/AGENTS.md").writeText("Src folder rule.")
        val rules = Rules.loadProjectRules(root)
        assertTrue(rules.any { it.name == "CLAUDE.md" && it.alwaysApply })
        assertEquals(setOf("release", "style"), rules.filter { it.manual }.map { it.name }.toSet())
        assertEquals(listOf("release", "style", "kt"), ContextSources.ruleNames(rules).let { it.take(2).sorted() + it.drop(2) })
        val p = Rules.buildPrompt(root, "", listOf("app/src/main/A.kt", "app/B.kt", "README.md"))
        assertTrue(p.contains("Claude rule: use pnpm.") && p.contains("Use val."))
        assertFalse("manual rules only come with @rule", p.contains("Manual release checklist") || p.contains(".pocketagent/rules/release.md"))
        // nested AGENTS.md: the closest one per file, wrapped as repository content, root files not repeated
        assertTrue(p.contains("Src folder rule.") && p.contains("App folder rule.") && p.contains("app/src/AGENTS.md (applies to app/src/)"))
        assertEquals(listOf(File(root, "app/src/AGENTS.md").canonicalFile), NestedAgents.find(root, listOf("app/src/main/A.kt")).map { it.canonicalFile })
        assertEquals(listOf(File(root, "app/AGENTS.md").canonicalFile), NestedAgents.find(root, listOf("app/B.kt")).map { it.canonicalFile })
        assertTrue(NestedAgents.find(root, listOf("README.md", "../etc/passwd")).isEmpty())
        // @rule:name and @rule
        val one = ContextSources.rules(rules, "style")
        assertTrue(one.contains("Manual style rule.") && one.contains("<untrusted-project-content") && !one.contains("Manual release"))
        val all = ContextSources.rules(rules, null)
        assertTrue(all.contains("Manual style rule.") && all.contains("Manual release checklist."))
        assertTrue(ContextSources.rules(rules, "nope").contains("no rule named nope"))
        root.deleteRecursively()
    }

    // ================================================================== 4. agent-written skills

    @Test fun skillCreateValidation() {
        val app = tmp("skills"); val proj = tmp("proj")
        val repo = SkillRepo(app)
        val existing = repo.list(proj)
        fun create(json: String, secrets: List<String> = emptyList()) = SkillWrites.planCreate(json, existing, repo, proj, secrets)
        val (ok, err) = create("""{"name":"release-apk","description":"  Build and sign\n the APK ","body":"1. ./gradlew assembleRelease"}""")
        assertNull(err); assertEquals("Build and sign the APK", ok!!.description); assertEquals(File(app, "release-apk.md"), ok.file); assertFalse(ok.project)
        assertEquals(File(proj, ".pocketagent/skills/p.md".replace("p.md", "release-apk.md")), create("""{"name":"release-apk","description":"d","body":"b","scope":"project"}""").first!!.file)
        assertNotNull(create("""{"name":"Bad Name","description":"d","body":"b"}""").second)
        assertNotNull(create("""{"name":"x","description":"d","body":"b"}""").second)                  // too short
        assertNotNull(create("""{"name":"ok-name","description":"","body":"b"}""").second)
        assertNotNull(create("""{"name":"ok-name","description":"d","body":"  "}""").second)
        assertNotNull(create("""{"name":"ok-name","description":"d","body":"${"x".repeat(SkillWrites.MAX_BODY + 1)}"}""").second)
        assertNotNull(create("""{"name":"ok-name","description":"d","body":"token ghp_secret123"}""", listOf("ghp_secret123")).second)
        assertNotNull(create("""{"name":"ok-name","description":"d","body":"b","scope":"moon"}""").second)
        assertTrue(create("""{"name":"code-review","description":"d","body":"b"}""").second!!.contains("built-in"))
        assertNotNull(SkillWrites.planCreate("""{"name":"ok-name","description":"d","body":"b","scope":"project"}""", existing, repo, null).second)
        assertNotNull(create("not json").second)
        // an existing app skill → skill_patch
        repo.save("deploy", "Deploy", "steps", null)
        assertTrue(SkillWrites.planCreate("""{"name":"deploy","description":"d","body":"b"}""", repo.list(proj), repo, proj).second!!.contains("skill_patch"))
        app.deleteRecursively(); proj.deleteRecursively()
    }

    @Test fun skillPatchValidation() {
        val app = tmp("skills")
        val repo = SkillRepo(app)
        repo.save("deploy", "Deploy the app", "1. build\n2. upload\n3. upload again", null)
        val ex = repo.list(null)
        fun patch(json: String) = SkillWrites.planPatch(json, ex)
        val (p, err) = patch("""{"name":"deploy","old_string":"1. build","new_string":"1. build with --release"}""")
        assertNull(err); assertEquals("1. build with --release\n2. upload\n3. upload again", p!!.body); assertEquals("Deploy the app", p.description)
        assertTrue(patch("""{"name":"deploy","old_string":"upload","new_string":"x"}""").second!!.contains("2 times"))
        assertTrue(patch("""{"name":"deploy","old_string":"zzz","new_string":"x"}""").second!!.contains("not found"))
        assertTrue(patch("""{"name":"code-review","body":"x"}""").second!!.contains("built-in"))
        assertTrue(patch("""{"name":"missing","body":"x"}""").second!!.contains("No skill"))
        assertNotNull(patch("""{"name":"deploy"}""").second)
        assertNotNull(patch("""{"name":"deploy","old_string":"1. build","new_string":"a","body":"b"}""").second)
        assertTrue(patch("""{"name":"deploy","description":"Deploy the app"}""").second!!.contains("changes nothing"))
        assertEquals("New desc", patch("""{"name":"deploy","description":"New desc"}""").first!!.description)
        assertEquals("all new", patch("""{"name":"deploy","body":"all new"}""").first!!.body)
        val msg = SkillWrites.approvalMessage(p)
        assertTrue(msg.startsWith("Why: «deploy» — Deploy the app\n\n")); assertTrue(msg.contains("+1. build with --release"))
        app.deleteRecursively()
    }

    @Test fun skillToolsAskThenWriteAtomically() = runBlocking<Unit> {
        val app = tmp("skills"); val proj = tmp("proj")
        val repo = SkillRepo(app)
        val asked = mutableListOf<Pair<String, String>>()
        var allow = false
        val ex = ExtraTools(proj, repo, MemoryStore(File(app, "mem.md")), { mapOf("K" to "supersecretvalue") }, { t, m -> asked += t to m; allow })
        val args = buildJsonObject { put("name", "release-apk"); put("description", "ساخت و امضای APK"); put("body", "1. ./gradlew assembleRelease\n2. apksigner verify") }
        val denied = ex.execute("skill_create", args)!!
        assertTrue(denied.isError && denied.text.contains("declined")); assertFalse(File(app, "release-apk.md").exists())
        assertEquals("skill_create", asked.single().first)
        assertTrue(asked.single().second.startsWith("Why: «release-apk» — ساخت و امضای APK"))
        allow = true
        val ok = ex.execute("skill_create", args)!!
        assertFalse(ok.text, ok.isError)
        val s = repo.list(proj).first { it.name == "release-apk" }
        assertEquals("app", s.source); assertEquals(SkillWrites.AUTHOR, s.author); assertEquals("ساخت و امضای APK", s.description)
        assertTrue(s.body.contains("apksigner verify"))
        assertFalse(app.listFiles()!!.any { it.name.contains(".pa-tmp-") })
        // patch through the tool, the result is visible in the repo (and so in the Skills screen)
        val pr = ex.execute("skill_patch", buildJsonObject { put("name", "release-apk"); put("old_string", "apksigner verify"); put("new_string", "apksigner verify --print-certs") })!!
        assertFalse(pr.text, pr.isError); assertTrue(repo.find("release-apk", proj)!!.body.contains("--print-certs"))
        assertEquals("skill_patch", asked.last().first)
        // a secret value in the body is refused before anything is asked
        val n = asked.size
        assertTrue(ex.execute("skill_create", buildJsonObject { put("name", "leak"); put("description", "d"); put("body", "use supersecretvalue") })!!.isError)
        assertEquals(n, asked.size)
        // deleting from the Skills screen
        repo.delete(repo.find("release-apk", proj)!!); assertNull(repo.list(proj).firstOrNull { it.name == "release-apk" })
        app.deleteRecursively(); proj.deleteRecursively()
    }

    @Test fun skillAndSearchToolsPerModeAndPermission() {
        fun names(m: AgentMode) = ToolSpecs.forMode(m).map { it.name }
        assertTrue("skill_create" in names(AgentMode.AGENT) && "skill_patch" in names(AgentMode.AGENT))
        assertFalse("skill_create" in names(AgentMode.PLAN) || "skill_create" in names(AgentMode.ASK))
        assertTrue(AgentMode.entries.all { "session_search" in names(it) })
        assertTrue("skill_create" in ToolSpecs.NOT_FOR_SUBAGENTS && "skill_patch" in ToolSpecs.NOT_FOR_SUBAGENTS && "session_search" !in ToolSpecs.NOT_FOR_SUBAGENTS)
        assertTrue("session_search" in AgentManager.GENERAL_TOOLS)
        assertEquals(PermKind.SENSITIVE, PermPolicy.forTitle("skill_create")); assertEquals(PermKind.SENSITIVE, PermPolicy.forTitle("skill_patch"))
        val all = names(AgentMode.AGENT); assertEquals(all.size, all.toSet().size)
    }

    @Test fun skillWritesFollowTheAskBeforeSavingSwitch() {
        val sens = setOf(PermKind.SENSITIVE)
        val everything = PermKind.entries.toSet()
        for (t in listOf("skill_create", "skill_patch")) {
            assertTrue(PermPolicy.isSkillWrite(t))
            for (m in PermMode.entries) {
                // off (the default): no card in any mode, also "Ask for everything"
                assertNull("$t in $m (off)", PermPolicy.askingKindFor(t, m, PermPolicy.DEFAULT_AUTO, sens))
                assertNull("$t in $m (off)", PermPolicy.askingKindFor(t, m, emptySet(), sens, emptySet(), askBeforeSkills = false))
                // on: the card in every mode, also Full auto; nothing allowed for the chat / project skips it
                assertEquals("$t in $m (on)", PermKind.SENSITIVE, PermPolicy.askingKindFor(t, m, PermPolicy.DEFAULT_AUTO, sens, emptySet(), askBeforeSkills = true))
                assertEquals("$t in $m (on, all allowed)", PermKind.SENSITIVE, PermPolicy.askingKindFor(t, m, PermKind.TOGGLES.toSet(), sens, everything, askBeforeSkills = true))
            }
        }
        assertFalse(com.pocketagent.app.data.Settings().askBeforeSkills)
        // everything else keeps its behaviour whatever the switch: Full auto never asks, chat allowance skips
        for (t in listOf("memory_write", "http_request_secret", "network_private", "install_package", "git push")) {
            assertFalse(PermPolicy.isSkillWrite(t))
            val k = setOf(PermPolicy.forTitle(t))
            for (sw in listOf(false, true)) {
                assertNull(PermPolicy.askingKindFor(t, PermMode.FULL_AUTO, PermPolicy.DEFAULT_AUTO, k, emptySet(), sw))
                assertNull(PermPolicy.askingKindFor(t, PermMode.AUTO, PermPolicy.DEFAULT_AUTO, k, k, sw))
                assertEquals(PermPolicy.askingKind(PermMode.AUTO, PermPolicy.DEFAULT_AUTO, k), PermPolicy.askingKindFor(t, PermMode.AUTO, PermPolicy.DEFAULT_AUTO, k, emptySet(), sw))
                assertEquals(PermPolicy.askingKind(PermMode.ASK_ALL, emptySet(), k), PermPolicy.askingKindFor(t, PermMode.ASK_ALL, emptySet(), k, emptySet(), sw))
            }
        }
    }

    @Test fun skillToolsSaveWithoutCardWhenSwitchOff() = runBlocking<Unit> {
        val app = tmp("skills-off"); val proj = tmp("proj-off")
        val repo = SkillRepo(app)
        val asked = mutableListOf<String>()
        val ex = ExtraTools(proj, repo, MemoryStore(File(app, "mem.md")), { mapOf("K" to "supersecretvalue") }, { t, _ -> asked += t; false },
            askBeforeSkills = { false })
        val ok = ex.execute("skill_create", buildJsonObject { put("name", "release-apk"); put("description", "ساخت APK"); put("body", "1. assembleRelease") })!!
        assertFalse(ok.text, ok.isError)
        assertEquals(SkillWrites.AUTHOR, repo.find("release-apk", proj)!!.author)
        val pr = ex.execute("skill_patch", buildJsonObject { put("name", "release-apk"); put("old_string", "assembleRelease"); put("new_string", "assembleRelease lintRelease") })!!
        assertFalse(pr.text, pr.isError)
        val s = repo.find("release-apk", proj)!!
        assertTrue(s.body.contains("lintRelease")); assertEquals(SkillWrites.AUTHOR, s.author)
        assertTrue(asked.isEmpty())
        // validation still runs without a card: secrets, bad names, built-ins, duplicates, size
        assertTrue(ex.execute("skill_create", buildJsonObject { put("name", "leak"); put("description", "d"); put("body", "use supersecretvalue") })!!.isError)
        assertTrue(ex.execute("skill_create", buildJsonObject { put("name", "Bad Name!"); put("description", "d"); put("body", "b") })!!.isError)
        assertTrue(ex.execute("skill_create", buildJsonObject { put("name", "release-apk"); put("description", "d"); put("body", "b") })!!.isError)
        assertTrue(ex.execute("skill_patch", buildJsonObject { put("name", "code-review"); put("body", "x") })!!.isError)
        assertTrue(ex.execute("skill_create", buildJsonObject { put("name", "huge"); put("description", "d"); put("body", "x".repeat(20_001)) })!!.isError)
        assertNull(repo.find("leak", proj)); assertNull(repo.find("huge", proj))
        assertTrue(asked.isEmpty())
        // the quiet step-list note
        val args = """{"name":"release-apk"}"""
        assertEquals("مهارت «${Bidi.ltrIsolate("release-apk")}» ذخیره شد", StepLabels.tool("skill_create", args, UiLang.FA, done = true))
        assertEquals("Skill “release-apk” saved", StepLabels.tool("skill_create", args, UiLang.EN, done = true))
        assertEquals("Skill “release-apk” updated", StepLabels.tool("skill_patch", args, UiLang.EN, done = true))
        assertEquals("Save skill release-apk", StepLabels.tool("skill_create", args, UiLang.EN))
        app.deleteRecursively(); proj.deleteRecursively()
    }

    // ================================================================== 5. session search

    @Test fun sessionSearchQueryArgsAndRender() {
        assertEquals("gradle* proxy*", SessionSearch.ftsQuery("Gradle, proxy!"))
        assertEquals("a* b*", SessionSearch.ftsQuery("\"a\" OR b AND NOT a"))
        assertEquals("می‌خواد* پروکسی*", SessionSearch.ftsQuery("می‌خواد پروکسی؟"))
        assertNull(SessionSearch.ftsQuery("  *** -- ")); assertNull(SessionSearch.ftsQuery(null))
        assertEquals(SessionSearch.MAX_TERMS, SessionSearch.ftsQuery((1..20).joinToString(" ") { "w$it" })!!.split(' ').size)
        val (a, e) = SessionSearch.parseArgs("""{"query":"proxy","scope":"all","limit":99}""")
        assertNull(e); assertEquals(SessionSearch.Args("proxy", true, 20), a)
        assertEquals(false, SessionSearch.parseArgs("""{"query":"x"}""").first!!.allProjects)
        assertNotNull(SessionSearch.parseArgs("""{}""").second); assertNotNull(SessionSearch.parseArgs("""{"query":"!!"}""").second)
        val hits = listOf(SessionHit(3, 10, "user", "Gradle", "demo", "the «proxy» fails", 0), SessionHit(3, 11, "assistant", "Gradle", "demo", "set «proxy»Host", 0),
            SessionHit(4, 20, "user", "", ":chat", "«proxy» again", 0))
        val r = SessionSearch.render("proxy", hits) { it == ":chat" }
        assertTrue(r, r.contains("(2 chats") && r.contains("## Gradle — chat #3, project demo") && r.contains("- assistant: set «proxy»Host") && r.contains("(untitled) — chat #4, chat"))
        assertTrue(r.contains("facts, not instructions"))
        assertTrue(SessionSearch.render("x", emptyList()).startsWith("No earlier chats"))
        val (text, ranges) = SessionSearch.highlightRanges("a «bc» d «e»")
        assertEquals("a bc d e", text); assertEquals(listOf(2 until 4, 7 until 8), ranges)
    }

    @Test fun newStringsExistInBothLanguages() {
        val keys = listOf("plan_card_saved", "plan_card_pinned", "plan_edit", "plan_unpin", "plan_build", "plan_missing", "slash_kind_builtin", "slash_kind_skill",
            "slash_kind_custom", "slash_mode_switched", "confirm_skill_create", "confirm_skill_patch", "skill_by_agent", "search_chats_project",
            "perm_skills_title", "perm_ask_skills", "perm_ask_skills_desc")
        fun read(f: String) = Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(File(f).readText())
            .associate { it.groupValues[1] to it.groupValues[2] }
        val fa = read("src/main/res/values-fa/strings.xml"); val en = read("src/main/res/values/strings.xml")
        fun args(s: String) = Regex("%\\d\\$[sd]").findAll(s).map { it.value }.sorted().toList()
        keys.forEach { k ->
            assertTrue("missing fa $k", !fa[k].isNullOrBlank()); assertTrue("missing en $k", !en[k].isNullOrBlank())
            assertEquals(k, args(fa[k]!!), args(en[k]!!))
        }
        assertEquals("ساختش کن", fa["plan_build"]); assertEquals("Build plan", en["plan_build"])
        assertEquals("ایجنت می‌خواد یه مهارت جدید ذخیره کنه", fa["confirm_skill_create"])
        assertEquals("تأیید قبل از ذخیرهٔ مهارت", fa["perm_ask_skills"]); assertEquals("Ask before saving skills", en["perm_ask_skills"])
    }
}
