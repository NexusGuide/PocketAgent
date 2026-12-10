package com.pocketagent.app

import com.pocketagent.app.agent.FileLockTable
import com.pocketagent.app.llm.Fim
import com.pocketagent.app.llm.Pricing
import com.pocketagent.app.llm.ProviderConfig
import com.pocketagent.app.llm.ProviderType
import com.pocketagent.app.mcp.McpOAuth
import com.pocketagent.app.util.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/** v1.2 parts 5-6 logic (ported from the logic-layer run). */
class Part56Test {
    @Test fun diagnosticsParsing() {
        val out = """
            > Task :app:compileDebugKotlin
            e: file:///data/proj/myapp/app/src/main/java/Foo.kt:12:5 Unresolved reference: bar
            w: /data/proj/myapp/app/src/Main.kt: (3, 9): Variable 'x' is never used
            src/index.ts(7,13): error TS2322: Type 'string' is not assignable to type 'number'.
            main.c:4:10: fatal error: stdio2.h: No such file or directory
            ./cmd/main.go:9:2: undefined: foo
            Foo.java:21: error: ';' expected
            error[E0308]: mismatched types
              --> src/main.rs:5:13
            Traceback (most recent call last):
              File "app.py", line 3, in <module>
                import nope
            ModuleNotFoundError: No module named 'nope'
            BUILD FAILED in 3s
            See https://docs.gradle.org:443/x for details
        """.trimIndent()
        val d = DiagnosticsParser.parse(out, "/data/proj/myapp")
        fun find(p: String) = d.firstOrNull { it.path == p } ?: error("missing $p in $d")
        assertEquals(12, find("app/src/main/java/Foo.kt").line)
        assertEquals(5, find("app/src/main/java/Foo.kt").column)
        assertEquals(Diagnostic.Severity.WARNING, find("app/src/Main.kt").severity)
        assertEquals(7, find("src/index.ts").line); assertTrue(find("src/index.ts").message.startsWith("TS2322"))
        assertEquals(Diagnostic.Severity.ERROR, find("main.c").severity)
        assertEquals("undefined: foo", find("cmd/main.go").message)
        assertEquals(21, find("Foo.java").line)
        val rs = find("src/main.rs"); assertEquals(5, rs.line); assertTrue(rs.message.contains("mismatched types"))
        val py = find("app.py"); assertEquals(3, py.line); assertTrue(py.message.startsWith("ModuleNotFoundError"))
        assertEquals(8, d.size)
        // the project may be seen under another prefix by the engine (proot /projects/<name>)
        assertEquals("src/a.kt", DiagnosticsParser.rel("/projects/myapp/src/a.kt", "/storage/emulated/0/PocketAgent/projects/myapp"))
        assertTrue(DiagnosticsParser.parse("all good\n3 passed in 0.2s").isEmpty())
    }

    @Test fun fimRequestBuilding() {
        val ds = ProviderConfig("1", ProviderType.DEEPSEEK, "DS", "https://api.deepseek.com/v1", "k", "deepseek-chat")
        assertEquals(Fim.Kind.DEEPSEEK, Fim.kindFor(ds))
        val p = Fim.build(Fim.Kind.DEEPSEEK, ds.baseUrl, "", "fun a() {\n  ", "\n}", 64)
        assertEquals("https://api.deepseek.com/beta/completions", p.url)
        assertEquals("deepseek-chat", p.body["model"]!!.jsonPrimitive.content)
        assertEquals("\n}", p.body["suffix"]!!.jsonPrimitive.content)
        assertEquals(64, p.body["max_tokens"]!!.jsonPrimitive.int)
        val cs = Fim.build(Fim.Kind.CODESTRAL, "https://codestral.mistral.ai/v1", "codestral-latest", "a", "b")
        assertEquals("https://codestral.mistral.ai/v1/fim/completions", cs.url)
        assertNull(Fim.kindFor(ProviderConfig("2", ProviderType.OPENAI, "o", "https://api.openai.com/v1", "k", "gpt-4o")))
        assertEquals(Fim.Kind.CODESTRAL, Fim.kindFor(ProviderConfig("3", ProviderType.CUSTOM, "c", "https://codestral.mistral.ai/v1", "k", "x")))
        val (t1, i1, o1) = Fim.parse("""{"choices":[{"text":"return 1","index":0}],"usage":{"prompt_tokens":10,"completion_tokens":3}}""")
        assertEquals("return 1", t1); assertEquals(10L, i1); assertEquals(3L, o1)
        assertEquals("x + 1", Fim.parse("""{"choices":[{"message":{"role":"assistant","content":"x + 1"}}]}""").first)
        assertEquals("", Fim.clean("}", "}\n"))
        assertEquals("println(x", Fim.clean("println(x)", ")\n"))
    }

    @Test fun costCalculation() {
        assertEquals(0.28 + 0.42, Pricing.cost("deepseek-chat", 1_000_000, 1_000_000), 1e-9)
        assertEquals(0.15 * 2, Pricing.cost("openai/gpt-4o-mini", 2_000_000, 0), 1e-9)      // OpenRouter-style prefix; longest prefix wins over gpt-4o
        assertEquals(3.0 + 15.0, Pricing.cost("claude-sonnet-4-5", 1_000_000, 1_000_000), 1e-9)
        assertEquals(0.0, Pricing.cost("llama3.1:8b-local", 5_000_000, 5_000_000), 0.0)
        assertEquals(700_000L, Pricing.costMicros("deepseek-chat", 1_000_000, 1_000_000))
        assertEquals("<$0.01", Pricing.format(0.004)); assertEquals("$1.25", Pricing.format(1.25))
        val b = Pricing.parseDeepSeekBalance("""{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"7.00"},{"currency":"USD","total_balance":"1.23","granted_balance":"0","topped_up_balance":"1.23"}]}""")!!
        assertEquals(1.23, b.amount, 1e-9); assertEquals("USD", b.currency)
        assertEquals(7.5, Pricing.parseOpenRouterCredits("""{"data":{"total_credits":10,"total_usage":2.5}}""")!!.amount, 1e-9)
        assertTrue(Pricing.isQuotaError("HTTP 402: {\"error\":{\"message\":\"Insufficient Balance\"}}"))
        assertFalse(Pricing.isQuotaError("HTTP 500: oops"))
    }

    @Test fun webSearchAndFetchParsing() {
        val html = """<div class="result"><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fkotlinlang.org%2Fdocs%2Fhome.html&amp;rut=abc">Kotlin <b>Docs</b></a>
            <a class="result__snippet" href="x">Kotlin is a modern &amp; concise language.</a></div>
            <div class="result"><a class="result__a" href="https://developer.android.com/compose">Jetpack Compose</a><div class="result__snippet">Build UI</div></div>"""
        val r = WebSearch.parseDuckDuckGo(html)
        assertEquals(2, r.size)
        assertEquals("https://kotlinlang.org/docs/home.html", r[0].url); assertEquals("Kotlin Docs", r[0].title)
        assertEquals("Kotlin is a modern & concise language.", r[0].snippet)
        assertEquals("Build UI", r[1].snippet)
        val (title, text) = Readable.fromHtml("<html><head><title>T &amp; X</title><script>var a</script></head><body><nav>menu</nav><main><h2>Install</h2><p>Run it</p><pre>npm i</pre><ul><li>One</li></ul></main></body></html>")
        assertEquals("T & X", title)
        assertTrue(text.contains("## Install")); assertTrue(text.contains("```\nnpm i\n```")); assertTrue(text.contains("- One")); assertFalse(text.contains("menu"))
        assertTrue(Readable.page("abcdefghij", 0, 4).startsWith("abcd\n\n[showing chars 0-4 of 10"))
        assertEquals("http://127.0.0.1:5173/", PortDetector.detect("  VITE v5  ready\n  ➜  Local:   http://localhost:5173/\n"))
        assertEquals("http://127.0.0.1:8000/", PortDetector.detect("Serving HTTP on 0.0.0.0 port 8000 (http://0.0.0.0:8000/) ...").let { it })
        assertEquals("http://127.0.0.1:3000/", PortDetector.detect("Server listening on port 3000"))
        assertNull(PortDetector.detect("compiled successfully"))
    }

    @Test fun commandOutputParsing() {
        val p = CommandOutput.parse("exit code: 1\n--- stdout ---\nhello\n--- stderr ---\nboom\n[duration 1530 ms]")
        assertEquals(1, p.exitCode); assertEquals("hello", p.stdout); assertEquals("boom", p.stderr); assertEquals(1530L, p.durationMs)
        val r = CommandOutput.parse("--- stdout ---\nVITE ready\n[still running in background — process id ab12cd34; stop it with stop_process(\"ab12cd34\") or from the Terminal tab]")
        assertTrue(r.stillRunning); assertEquals("ab12cd34", r.processId); assertEquals("VITE ready", r.stdout)
        assertEquals("No execution engine", CommandOutput.parse("ERROR: No execution engine").error)
        assertEquals("1.5s", CommandOutput.formatDuration(1530)); assertEquals("2m 5s", CommandOutput.formatDuration(125_000))
    }

    @Test fun subagentFileLocks() {
        val l = FileLockTable()
        assertNull(l.tryAcquire("src/A.kt", "sub1"))
        assertNull(l.tryAcquire("./src/A.kt", "sub1"))
        assertEquals("sub1", l.tryAcquire("src/a.kt", "sub2"))
        assertNull(l.tryAcquire("src/B.kt", "sub2"))
        assertEquals(1, l.releaseAll("sub1"))
        assertNull(l.tryAcquire("src/A.kt", "sub2"))
        assertEquals(listOf("src/a.kt", "src/b.kt"), l.held("sub2"))
    }

    @Test fun mcpOAuthPkceAndUrls() {
        // RFC 7636 appendix B test vector
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", McpOAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        assertEquals("https://mcp.example.com/mcp", McpOAuth.resourceOf("https://mcp.example.com/mcp/"))
        assertEquals("https://auth.x/meta", McpOAuth.resourceMetadataFrom("Bearer realm=\"x\", resource_metadata=\"https://auth.x/meta\""))
        assertEquals(listOf("https://h.io/.well-known/oauth-protected-resource/mcp", "https://h.io/.well-known/oauth-protected-resource"), McpOAuth.protectedResourceCandidates("https://h.io/mcp"))
        val a = McpOAuth.parseAuthServer("""{"issuer":"https://a.io","authorization_endpoint":"https://a.io/authorize","token_endpoint":"https://a.io/token","registration_endpoint":"https://a.io/register"}""")
        val url = McpOAuth.authorizeUrl(a, "cid", "chal", "st", "https://h.io/mcp")
        assertTrue(url.startsWith("https://a.io/authorize?response_type=code&client_id=cid"))
        assertTrue(url.contains("code_challenge_method=S256")); assertTrue(url.contains("redirect_uri=pocketagent%3A%2F%2Foauth%2Fcallback"))
        assertEquals("abc" to "st1", McpOAuth.parseCallback("pocketagent://oauth/callback?code=abc&state=st1"))
        assertThrows(IllegalStateException::class.java) { McpOAuth.parseCallback("pocketagent://oauth/callback?error=access_denied") }
        assertEquals("tok", McpOAuth.parseTokens("""{"access_token":"tok","token_type":"Bearer","refresh_token":"r","expires_in":3600}""").accessToken)
        assertEquals("c1" to null, McpOAuth.parseRegistration("""{"client_id":"c1"}"""))
    }
}
