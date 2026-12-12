package com.pocketagent.app

import com.pocketagent.app.agent.*
import com.pocketagent.app.git.*
import com.pocketagent.app.llm.*
import com.pocketagent.app.mcp.McpServerConfig
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

/** v1.2 part 2: GitHub Device Flow, connection cards (secret redaction), multi-account selection, git_setup. */
class ConnectionsTest {
    // ------------------------------------------------------------------ device flow

    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private val codeJson = """{"device_code":"DEV123","user_code":"ABCD-1234","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}"""

    private class Clock { var t = 0L; val sleeps = mutableListOf<Long>() }
    private fun flow(server: MockWebServer, clock: Clock) = DeviceFlow(client = OkHttpClient(), baseUrl = server.url("").toString().trimEnd('/'),
        sleep = { clock.sleeps += it; clock.t += it }, now = { clock.t })

    @Test fun deviceFlowPendingSlowDownThenToken() = runBlocking {
        val server = MockWebServer()
        server.enqueue(json(codeJson))
        server.enqueue(json("""{"error":"authorization_pending"}"""))
        server.enqueue(json("""{"error":"slow_down","error_description":"Too many requests"}"""))
        server.enqueue(json("""{"access_token":"gho_TESTTOKEN123","token_type":"bearer","scope":"repo,read:user"}"""))
        server.start()
        val clock = Clock()
        val f = flow(server, clock)
        val code = f.start()
        assertEquals("ABCD-1234", code.userCode); assertEquals(5, code.interval); assertEquals("https://github.com/login/device", code.verificationUri)
        val states = mutableListOf<DeviceFlow.Poll>()
        assertEquals("gho_TESTTOKEN123", f.await(code) { states += it })
        assertEquals(listOf(5000L, 5000L, 10000L), clock.sleeps)          // slow_down adds 5 s
        assertEquals(DeviceFlow.Poll.Pending, states[0]); assertTrue(states[1] is DeviceFlow.Poll.SlowDown)
        val start = server.takeRequest()
        assertEquals("/login/device/code", start.path); assertEquals("application/json", start.getHeader("Accept"))
        val startBody = start.body.readUtf8()
        assertTrue(startBody.contains("client_id=Ov23liwiKbY2JcHHYg9d")); assertTrue(startBody.contains("scope=repo%20read%3Auser%20user%3Aemail%20workflow"))
        val poll = server.takeRequest()
        assertEquals("/login/oauth/access_token", poll.path)
        val pb = poll.body.readUtf8()
        assertTrue(pb.contains("device_code=DEV123")); assertTrue(pb.contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code"))
        server.shutdown()
    }

    @Test fun deviceFlowSlowDownUsesServerInterval() = runBlocking {
        val server = MockWebServer()
        server.enqueue(json("""{"error":"slow_down","interval":15}"""))
        server.enqueue(json("""{"access_token":"gho_X1"}"""))
        server.start()
        val clock = Clock()
        val tok = flow(server, clock).await(DeviceFlow.Code("D", "U", "https://github.com/login/device", 900, 5))
        assertEquals("gho_X1", tok); assertEquals(listOf(5000L, 15000L), clock.sleeps)
        server.shutdown()
    }

    private fun expectFailure(vararg responses: MockResponse, expires: Int = 900): Pair<DeviceFlow.DeviceFlowException, Int> = runBlocking {
        val server = MockWebServer(); responses.forEach { server.enqueue(it) }; server.start()
        val e = try { flow(server, Clock()).await(DeviceFlow.Code("D", "U", "u", expires, 5)); null } catch (e: DeviceFlow.DeviceFlowException) { e }
        val n = server.requestCount; server.shutdown()
        assertNotNull("expected a DeviceFlowException", e); e!! to n
    }

    @Test fun deviceFlowAccessDenied() { val (e, n) = expectFailure(json("""{"error":"authorization_pending"}"""), json("""{"error":"access_denied"}""")); assertEquals("access_denied", e.reason); assertEquals(2, n) }
    @Test fun deviceFlowExpiredToken() { val (e, _) = expectFailure(json("""{"error":"expired_token"}""")); assertEquals("expired_token", e.reason) }
    @Test fun deviceFlowLocalDeadlineStopsPolling() {
        val (e, n) = expectFailure(json("""{"error":"authorization_pending"}"""), json("""{"error":"authorization_pending"}"""), expires = 6)
        assertEquals("expired_token", e.reason); assertEquals(1, n)   // second poll would be after the 6 s expiry
    }
    @Test fun deviceFlowFatalOAuthErrorStopsAtOnce() {
        val (e, n) = expectFailure(json("""{"error":"device_flow_disabled","error_description":"Device Flow must be explicitly enabled"}"""), json("""{"access_token":"never"}"""))
        assertEquals("error", e.reason); assertTrue(e.message!!.contains("Device Flow")); assertEquals(1, n)
    }
    @Test fun deviceFlowRetriesTransientErrors() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(502).setBody("<html>bad gateway</html>"))
        server.enqueue(MockResponse().setResponseCode(502).setBody("<html>bad gateway</html>"))
        server.enqueue(json("""{"access_token":"gho_OK"}"""))
        server.start()
        assertEquals("gho_OK", flow(server, Clock()).await(DeviceFlow.Code("D", "U", "u", 900, 5)))
        server.shutdown()
    }

    @Test fun parsePollStates() {
        assertEquals(DeviceFlow.Poll.Pending, DeviceFlow.parsePoll(200, """{"error":"authorization_pending"}"""))
        assertEquals(DeviceFlow.Poll.Expired, DeviceFlow.parsePoll(200, """{"error":"expired_token"}"""))
        assertEquals(DeviceFlow.Poll.Denied, DeviceFlow.parsePoll(200, """{"error":"access_denied"}"""))
        assertEquals(DeviceFlow.Poll.SlowDown(10), DeviceFlow.parsePoll(200, """{"error":"slow_down","interval":10}"""))
        assertEquals(DeviceFlow.Poll.Token("t", "repo"), DeviceFlow.parsePoll(200, """{"access_token":"t","scope":"repo"}"""))
        assertTrue((DeviceFlow.parsePoll(500, "oops") as DeviceFlow.Poll.Failed).transient)
        assertFalse((DeviceFlow.parsePoll(200, """{"error":"incorrect_client_credentials"}""") as DeviceFlow.Poll.Failed).transient)
    }

    // ------------------------------------------------------------------ connection card: secrets never reach chat / model

    private class FakeStore : ConnectionStore {
        val providers = mutableListOf<ProviderConfig>(); val accounts = mutableListOf<GitHubAccount>()
        val mcp = mutableListOf(McpServerConfig("m1", "Linear", "https://mcp.linear.app/mcp")); val secrets = mutableMapOf<String, String>()
        override fun providers() = providers.toList()
        override fun saveProvider(p: ProviderConfig) { providers.removeAll { it.id == p.id }; providers += p }
        override fun githubAccounts() = accounts.toList()
        override fun upsertGithub(a: GitHubAccount) { accounts.removeAll { it.login == a.login }; accounts += a }
        override fun mcpServers() = mcp.toList()
        override fun saveMcp(c: McpServerConfig) { mcp.removeAll { it.id == c.id }; mcp += c }
        override fun setSecret(name: String, value: String) { secrets[name] = value }
        override fun allSecretValues() = providers.map { it.apiKey } + accounts.map { it.token } + secrets.values + mcp.map { it.authValue.removePrefix("Bearer ") }
    }

    private val key = "sk-test-ABCDEFGHIJKLMNOP1234567890"
    private fun req(json: String) = ConnectionRequest.parse(json).first!!

    @Test fun providerKeyIsTestedSavedAndNeverInResultText() = runBlocking {
        val store = FakeStore()
        val svc = ConnectionService(store, testProvider = { p -> assertEquals(key, p.apiKey); 42 }, githubUser = { error("no") }, testMcp = { 0 })
        val r = svc.submit(req("""{"kind":"deepseek","reason":"to run the task"}"""), "  $key\n", project = null)
        assertTrue(r.text, r.ok)
        assertFalse(r.text.contains(key)); assertTrue(r.text.contains("42 models"))
        val p = store.providers.single()
        assertEquals(ProviderType.DEEPSEEK, p.type); assertEquals(key, p.apiKey); assertEquals("https://api.deepseek.com/v1", p.baseUrl)
    }

    @Test fun failedTestIsNotSavedAndEchoedKeyIsRedacted() = runBlocking {
        val store = FakeStore()
        val svc = ConnectionService(store, testProvider = { throw LlmException("HTTP 401: Incorrect API key provided: $key. You can find your API key at …") },
            githubUser = { error("no") }, testMcp = { 0 })
        val r = svc.submit(req("""{"kind":"openai"}"""), key, project = null)
        assertFalse(r.ok); assertFalse(r.text.contains(key)); assertTrue(r.text.contains(SecretRedactor.MASK))
        assertTrue(store.providers.isEmpty())
    }

    @Test fun githubTokenSavesAccountSelectsProjectAndSetsIdentity() = runBlocking {
        val store = FakeStore()
        val token = "ghp_abcdefghijklmnopqrstuvwxyz0123456789"
        var projectSet: Pair<String, String>? = null
        val svc = ConnectionService(store, testProvider = { 0 }, githubUser = { t -> assertEquals(token, t); GhUser(583231, "octocat", "The Octocat", null) },
            testMcp = { 0 }, setProjectAccount = { p, l -> projectSet = p to l },
            gitIdentity = { _, a -> "Git identity set to ${a.identity().first} <${a.identity().second}>." }, now = { 7 })
        val r = svc.submit(req("""{"kind":"github","reason":"push the fix"}"""), token, project = "demo", via = "device")
        assertTrue(r.text, r.ok)
        assertFalse(r.text.contains(token))
        assertTrue(r.text.contains("@octocat")); assertTrue(r.text.contains("583231+octocat@users.noreply.github.com"))
        assertEquals("demo" to "octocat", projectSet)
        assertEquals(GitHubAccount("octocat", token, 583231, "The Octocat", null, "device", 7, checkedAt = 7), store.accounts.single())
        assertFalse(store.accounts.single().toString().contains(token))
    }

    @Test fun namedSecretAndMcp() = runBlocking {
        val store = FakeStore()
        val svc = ConnectionService(store, testProvider = { 0 }, githubUser = { error("no") }, testMcp = { cfg -> assertEquals("Bearer lin_api_SECRETVALUE", cfg.authValue); 7 })
        assertTrue(svc.submit(req("""{"kind":"secret","name":"STRIPE_KEY"}"""), "rk_live_SECRETVALUE", null).let { !it.text.contains("rk_live_SECRETVALUE") && it.ok })
        assertEquals("rk_live_SECRETVALUE", store.secrets["STRIPE_KEY"])
        val r = svc.submit(req("""{"kind":"mcp","name":"linear"}"""), "lin_api_SECRETVALUE", null)
        assertTrue(r.ok); assertTrue(r.text.contains("7 tools")); assertFalse(r.text.contains("lin_api_SECRETVALUE"))
        assertFalse(svc.submit(req("""{"kind":"mcp","name":"nope"}"""), "x".repeat(10), null).ok)
    }

    @Test fun modelContextIsRedacted() {
        val saved = listOf(key, "my-private-db-password")
        val msgs = listOf(
            LlmMessage("user", "here is my key $key and pw my-private-db-password"),
            LlmMessage("assistant", "", listOf(ToolCall("1", "http_request", """{"headers":{"Authorization":"Bearer ghp_abcdefghijklmnopqrstuvwxyz0123456789"}}"""))),
            LlmMessage("tool", "token github_pat_11ABCDEFG0123456789_abcdefghijklmnop", toolCallId = "1", toolName = "http_request"),
        )
        val out = ContextRedaction.forModel(msgs, saved)
        val all = out.joinToString("\n") { it.content + it.toolCalls.joinToString { c -> c.arguments } }
        listOf(key, "my-private-db-password", "ghp_abcdefghijklmnopqrstuvwxyz0123456789", "github_pat_11ABCDEFG0123456789_abcdefghijklmnop").forEach { assertFalse(it, all.contains(it)) }
        assertTrue(all.contains("here is my key")); assertEquals("1", out[1].toolCalls[0].id)
        assertEquals("plain text stays", SecretRedactor.redact("plain text stays", listOf("abc")))  // too short to redact
    }

    @Test fun connectionRequestParsing() {
        assertEquals(ConnectionKind.GITHUB, ConnectionRequest.parse("""{"kind":"GitHub","reason":"r"}""").first!!.kind)
        assertNotNull(ConnectionRequest.parse("""{"kind":"secret"}""").second)                 // name required
        assertNotNull(ConnectionRequest.parse("""{"kind":"secret","name":"bad name!"}""").second)
        assertNotNull(ConnectionRequest.parse("""{"kind":"mcp"}""").second)
        assertTrue(ConnectionRequest.parse("""{"kind":"telegram"}""").second!!.contains("deepseek"))
        assertTrue(ToolSpecs.READ_ONLY.contains("request_connection"))
        assertTrue(ToolSpecs.all.any { it.name == "request_connection" } && ToolSpecs.all.any { it.name == "git_setup" })
    }

    // ------------------------------------------------------------------ multi-account selection

    private val a = GitHubAccount("alice", "t1", 1); private val b = GitHubAccount("Bob", "t2", 2, email = "bob@example.com")

    @Test fun accountSelectionPerProject() {
        val list = listOf(a, b)
        assertEquals(b, GitHubAccounts.resolve(list, "alice", "bob"))           // project choice wins (case-insensitive)
        assertEquals(a, GitHubAccounts.resolve(list, "alice", null))            // default
        assertEquals(a, GitHubAccounts.resolve(list, "alice", "removed-user"))  // stale project choice → default
        assertEquals(a, GitHubAccounts.resolve(list, null, null))               // first
        assertNull(GitHubAccounts.resolve(emptyList(), "alice", "bob"))
    }

    @Test fun accountListUpsertRemoveDefault() {
        var (l, d) = GitHubAccounts.upsert(emptyList(), null, a)
        assertEquals("alice", d)
        GitHubAccounts.upsert(l, d, b).let { l = it.first; d = it.second }
        assertEquals("alice", d); assertEquals(2, l.size)
        GitHubAccounts.upsert(l, d, a.copy(token = "t1b"), makeDefault = false).let { l = it.first }
        assertEquals("t1b", l.first { it.login == "alice" }.token); assertEquals(2, l.size)
        GitHubAccounts.remove(l, "alice", "ALICE").let { (l2, d2) -> assertEquals(listOf("Bob"), l2.map { it.login }); assertEquals("Bob", d2) }
        GitHubAccounts.remove(l, "alice", "bob").let { (_, d2) -> assertEquals("alice", d2) }
        assertEquals("1+alice@users.noreply.github.com", a.identity().second); assertEquals("bob@example.com", b.identity().second)
        assertEquals("Bob", b.identity().first)
    }

    // ------------------------------------------------------------------ item 9: git_setup + push approval

    @Test fun gitSetupSetsIdentityAndRemoteAndPushNeedsApproval() = runBlocking {
        val dir = Files.createTempDirectory("gs").toFile()
        val acc = GitHubAccount("octocat", "ghp_x", 583231, "The Octocat", null)
        var asked: String? = null
        val ex = ToolExecutor(dir, { acc }, { "x" to "y" }, { _, m -> asked = m; false })
        assertTrue(ex.execute("git_setup", "{}").isError)                         // not a repo, no init
        val r = ex.execute("git_setup", """{"init":true,"remote_url":"https://github.com/octocat/hello.git"}""")
        assertFalse(r.text, r.isError)
        assertEquals("The Octocat" to "583231+octocat@users.noreply.github.com", GitService.repoIdentity(dir))
        assertEquals("https://github.com/octocat/hello.git", GitService.originUrl(dir))
        assertTrue(ex.execute("git_setup", """{"remote_url":"git@github.com:o/r.git"}""").isError)
        java.io.File(dir, "a.txt").writeText("hi")
        assertFalse(ex.execute("git_commit", """{"message":"first"}""").isError)
        val push = ex.execute("git_push", "{}")
        assertTrue(push.isError); assertTrue(push.text.contains("declined"))
        assertTrue(asked!!.contains("@octocat") && asked!!.contains("github.com/octocat/hello.git"))
        val none = ToolExecutor(dir, { null }, { "" to "" }, { _, _ -> true })
        assertTrue(none.execute("git_push", "{}").text.contains("request_connection"))
    }
}
