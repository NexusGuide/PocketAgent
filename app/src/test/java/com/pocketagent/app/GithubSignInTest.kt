package com.pocketagent.app

import com.pocketagent.app.agent.*
import com.pocketagent.app.git.*
import com.pocketagent.app.util.TokenPolicy
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

/**
 * v1.3.5: "GitHub rejected the saved token of @NexusGuide (401)". Checks that the 401 is GitHub's answer and not a malformed
 * request (headers, host, token pinning), that a dead browser sign-in is never called a "token", that the card's state is
 * carried in the request, and that public repositories stay readable without sign-in while writes never fall back.
 */
class GithubSignInTest {
    private fun base(s: MockWebServer) = s.url("").toString().trimEnd('/')
    private val userJson = """{"id":42,"login":"NexusGuide","name":"Nexus"}"""

    @Test fun apiRequestIsWellFormed() = runBlocking<Unit> {
        val s = MockWebServer(); s.enqueue(MockResponse().setBody(userJson).addHeader("X-OAuth-Scopes", "repo, workflow")); s.start()
        try {
            val auth = GitHubApi("gho_abc123", base(s)).auth()
            assertEquals("NexusGuide", auth.user.login); assertEquals("repo, workflow", auth.scopes)
            val r = s.takeRequest()
            assertEquals("/user", r.path); assertEquals("GET", r.method)
            assertEquals("Bearer gho_abc123", r.getHeader("Authorization"))
            assertEquals("application/vnd.github+json", r.getHeader("Accept"))
            assertEquals("PocketAgent", r.getHeader("User-Agent"))
            assertEquals("2022-11-28", r.getHeader("X-GitHub-Api-Version"))
        } finally { s.shutdown() }
    }

    @Test fun defaultApiBaseIsApiGithubCom() {
        // the REST client is not subject to the git-remote pinning: it always talks to https://api.github.com
        val f = GitHubApi::class.java.getDeclaredField("base").apply { isAccessible = true }
        assertEquals("https://api.github.com", f.get(GitHubApi("t")))
    }

    @Test fun rejectedTokenStatusIsKept() = runBlocking<Unit> {
        val s = MockWebServer(); s.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}""")); s.start()
        try {
            val e = runCatching { GitHubApi("gho_dead", base(s)).auth() }.exceptionOrNull()
            assertTrue(e is GhHttpException && e.code == 401)
        } finally { s.shutdown() }
    }

    @Test fun readFallsBackToAnonymousOn401() = runBlocking<Unit> {
        val s = MockWebServer()
        s.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}"""))
        s.enqueue(MockResponse().setBody("""{"full_name":"NexusGuide/PocketAgent","default_branch":"main","private":false,"stargazers_count":1}"""))
        s.enqueue(MockResponse().setBody("""{"full_name":"NexusGuide/PocketAgent","default_branch":"main","private":false}"""))
        s.start()
        try {
            val api = GitHubApi("gho_dead", base(s), anonymousFallback = true)
            val meta = api.repoMeta("NexusGuide", "PocketAgent")
            assertEquals("NexusGuide/PocketAgent", meta.fullName)
            assertTrue(api.anonymous); assertTrue(api.tokenRejected)
            assertEquals("Bearer gho_dead", s.takeRequest().getHeader("Authorization"))
            assertNull(s.takeRequest().getHeader("Authorization"))
            // later reads go straight out without the dead token (one request, no header)
            api.defaultBranch("NexusGuide", "PocketAgent")
            assertNull(s.takeRequest().getHeader("Authorization"))
            assertEquals(3, s.requestCount)
        } finally { s.shutdown() }
    }

    @Test fun anonymousFallbackOff_throws401() = runBlocking<Unit> {
        val s = MockWebServer(); s.enqueue(MockResponse().setResponseCode(401)); s.start()
        try {
            val e = runCatching { GitHubApi("gho_dead", base(s)).repoMeta("a", "b") }.exceptionOrNull()
            assertTrue(e.toString(), e is GhHttpException && e.code == 401)
            assertEquals(1, s.requestCount)
        } finally { s.shutdown() }
    }

    @Test fun privateRepoAnonymousSays404Private() = runBlocking<Unit> {
        val s = MockWebServer(); s.enqueue(MockResponse().setResponseCode(401)); s.enqueue(MockResponse().setResponseCode(404).setBody("{}")); s.start()
        try {
            val e = runCatching { GitHubApi("gho_dead", base(s), anonymousFallback = true).repoMeta("a", "secret") }.exceptionOrNull()
            assertTrue(e is GhHttpException && e.code == 404 && e.message!!.contains("private"))
        } finally { s.shutdown() }
    }

    @Test fun noTokenSendsNoAuthorization() = runBlocking<Unit> {
        val s = MockWebServer(); s.enqueue(MockResponse().setBody("[]")); s.start()
        try {
            val api = GitHubApi(null, base(s))
            assertTrue(api.publicRepos("NexusGuide").isEmpty())
            val r = s.takeRequest()
            assertEquals("/users/NexusGuide/repos?per_page=100&sort=updated", r.path); assertNull(r.getHeader("Authorization"))
            assertTrue(api.anonymous)
        } finally { s.shutdown() }
    }

    @Test fun writesNeverFallBack() = runBlocking<Unit> {
        val s = MockWebServer(); s.enqueue(MockResponse().setResponseCode(401)); s.enqueue(MockResponse().setBody("{}")); s.start()
        try {
            val api = GitHubApi("gho_dead", base(s), anonymousFallback = true)
            val e = runCatching { api.createPr("a", "b", "t", "", "x", "main") }.exceptionOrNull()
            assertTrue(e is GhHttpException && e.code == 401)
            assertEquals(1, s.requestCount); assertTrue(api.tokenRejected)
        } finally { s.shutdown() }
    }

    @Test fun tokenPinningKeepsGithubRemotes() {
        listOf("https://github.com/NexusGuide/PocketAgent.git", "https://github.com/NexusGuide/PocketAgent", "https://www.github.com/a/b.git",
            "https://GitHub.com/a/b.git", "https://github.com:443/a/b.git", "https://NexusGuide@github.com/NexusGuide/PocketAgent.git")
            .forEach { assertTrue(it, TokenPolicy.githubTokenAllowed(it)) }
        listOf("http://github.com/a/b.git", "https://u:p@github.com/a/b.git", "https://github.com.evil.io/a/b.git", "https://evil.io/github.com/a/b",
            "https://github.com:8443/a/b.git", "https://gitlab.com/a/b.git", null, "")
            .forEach { assertFalse(it.toString(), TokenPolicy.githubTokenAllowed(it)) }
        // JGit gets the token for github.com remotes; nothing else (REST calls do not go through this check)
        assertNotNull(GitService.creds("gho_x", "https://github.com/a/b.git"))
        assertNull(GitService.creds("gho_x", "https://example.com/a/b.git"))
    }

    private val device = GitHubAccount("NexusGuide", "gho_dead0123456789abcdefghij", 42, via = "device")
    private fun check(validate: suspend (String) -> GhAuth, refresh: suspend (String) -> DeviceFlow.Poll.Token = { error("refresh must not be needed") }) =
        GithubAuthCheck(validate, refresh, {}, null, now = { 1_000L })

    @Test fun deadBrowserSignInIsNotCalledAToken() = runBlocking<Unit> {
        // OAuth App tokens have no refresh token: a 401 goes straight to "sign in again" without any refresh attempt
        val r = check({ throw GhHttpException(401, "Bad credentials") }).check(device) as GithubAuthCheck.Result.NeedsCard
        assertEquals(GithubAuthCheck.Problem.REJECTED, r.problem)
        assertEquals("NexusGuide", r.account?.login)
        assertFalse(r.reason, r.reason.contains("token", ignoreCase = true))
        assertTrue(r.reason.contains("sign in again", ignoreCase = true) && r.reason.contains("browser"))
        val t = check({ throw GhHttpException(401, "Bad credentials") }).check(device.copy(via = "token")) as GithubAuthCheck.Result.NeedsCard
        assertTrue(t.reason.contains("token"))
        assertEquals(GithubAuthCheck.Problem.NO_ACCOUNT, (check({ error("x") }).check(null) as GithubAuthCheck.Result.NeedsCard).problem)
    }

    @Test fun nonAuthErrorsDoNotKillTheSignIn() = runBlocking<Unit> {
        assertTrue(check({ throw GhHttpException(500, "boom") }).check(device) is GithubAuthCheck.Result.Connected)
        assertTrue(check({ throw java.io.IOException("offline") }).check(device) is GithubAuthCheck.Result.Connected)
    }

    @Test fun cardCarriesProblemAndVia() {
        val r = ConnectionRequest.parse("""{"kind":"github","app_status":"x","app_problem":"REJECTED","app_login":"NexusGuide","app_via":"device"}""").first!!
        assertTrue(r.signInDead); assertEquals("NexusGuide", r.problemLogin); assertEquals("device", r.problemVia)
        assertFalse(ConnectionRequest.parse("""{"kind":"github","app_problem":"MISSING_SCOPE"}""").first!!.signInDead)
        assertFalse(ConnectionRequest.parse("""{"kind":"github"}""").first!!.signInDead)
        assertTrue(ConnectionRequest.parse("""{"kind":"github","app_problem":"EXPIRED"}""").first!!.signInDead)
    }

    @Test fun newSignInReplacesTheDeadTokenOnTheSameAccount() {
        val (list, def) = GitHubAccounts.upsert(listOf(device), "NexusGuide", device.copy(token = "gho_new", addedAt = 5))
        assertEquals(1, list.size); assertEquals("gho_new", list[0].token); assertEquals("device", list[0].via); assertEquals("NexusGuide", def)
    }

    @Test fun readNotesTellTheAgentToKeepGoing() {
        assertEquals("", GithubReadNotes.note(false, false, "x"))
        val n = GithubReadNotes.note(true, true, "NexusGuide")
        assertTrue(n.contains("public") && n.contains("@NexusGuide") && n.contains("only if you must push"))
        assertTrue(GithubReadNotes.note(true, false, null).contains("public data only"))
        assertTrue(ConnectionState.githubLine(null).contains("without any sign-in"))
    }

    @Test fun gitReadsRetryAnonymouslyOnlyOnAuthFailures() = runBlocking<Unit> {
        val seen = mutableListOf<Boolean>()
        val r = GitService.readWithFallback("gho_dead", "https://github.com/a/b.git") { c ->
            seen += (c != null); if (c != null) throw org.eclipse.jgit.api.errors.TransportException("https://github.com/a/b.git: not authorized") else "ok"
        }
        assertEquals("ok", r); assertEquals(listOf(true, false), seen)
        // other errors are not retried
        val e = runCatching { GitService.readWithFallback("gho_x", "https://github.com/a/b.git") { _ -> throw java.io.IOException("connection reset") } }.exceptionOrNull()
        assertTrue(e is java.io.IOException)
        // no token → nothing to fall back from
        var n = 0
        runCatching { GitService.readWithFallback(null, "https://github.com/a/b.git") { _ -> n++; throw org.eclipse.jgit.api.errors.TransportException("not authorized") } }
        assertEquals(1, n)
        assertTrue(GitService.isAuthFailure(RuntimeException("x", org.eclipse.jgit.errors.TransportException("Authentication is required but no CredentialsProvider has been registered"))))
        assertFalse(GitService.isAuthFailure(java.io.IOException("timeout")))
    }

    @Test fun anonymousCloneOfAPublicRepoWorksWithDeadToken() = runBlocking<Unit> {
        // a local "public" repository: JGit sends no credentials to file:// remotes, so the clone succeeds with or without a token
        val src = kotlin.io.path.createTempDirectory("pa-src").toFile()
        org.eclipse.jgit.api.Git.init().setDirectory(src).call().use { g ->
            java.io.File(src, "a.txt").writeText("hi"); g.add().addFilepattern("a.txt").call()
            g.commit().setMessage("m").setAuthor("a", "a@b").setCommitter("a", "a@b").setSign(false).call()
        }
        val dst = kotlin.io.path.createTempDirectory("pa-dst").toFile().resolve("c")
        GitService.clone(src.toURI().toString(), dst, "gho_dead")
        assertEquals("hi", java.io.File(dst, "a.txt").readText())
        src.deleteRecursively(); dst.parentFile.deleteRecursively()
    }
}
