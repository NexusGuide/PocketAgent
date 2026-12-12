package com.pocketagent.app

import com.pocketagent.app.agent.*
import com.pocketagent.app.git.*
import com.pocketagent.app.mcp.McpServerConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * v1.3.3: GitHub is connected but the agent asked for a sign-in again (before push / PR, and again after a successful
 * browser sign-in). Covers the token check (GET /user + scopes, refresh, fine-grained tokens, offline), the success text,
 * and the whole path: pending request → account saved → request resolved → the next request short-circuits.
 */
class GithubConnectTest {
    private val user = GhUser(42, "NexusGuide", "Nexus", null)
    private val saved = mutableListOf<GitHubAccount>()
    private fun check(validate: suspend (String) -> GhAuth, refresh: suspend (String) -> DeviceFlow.Poll.Token = { error("no refresh") },
                      repoAccess: (suspend (String, String, String) -> Boolean)? = null, now: Long = 1_000_000L) =
        GithubAuthCheck(validate, refresh, { saved += it }, repoAccess, now = { now })

    private val classic = GitHubAccount("NexusGuide", "gho_classic0123456789abcdefghij", 42, via = "device")

    @Test fun validTokenIsConnectedWithoutCard() = runBlocking {
        val r = check({ t -> assertEquals(classic.token, t); GhAuth(user, "repo, read:user, workflow") }).check(classic)
        assertTrue(r is GithubAuthCheck.Result.Connected)
        val text = (r as GithubAuthCheck.Result.Connected).text
        assertTrue(text, text.contains("Connected to GitHub as @NexusGuide with repo scope — proceed"))
        assertTrue(text.contains("Do NOT call request_connection"))
        assertFalse(text.contains(classic.token))
        assertEquals("repo, read:user, workflow", saved.last().scopes)
        assertEquals(1_000_000L, saved.last().checkedAt)
    }

    @Test fun rejectedTokenIsRefreshed() = runBlocking {
        val acc = classic.copy(token = "ghu_old", refreshToken = "ghr_refresh", expiresAt = 0)
        var calls = 0
        val r = check(validate = { t -> calls++; if (t == "ghu_old") throw GhHttpException(401, "Bad credentials") else GhAuth(user, null) },
            refresh = { rt -> assertEquals("ghr_refresh", rt); DeviceFlow.Poll.Token("ghu_new", "repo", "ghr_next", 28800) }).check(acc)
        assertTrue(r.toString(), r is GithubAuthCheck.Result.Connected)
        assertEquals(2, calls)
        val a = (r as GithubAuthCheck.Result.Connected).account
        assertEquals("ghu_new", a.token); assertEquals("ghr_next", a.refreshToken); assertEquals(1_000_000L + 28_800_000L, a.expiresAt)
        assertTrue(saved.any { it.token == "ghu_new" })
    }

    @Test fun rejectedTokenWithoutRefreshNeedsCardWithReason() = runBlocking {
        val r = check({ throw GhHttpException(401, "Bad credentials") }).check(classic)
        assertTrue(r is GithubAuthCheck.Result.NeedsCard)
        val reason = (r as GithubAuthCheck.Result.NeedsCard).reason
        assertTrue(reason, reason.contains("401") && reason.contains("@NexusGuide"))
        assertTrue(saved.isEmpty())
    }

    @Test fun classicTokenWithoutRepoScopeNeedsCard() = runBlocking {
        val r = check({ GhAuth(user, "read:user, user:email") }).check(classic.copy(via = "token"))
        assertTrue((r as GithubAuthCheck.Result.NeedsCard).reason.contains("'repo' scope"))
        // v1.3.5: a browser sign-in is described without the word "token"
        val d = check({ GhAuth(user, "read:user, user:email") }).check(classic) as GithubAuthCheck.Result.NeedsCard
        assertEquals(GithubAuthCheck.Problem.MISSING_SCOPE, d.problem)
        assertFalse(d.reason, d.reason.contains("token", ignoreCase = true))
        // a classic token with an empty scope header has no scopes at all
        assertEquals(GithubAuthCheck.Scope.MISSING_REPO, GithubAuthCheck.scopeInfo("ghp_abc", ""))
        assertEquals(GithubAuthCheck.Scope.HAS_REPO, GithubAuthCheck.scopeInfo("ghp_abc", "public_repo"))
    }

    @Test fun fineGrainedTokenIsJudgedByRepoPermissionNotScopes() = runBlocking {
        val fg = classic.copy(token = "github_pat_11ABCDEFG0123456789_abcdefghijklmnop", via = "token")
        // no X-OAuth-Scopes header (or an empty one): never "missing repo"
        assertEquals(GithubAuthCheck.Scope.UNKNOWN, GithubAuthCheck.scopeInfo(fg.token, null))
        assertEquals(GithubAuthCheck.Scope.UNKNOWN, GithubAuthCheck.scopeInfo(fg.token, ""))
        val ok = check({ GhAuth(user, "") }, repoAccess = { _, o, r -> assertEquals("NexusGuide" to "PocketAgent", o to r); true })
            .check(fg, repo = "NexusGuide" to "PocketAgent")
        assertTrue(ok is GithubAuthCheck.Result.Connected)
        assertTrue((ok as GithubAuthCheck.Result.Connected).text.contains("repository access (fine-grained token)"))
        val no = check({ GhAuth(user, null) }, repoAccess = { _, _, _ -> false }).check(fg, repo = "NexusGuide" to "PocketAgent")
        assertTrue((no as GithubAuthCheck.Result.NeedsCard).reason.contains("cannot push to NexusGuide/PocketAgent"))
        // repo unknown or the permission check fails (offline): not a reason to ask for a new sign-in
        assertTrue(check({ GhAuth(user, null) }).check(fg) is GithubAuthCheck.Result.Connected)
        assertTrue(check({ GhAuth(user, null) }, repoAccess = { _, _, _ -> throw java.io.IOException("offline") }).check(fg, repo = "a" to "b") is GithubAuthCheck.Result.Connected)
    }

    @Test fun noAccountNeedsCard() = runBlocking {
        val r = check({ error("must not be called") }).check(null)
        assertTrue((r as GithubAuthCheck.Result.NeedsCard).reason.contains("No GitHub account"))
    }

    @Test fun offlineKeepsTheSavedAccount() = runBlocking {
        val r = check({ throw java.net.UnknownHostException("api.github.com") }).check(classic)
        assertTrue(r is GithubAuthCheck.Result.Connected)
        assertFalse((r as GithubAuthCheck.Result.Connected).verified)
        assertTrue(r.text.contains("could not reach GitHub"))
        // a 5xx is not a bad token either
        assertTrue(check({ throw GhHttpException(502, "Bad gateway") }).check(classic) is GithubAuthCheck.Result.Connected)
    }

    @Test fun expiredTokenIsRefreshedBeforeUse() = runBlocking {
        val acc = classic.copy(token = "ghu_expired", refreshToken = "ghr_1", expiresAt = 1_000_000L - 1)
        val seen = mutableListOf<String>()
        val r = check({ t -> seen += t; GhAuth(user, null) }, refresh = { DeviceFlow.Poll.Token("ghu_fresh", null, null, null) }).check(acc)
        assertTrue(r is GithubAuthCheck.Result.Connected)
        assertEquals(listOf("ghu_fresh"), seen)                       // the expired token is never sent
        assertEquals(0L, (r as GithubAuthCheck.Result.Connected).account.expiresAt)
        assertEquals("ghr_1", r.account.refreshToken)                 // kept when GitHub sends no new one
        val dead = check({ GhAuth(user, null) }, refresh = { throw DeviceFlow.DeviceFlowException("refresh", "bad_refresh_token") })
            .check(acc.copy(token = "ghu_expired"))
        assertTrue((dead as GithubAuthCheck.Result.NeedsCard).reason.contains("expired"))
    }

    // ------------------------------------------------------------------ the full path the user hit

    private class Store : ConnectionStore {
        val accounts = mutableListOf<GitHubAccount>()
        override fun providers() = emptyList<com.pocketagent.app.llm.ProviderConfig>()
        override fun saveProvider(p: com.pocketagent.app.llm.ProviderConfig) {}
        override fun githubAccounts() = accounts.toList()
        override fun upsertGithub(a: GitHubAccount) { accounts.removeAll { it.login.equals(a.login, true) }; accounts += a }
        override fun mcpServers() = emptyList<McpServerConfig>()
        override fun saveMcp(c: McpServerConfig) {}
        override fun setSecret(name: String, value: String) {}
        override fun allSecretValues() = accounts.map { it.token }
    }

    @Test fun pendingRequestResolvesAfterBrowserSignInAndNextRequestShortCircuits() = runBlocking {
        val store = Store()
        val projectAccount = mutableMapOf<String, String>()
        val token = "gho_devflowtoken0123456789abcdefghij"
        val auth: suspend (String) -> GhAuth = { t -> if (t == token) GhAuth(user, "repo,read:user,user:email,workflow") else throw GhHttpException(401, "Bad credentials") }
        val svc = ConnectionService(store, testProvider = { 0 }, githubUser = { error("unused") }, githubAuth = auth, testMcp = { 0 },
            setProjectAccount = { p, l -> projectAccount[p] = l })
        val checker = GithubAuthCheck(auth, { error("no refresh") }, { store.upsertGithub(it) })
        val accountFor: suspend (String?) -> GitHubAccount? = { p -> GitHubAccounts.resolve(store.accounts, null, p?.let { projectAccount[it] }) }
        val requests = GithubRequests(checker, accountFor)

        // 1. nothing connected: the request needs a card and waits
        assertTrue(requests.preCheck("demo") is GithubAuthCheck.Result.NeedsCard)
        requests.register(101, "demo")
        assertTrue(requests.resolvable().isEmpty())
        assertEquals(setOf(101L), requests.pending())

        // 2. the browser sign-in finishes: the token is saved (same store the check reads) with its scopes
        DeviceFlow.issued[token] = DeviceFlow.Poll.Token(token, "repo,read:user,user:email,workflow")
        val r = svc.submit(ConnectionRequest.parse("""{"kind":"github"}""").first!!, token, project = "demo", via = "device")
        assertTrue(r.text, r.ok)
        assertTrue(r.text.contains("Connected to GitHub as @NexusGuide with repo scope — proceed"))
        assertEquals("NexusGuide", projectAccount["demo"])
        assertEquals("repo,read:user,user:email,workflow", store.accounts.single().scopes)

        // 3. the waiting request is resolved with the success text at once
        val done = requests.resolvable()
        assertEquals(listOf(101L), done.map { it.first })
        assertTrue(done.single().second.contains("proceed"))
        assertTrue(requests.pending().isEmpty())
        assertTrue(requests.resolvable().isEmpty())                   // never resolved twice

        // 4. the agent asks again: no card, the check answers "connected"
        val again = requests.preCheck("demo")
        assertTrue(again is GithubAuthCheck.Result.Connected)
        assertEquals("NexusGuide", (again as GithubAuthCheck.Result.Connected).account.login)
        assertEquals(1, store.accounts.size)
    }

    @Test fun pastedClassicTokenWithoutRepoIsRefusedWithReason() = runBlocking {
        val store = Store()
        val svc = ConnectionService(store, testProvider = { 0 }, githubUser = { error("unused") },
            githubAuth = { GhAuth(user, "read:user") }, testMcp = { 0 })
        val r = svc.submit(ConnectionRequest.parse("""{"kind":"github"}""").first!!, "ghp_noscope0123456789abcdefghijklmn", project = null)
        assertFalse(r.ok); assertTrue(r.text, r.text.contains("'repo' scope"))
        assertTrue(store.accounts.isEmpty())
    }

    @Test fun pushFailuresAreExplainedInsteadOfAskingAgain() {
        assertTrue(GithubPushErrors.isAuth("Push failed: TransportException: https://github.com/o/r.git: not authorized"))
        assertTrue(GithubPushErrors.isAuth("GitHub HTTP 403: Resource not accessible by integration"))
        assertFalse(GithubPushErrors.isAuth("origin: REJECTED_NONFASTFORWARD"))
        assertTrue(GithubPushErrors.rejected("origin: REJECTED_OTHER_REASON (permission denied)"))
        assertFalse(GithubPushErrors.rejected("origin: OK"))
        val refused = GithubPushErrors.refused("NexusGuide", "acme" to "app", "not authorized", verified = true)
        assertTrue(refused.contains("do NOT call request_connection") && refused.contains("acme/app"))
        assertTrue(GithubPushErrors.needsSignIn("GitHub rejected the saved token", "401").contains("Call request_connection"))
    }

    @Test fun stateLineTellsTheAgentNotToAskWhenConnected() {
        val line = ConnectionState.githubLine(classic.copy(scopes = "repo"))
        assertTrue(line.contains("CONNECTED as @NexusGuide") && line.contains("Do NOT call request_connection"))
        assertTrue(ConnectionState.githubLine(null).contains("NOT connected"))
    }

    @Test fun cardShowsWhyItAsks() {
        val r = ConnectionRequest.parse("""{"kind":"github","reason":"push","app_status":"GitHub rejected the saved token of @x (401)"}""").first!!
        assertEquals("GitHub rejected the saved token of @x (401)", r.status)
        assertEquals("Connected to GitHub as @NexusGuide with repo scope",
            ConnectionTexts.savedLine(GithubAuthCheck.connectedText(classic.copy(scopes = "repo"))))
    }
}
