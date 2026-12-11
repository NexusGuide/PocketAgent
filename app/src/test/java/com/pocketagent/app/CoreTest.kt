package com.pocketagent.app

import com.pocketagent.app.agent.*
import com.pocketagent.app.index.CodeIndex
import com.pocketagent.app.mcp.*
import com.pocketagent.app.util.Markdown
import com.pocketagent.app.util.Mentions
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import java.io.File
import com.pocketagent.app.git.GitService
import com.pocketagent.app.llm.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

/** JVM smoke tests for the non-UI core (LLM streaming parsers, tools, JGit). */
class CoreTest {
    private fun sse(vararg events: String) = events.joinToString("") { "data: $it\n\n" }

    @Test fun openAiStreamingTextAndTools() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse(
            """{"choices":[{"index":0,"delta":{"role":"assistant","content":"Hel"}}]}""",
            """{"choices":[{"index":0,"delta":{"content":"lo"}}]}""",
            """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"read_file","arguments":"{\"pa"}}]}}]}""",
            """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"th\":\"a.txt\"}"}}]},"finish_reason":"tool_calls"}]}""",
            """{"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":7}}""",
            "[DONE]")))
        server.start()
        val p = ProviderConfig("1", ProviderType.OPENAI, "t", server.url("/v1").toString(), "k", "gpt")
        val deltas = StringBuilder()
        val r = LlmClients.forProvider(p).complete(LlmRequest("gpt", "sys", listOf(LlmMessage("user", "hi")),
            listOf(ToolSpec("read_file", "d", buildJsonObject { put("type", "object") })))) { deltas.append(it) }
        assertEquals("Hello", r.text); assertEquals("Hello", deltas.toString())
        assertEquals(1, r.toolCalls.size); assertEquals("read_file", r.toolCalls[0].name)
        assertEquals("{\"path\":\"a.txt\"}", r.toolCalls[0].arguments)
        assertEquals(12L, r.inputTokens); assertEquals(7L, r.outputTokens)
        val req = server.takeRequest()
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer k", req.getHeader("Authorization"))
        assertTrue(req.body.readUtf8().contains("\"tools\""))
        server.shutdown()
    }

    @Test fun anthropicStreamingTextAndTools() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":20,\"output_tokens\":1}}}\n\n" +
            "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n" +
            "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hi \"}}\n\n" +
            "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"tool_use\",\"id\":\"tu_1\",\"name\":\"list_dir\",\"input\":{}}}\n\n" +
            "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"path\\\": \\\".\\\"}\"}}\n\n" +
            "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},\"usage\":{\"output_tokens\":30}}\n\n" +
            "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n"))
        server.start()
        val p = ProviderConfig("2", ProviderType.ANTHROPIC, "a", server.url("/v1").toString(), "key", "claude")
        val r = LlmClients.forProvider(p).complete(LlmRequest("claude", "sys", listOf(
            LlmMessage("user", "hi"),
            LlmMessage("assistant", "", listOf(ToolCall("x1", "git_status", "{}"))),
            LlmMessage("tool", "clean", toolCallId = "x1"),
        ))) {}
        assertEquals("Hi ", r.text)
        assertEquals("list_dir", r.toolCalls.single().name)
        assertEquals("{\"path\": \".\"}", r.toolCalls.single().arguments)
        assertEquals(20L, r.inputTokens); assertEquals(30L, r.outputTokens)
        val req = server.takeRequest()
        assertEquals("/v1/messages", req.path); assertEquals("key", req.getHeader("x-api-key"))
        val body = req.body.readUtf8()
        assertTrue(body, body.contains("tool_result") && body.contains("tool_use"))
        server.shutdown()
    }

    @Test fun toolsAndGit() = runBlocking {
        val dir = Files.createTempDirectory("pa").toFile()
        val exec = ToolExecutor(dir, { null }, { "Tester" to "t@example.com" }, { _, _ -> true })
        GitService.init(dir)
        val w = exec.execute("write_file", """{"path":"src/Main.kt","content":"fun main() {\n  println(\"hi\")\n}\n"}""")
        assertNotNull(w.change); exec.apply(w.change!!)
        assertTrue(exec.execute("read_file", """{"path":"src/Main.kt"}""").text.contains("println"))
        val e = exec.execute("edit_file", """{"path":"src/Main.kt","old_string":"\"hi\"","new_string":"\"hello\""}""")
        assertNotNull(e.text, e.change); exec.apply(e.change!!)
        assertTrue(exec.execute("search_code", """{"pattern":"hel+o"}""").text.contains("src/Main.kt:2"))
        assertTrue(exec.execute("list_dir", """{"recursive":true}""").text.contains("Main.kt"))
        assertTrue(exec.execute("read_file", """{"path":"../etc/passwd"}""").isError)
        assertTrue(exec.execute("git_status", "{}").text.contains("src/Main.kt"))
        assertTrue(exec.execute("git_commit", """{"message":"init"}""").text.startsWith("Committed"))
        assertTrue(exec.execute("github_create_branch", """{"name":"fix/x"}""").text.contains("created"))
        assertEquals("fix/x", GitService.currentBranch(dir))
        val e2 = exec.execute("edit_file", """{"path":"src/Main.kt","old_string":"hello","new_string":"bye"}""")
        exec.apply(e2.change!!)
        assertTrue(exec.execute("git_diff", "{}").text.contains("+  println(\"bye\")"))
        assertEquals(Pair("o", "r"), GitService.parseGithub("https://github.com/o/r.git"))
        assertEquals(Pair("o", "r"), GitService.parseGithub("git@github.com:o/r.git"))
        dir.deleteRecursively(); Unit
    }

    @Test fun jgitCloneRealRepo() = runBlocking {
        val dir = Files.createTempDirectory("clone").toFile().resolve("repo")
        try {
            GitService.clone("https://github.com/octocat/Hello-World.git", dir, null) { println("progress: $it") }
            assertTrue(dir.resolve("README").exists())
            println("clone OK; branch=" + GitService.currentBranch(dir) + " log=" + GitService.log(dir, 2))
        } catch (e: org.eclipse.jgit.api.errors.TransportException) {
            org.junit.Assume.assumeNoException("clone skipped (network)", e)   // v1.3.4 (TEST-02): reported as skipped
        } finally { dir.parentFile.deleteRecursively() }
        Unit
    }

    // ------------------------------------------------------------------ v1.0 tests

    @Test fun mcpJsonRpcBuildAndParse() {
        val req = JsonRpc.request(7, "tools/call", buildJsonObject { put("name", "x") })
        assertEquals("2.0", req["jsonrpc"]!!.jsonPrimitive.content)
        assertEquals(7L, req["id"]!!.jsonPrimitive.long)
        assertEquals("tools/call", req["method"]!!.jsonPrimitive.content)
        assertNull(JsonRpc.notification("notifications/initialized")["id"])
        assertEquals(JsonRpc.PROTOCOL_VERSION, JsonRpc.initializeParams()["protocolVersion"]!!.jsonPrimitive.content)
        // batch + sse parsing
        val batch = """[{"jsonrpc":"2.0","id":1,"result":{"a":1}},{"jsonrpc":"2.0","id":2,"result":{"b":2}}]"""
        assertEquals(2, JsonRpc.resultOf(JsonRpc.findInJson(batch, 2)!!)["b"]!!.jsonPrimitive.int)
        val sse = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\nevent: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":5,\"result\":{\"ok\":true}}\n\n"
        assertTrue(JsonRpc.resultOf(JsonRpc.findInSse(sse, 5)!!)["ok"]!!.jsonPrimitive.boolean)
        // error
        val err = AppJsonParse("""{"jsonrpc":"2.0","id":3,"error":{"code":-32601,"message":"Method not found"}}""")
        try { JsonRpc.resultOf(err); fail() } catch (e: McpException) { assertTrue(e.message!!.contains("Method not found")) }
        // tools + call results
        val tools = JsonRpc.parseTools(AppJsonParse("""{"tools":[{"name":"search","description":"d","inputSchema":{"type":"object","properties":{"q":{"type":"string"}}}},{"name":"noschema"}]}"""))
        assertEquals(listOf("search", "noschema"), tools.map { it.name })
        assertEquals("object", tools[1].inputSchema["type"]!!.jsonPrimitive.content)
        val (txt, isErr) = JsonRpc.callResultText(AppJsonParse("""{"content":[{"type":"text","text":"hello"},{"type":"image","mimeType":"image/png","data":"xx"}],"isError":true}"""))
        assertTrue(txt.contains("hello") && txt.contains("[image image/png]")); assertTrue(isErr)
        assertEquals("GitHub_MCP__create_issue", JsonRpc.namespaced("GitHub MCP", "create_issue"))
        assertTrue(JsonRpc.namespaced("a".repeat(50), "b".repeat(80)).length <= 64)
    }

    private fun AppJsonParse(s: String) = com.pocketagent.app.data.AppJson.parseToJsonElement(s).jsonObject

    /** A tiny Streamable-HTTP MCP server: JSON for initialize/tools/call, SSE for tools/list, session header. */
    @Test fun mcpClientAgainstMockServer() = runBlocking {
        val server = MockWebServer()
        val seenSessions = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                if (request.method == "DELETE") return MockResponse().setResponseCode(200)
                val o = com.pocketagent.app.data.AppJson.parseToJsonElement(body).jsonObject
                val id = o["id"]?.jsonPrimitive?.long
                seenSessions += request.getHeader("Mcp-Session-Id")
                assertEquals("Bearer t0k", request.getHeader("Authorization"))
                assertTrue(request.getHeader("Accept")!!.contains("text/event-stream"))
                return when (o["method"]!!.jsonPrimitive.content) {
                    "initialize" -> MockResponse().setHeader("Content-Type", "application/json").setHeader("Mcp-Session-Id", "sess-1")
                        .setBody("""{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"mock","version":"0.1"}}}""")
                    "notifications/initialized" -> MockResponse().setResponseCode(202)
                    "tools/list" -> MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"tools\":[{\"name\":\"echo\",\"description\":\"Echo text\",\"inputSchema\":{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"]}}]}}\n\n")
                    "tools/call" -> {
                        val args = o["params"]!!.jsonObject["arguments"]!!.jsonObject
                        MockResponse().setHeader("Content-Type", "application/json")
                            .setBody("""{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"echo: ${args["text"]!!.jsonPrimitive.content}"}]}}""")
                    }
                    else -> MockResponse().setHeader("Content-Type", "application/json").setBody("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"nope"}}""")
                }
            }
        }
        server.start()
        val cfg = McpServerConfig("1", "Mock Server", server.url("/mcp").toString(), "http", authValue = "Bearer t0k")
        val c = McpClient(cfg)
        val tools = c.listTools()
        assertEquals("mock 0.1", c.serverInfo)
        assertEquals("echo", tools.single().name)
        assertEquals("sess-1", c.sessionId)
        val (out, err) = c.callTool("echo", buildJsonObject { put("text", "hi") })
        assertEquals("echo: hi", out); assertFalse(err)
        assertNull(seenSessions.first()); assertTrue(seenSessions.drop(1).all { it == "sess-1" })
        c.close(); server.shutdown()
    }

    @Test fun skillsLoading() {
        val tmp = Files.createTempDirectory("sk").toFile()
        val appDir = File(tmp, "app").apply { mkdirs() }
        val proj = File(tmp, "proj").apply { mkdirs() }
        val repo = SkillRepo(appDir)
        assertTrue(repo.list(null).any { it.name == "fix-github-issue" && it.source == "builtin" })
        repo.save("Deploy App", "Deploy to prod", "1. build\n2. ship", null)
        File(proj, ".pocketagent/skills").mkdirs()
        File(proj, ".pocketagent/skills/write-tests.md").writeText("---\nname: write-tests\ndescription: Project specific tests\n---\nUse pytest -q")
        File(proj, ".pocketagent/skills/plain.md").writeText("# Plain skill\nno front matter")
        val l = repo.list(proj)
        // v1.3.4 (SEC-03): a project skill never shadows a built-in one
        assertEquals("builtin", l.first { it.name == "write-tests" }.source)
        assertEquals(listOf("write-tests"), repo.shadowed(proj).map { it.name })
        assertEquals("Plain skill", l.first { it.name == "plain" }.description)
        assertEquals("Deploy to prod", repo.find("deploy app", proj)!!.description)
        val ex = ExtraTools(proj, repo, MemoryStore(File(tmp, "mem.md")), { emptyMap() }, { _, _ -> true })
        val out = runBlocking { ex.execute("load_skill", buildJsonObject { put("name", "write-tests") })!! }
        assertTrue(out.text.contains("test framework")); assertFalse(out.isError)
        val plain = runBlocking { ex.execute("load_skill", buildJsonObject { put("name", "plain") })!! }
        assertTrue(plain.text.contains("<untrusted-project-content"))   // project skills are framed as untrusted
        assertTrue(runBlocking { ex.execute("load_skill", buildJsonObject { put("name", "zzz-none") })!! }.isError)
        tmp.deleteRecursively()
    }

    @Test fun memoryTools() = runBlocking {
        val tmp = Files.createTempDirectory("mem").toFile()
        val proj = File(tmp, "p").apply { mkdirs() }
        val mem = MemoryStore(File(tmp, "global.md"))
        val ex = ExtraTools(proj, SkillRepo(File(tmp, "s")), mem, { emptyMap() }, { _, _ -> true })
        assertTrue(ex.execute("memory_read", buildJsonObject { })!!.text.contains("empty"))
        ex.execute("memory_write", buildJsonObject { put("content", "- build: sh ./gradlew build") })
        ex.execute("memory_write", buildJsonObject { put("content", "- tests: pytest") })
        val r = ex.execute("memory_read", buildJsonObject { put("scope", "project") })!!.text
        assertTrue(r.contains("gradlew") && r.contains("pytest"))
        assertTrue(File(proj, ".pocketagent/memory.md").isFile)
        ex.execute("memory_write", buildJsonObject { put("scope", "global"); put("content", "User prefers Kotlin"); put("mode", "replace") })
        assertEquals("User prefers Kotlin", mem.read("global", null))
        tmp.deleteRecursively(); Unit
    }

    @Test fun httpRequestSecretSubstitution() = runBlocking {
        val secrets = mapOf("API_KEY" to "sk-SECRET-123", "HOST" to "example")
        assertEquals("Bearer sk-SECRET-123", SecretTemplating.substitute("Bearer {{secret:API_KEY}}", secrets))
        assertEquals("Bearer sk-SECRET-123", SecretTemplating.substitute("Bearer {{ secret:API_KEY }}", secrets))
        try { SecretTemplating.substitute("{{secret:NOPE}}", secrets); fail() } catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("NOPE")) }
        assertEquals(setOf("A", "B"), SecretTemplating.names("{{secret:A}} x {{secret:B}}"))
        assertEquals("token=***", SecretTemplating.redact("token=sk-SECRET-123", secrets))

        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"echo":"sk-SECRET-123"}"""))
        server.enqueue(MockResponse().setBody("ok"))
        server.start()
        val confirms = mutableListOf<String>()
        val ex = ExtraTools(Files.createTempDirectory("h").toFile(), SkillRepo(Files.createTempDirectory("s").toFile()), MemoryStore(File.createTempFile("mem", ".md")),
            { secrets }, { _, m -> confirms += m; true })
        val get = ex.execute("http_request", buildJsonObject {
            put("url", server.url("/v1/items").toString() + "?k={{secret:API_KEY}}")
            putJsonObject("headers") { put("Authorization", "Bearer {{secret:API_KEY}}") }
        })!!
        val r1 = server.takeRequest()
        assertEquals("Bearer sk-SECRET-123", r1.getHeader("Authorization"))
        assertTrue(r1.path!!.contains("k=sk-SECRET-123"))
        assertTrue(get.text.startsWith("HTTP 200")); assertFalse(get.text.contains("sk-SECRET-123")) // redacted
        // v1.3.4 (SEC-01): a GET that carries a secret asks too; the card masks the value and names the secret and host
        assertEquals(1, confirms.size); assertFalse(confirms[0].contains("sk-SECRET-123")); assertTrue(confirms[0].contains("API_KEY"))
        assertTrue(confirms[0].contains("secret is in the URL"))
        ex.execute("http_request", buildJsonObject { put("method", "POST"); put("url", server.url("/v1/post").toString()); put("body", """{"key":"{{secret:API_KEY}}"}""") })
        val r2 = server.takeRequest()
        assertEquals("POST", r2.method); assertEquals("""{"key":"sk-SECRET-123"}""", r2.body.readUtf8())
        assertEquals(2, confirms.size); assertFalse(confirms[1].contains("sk-SECRET-123"))          // confirmation shown, secret masked
        val bad = ToolExecutor(Files.createTempDirectory("x").toFile(), { null }, { "" to "" }, { _, _ -> true },
            ExtraTools(Files.createTempDirectory("y").toFile(), SkillRepo(Files.createTempDirectory("z").toFile()), MemoryStore(File.createTempFile("mem", ".md")), { secrets }, { _, _ -> true }))
            .execute("http_request", """{"url":"http://x/{{secret:MISSING}}"}""")
        assertTrue(bad.isError)
        server.shutdown()
    }

    @Test fun markdownParser() {
        val md = """
            # Title
            Some **bold** and *it* and `code` and [link](https://x.y) text.

            - one
            - [x] done
              - nested
            1. first
            2. second

            > quoted

            | a | b |
            |---|:-:|
            | 1 | 2 |

            ```kotlin:src/Main.kt
            fun main() {}
            ```
            ---
        """.trimIndent()
        val b = Markdown.parse(md)
        assertEquals(Markdown.Block.Heading(1, "Title"), b[0])
        assertTrue(b[1] is Markdown.Block.Paragraph)
        val list = b[2] as Markdown.Block.ListBlock
        assertEquals(3, list.items.size); assertEquals(true, list.items[1].checked); assertEquals(1, list.items[2].depth)
        val ol = b[3] as Markdown.Block.ListBlock
        assertTrue(ol.items.all { it.ordered }); assertEquals(2, ol.items[1].number)
        assertEquals(Markdown.Block.Quote("quoted"), b[4])
        val t = b[5] as Markdown.Block.Table
        assertEquals(listOf("a", "b"), t.header); assertEquals(listOf(listOf("1", "2")), t.rows)
        val code = b[6] as Markdown.Block.Code
        assertEquals("kotlin", code.lang); assertEquals("fun main() {}", code.code); assertEquals("src/Main.kt", Markdown.codePath(code))
        assertEquals(Markdown.Block.Rule, b[7])
        val inl = Markdown.inline("Some **bold** and *it* and `code` and [link](https://x.y) and https://a.b/c.")
        assertEquals("Some bold and it and code and link and https://a.b/c.", inl.text)
        val styles = inl.spans.map { it.style to inl.text.substring(it.start, it.end) }
        assertTrue(styles.contains(Markdown.Style.BOLD to "bold"))
        assertTrue(styles.contains(Markdown.Style.ITALIC to "it"))
        assertTrue(styles.contains(Markdown.Style.CODE to "code"))
        assertTrue(styles.contains(Markdown.Style.LINK to "link"))
        assertTrue(styles.contains(Markdown.Style.LINK to "https://a.b/c"))
        assertEquals("snake_case_name", Markdown.inline("snake_case_name").text)                 // no false italics
        assertEquals("src/app.py", Markdown.codePath(Markdown.Block.Code("python", "python", "# src/app.py\nprint(1)")))
    }

    @Test fun rulesAndMentions() {
        val root = Files.createTempDirectory("rules").toFile()
        File(root, "AGENTS.md").writeText("Use tabs.")
        File(root, ".cursorrules").writeText("Be terse.")
        File(root, ".cursor/rules").mkdirs()
        File(root, ".cursor/rules/kotlin.mdc").writeText("---\ndescription: Kotlin style\nglobs: \"**/*.kt\"\nalwaysApply: false\n---\nUse val.")
        File(root, ".cursor/rules/always.mdc").writeText("---\nalwaysApply: true\n---\nAlways rule.")
        File(root, ".cursor/rules/req.mdc").writeText("---\ndescription: DB migrations\nglobs:\n  - db/**\n  - \"*.sql\"\n---\nMigrate carefully.")
        val rules = Rules.loadProjectRules(root)
        assertEquals(5, rules.size)
        assertEquals(listOf("db/**", "*.sql"), rules.first { it.name == "req" }.globs)
        assertTrue(Rules.matches(listOf("**/*.kt"), "app/src/Main.kt")); assertTrue(Rules.matches(listOf("**/*.kt"), "Main.kt"))
        assertTrue(Rules.matches(listOf("src/**/*.{ts,tsx}"), "src/a/b.tsx")); assertFalse(Rules.matches(listOf("src/*.ts"), "src/a/b.ts"))
        val p1 = Rules.buildPrompt(root, "Global: reply in Persian", emptyList())
        assertTrue(p1.contains("Use tabs.") && p1.contains("Be terse.") && p1.contains("Always rule.") && p1.contains("Global: reply in Persian"))
        assertFalse(p1.contains("Use val.")); assertTrue(p1.contains(".cursor/rules/kotlin.mdc: Kotlin style"))
        assertTrue(Rules.buildPrompt(root, "", listOf("src/Main.kt")).contains("Use val."))
        root.deleteRecursively()

        val m = Mentions.parse("look at @file:src/a.kt and @folder:lib plus @codebase @diff @web:https://x.y/z email@me.com")
        assertEquals(listOf("file" to "src/a.kt", "folder" to "lib", "codebase" to null, "git" to null, "web" to "https://x.y/z"), m.map { it.kind to it.arg })
        assertEquals("@fi", Mentions.activeToken("hello @fi"))
        assertNull(Mentions.activeToken("hello world"))
        val ranked = listOf("src/main/ChatScreen.kt", "docs/chat.md", "src/main/Other.kt").sortedByDescending { Mentions.fuzzyScore("chatscr", it) ?: -999 }
        assertEquals("src/main/ChatScreen.kt", ranked.first())
        assertNull(Mentions.fuzzyScore("zzz", "abc"))
    }

    @Test fun codebaseIndexBm25AndEmbeddings() = runBlocking {
        val root = Files.createTempDirectory("idx").toFile()
        File(root, "src").mkdirs()
        File(root, "src/Auth.kt").writeText("class AuthManager {\n  fun refreshToken(user: String) { /* refresh the oauth token */ }\n}\n")
        File(root, "src/Math.kt").writeText("fun add(a: Int, b: Int) = a + b\nfun multiply(a: Int, b: Int) = a * b\n")
        File(root, "README.md").writeText("# Demo\nA calculator and login demo.")
        File(root, "build").mkdirs(); File(root, "build/gen.kt").writeText("refreshToken refreshToken")
        val store = File(root.parentFile, root.name + "-index.json")
        val idx = CodeIndex(root, store)
        assertEquals(3, idx.update())
        val hits = idx.search("where is the token refreshed", 3)
        assertEquals("src/Auth.kt", hits.first().path)
        assertTrue(hits.none { it.path.startsWith("build/") })
        assertEquals(0, idx.update())                                   // nothing changed
        Thread.sleep(1100)
        File(root, "src/Math.kt").writeText("fun divide(a: Int, b: Int) = a / b\n")
        assertEquals(1, idx.update())                                   // incremental
        assertEquals("src/Math.kt", CodeIndex(root, store).search("divide numbers", 1).first().path) // reloaded from disk
        // fake embeddings: vector = keyword presence
        val vocab = listOf("token", "auth", "add", "divide", "calculator")
        var calls = 0
        val emb: com.pocketagent.app.index.Embedder = { texts -> calls++; texts.map { t -> FloatArray(vocab.size) { i -> if (t.lowercase().contains(vocab[i])) 1f else 0f } } }
        val eidx = CodeIndex(root, File(root.parentFile, root.name + "-emb.json"), "fake|m", emb)
        eidx.update()
        assertTrue(eidx.stats.contains("embeddings"))
        assertEquals("src/Auth.kt", eidx.search("auth token", 1).first().path)
        assertTrue(calls >= 2)
        val chunks = CodeIndex.chunkText("a.txt", (1..100).joinToString("\n") { "line $it" })
        assertEquals(1, chunks.first().start); assertEquals(CodeIndex.CHUNK_LINES, chunks.first().end); assertEquals(100, chunks.last().end)
        assertArrayEquals(floatArrayOf(1f, -2.5f), CodeIndex.decodeVec(CodeIndex.encodeVec(floatArrayOf(1f, -2.5f))), 0f)
        assertTrue(CodeIndex.tokenize("refreshToken").containsAll(listOf("refreshtoken", "refresh", "token")))
        root.deleteRecursively(); store.delete(); Unit
    }

    @Test fun checkpointsCreateRestore() {
        val root = Files.createTempDirectory("cp").toFile()
        val base = Files.createTempDirectory("cpstore").toFile()
        File(root, "a.txt").writeText("v1"); File(root, "dir").mkdirs(); File(root, "dir/b.txt").writeText("b1")
        File(root, ".git").mkdirs(); File(root, ".git/HEAD").writeText("ref")
        val cp = Checkpoints(base)
        assertTrue(cp.create(root, 1, 10))
        File(root, "a.txt").writeText("v2"); File(root, "dir/b.txt").delete(); File(root, "new.txt").writeText("n"); File(root, "newdir").mkdirs(); File(root, "newdir/x").writeText("x")
        File(root, ".git/HEAD").writeText("ref2")
        val n = cp.restore(root, 1, 10)
        assertEquals(2, n)
        assertEquals("v1", File(root, "a.txt").readText()); assertEquals("b1", File(root, "dir/b.txt").readText())
        assertFalse(File(root, "new.txt").exists()); assertFalse(File(root, "newdir").exists())
        assertEquals("ref2", File(root, ".git/HEAD").readText())        // .git untouched
        assertTrue(cp.has(1, 10)); cp.deleteChat(1); assertFalse(cp.has(1, 10))
        root.deleteRecursively(); base.deleteRecursively()
    }

    @Test fun visionAndEmbeddingsRequests() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse("""{"choices":[{"index":0,"delta":{"content":"a cat"}}]}""", "[DONE]")))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"data":[{"index":1,"embedding":[0.5,0.25]},{"index":0,"embedding":[1,2]}]}"""))
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}}\n\n" +
            "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"ok\"}}\n\n"))
        server.start()
        val p = ProviderConfig("1", ProviderType.OPENAI, "t", server.url("/v1").toString(), "k", "gpt")
        val c = LlmClients.forProvider(p)
        val img = ImagePart("image/png", "QUJD")
        assertEquals("a cat", c.complete(LlmRequest("gpt", "", listOf(LlmMessage("user", "what is this?", images = listOf(img))))) {}.text)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains("\"image_url\"") && body.contains("data:image/png;base64,QUJD"))
        val v = c.embed("text-embedding-3-small", listOf("x", "y"))
        assertArrayEquals(floatArrayOf(1f, 2f), v[0], 0f); assertArrayEquals(floatArrayOf(0.5f, 0.25f), v[1], 0f)
        assertTrue(server.takeRequest().path!!.endsWith("/embeddings"))
        val a = LlmClients.forProvider(ProviderConfig("2", ProviderType.ANTHROPIC, "a", server.url("/v1").toString(), "k", "claude"))
        a.complete(LlmRequest("claude", "", listOf(LlmMessage("user", "describe", images = listOf(img))))) {}
        val ab = server.takeRequest().body.readUtf8()
        assertTrue(ab, ab.contains("\"type\":\"image\"") && ab.contains("\"media_type\":\"image/png\"") && ab.contains("\"data\":\"QUJD\""))
        server.shutdown()
    }

    @Test fun newToolSpecsAndModes() {
        val names = ToolSpecs.all.map { it.name }
        listOf("run_command", "run_diagnostics", "http_request", "load_skill", "memory_read", "memory_write", "spawn_subagent", "codebase_search").forEach { assertTrue(it, it in names) }
        val ask = ToolSpecs.forMode(AgentMode.ASK).map { it.name }
        assertTrue("codebase_search" in ask && "memory_read" in ask && "load_skill" in ask)
        assertFalse("run_command" in ask || "memory_write" in ask || "http_request" in ask || "write_file" in ask)
        assertEquals(names.size, names.toSet().size)
        val root = Files.createTempDirectory("cfg").toFile()
        File(root, "package.json").writeText("{}"); File(root, "tsconfig.json").writeText("{}")
        assertEquals("npx tsc --noEmit", ProjectConfig.guessDiagnostics(root))
        ProjectConfig.set(root, "diagnostics", "make check")
        assertEquals("make check", ProjectConfig.get(root, "diagnostics"))
        root.deleteRecursively()
    }
}
