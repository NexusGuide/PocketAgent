package com.pocketagent.app.git

import com.pocketagent.app.data.AppJson
import com.pocketagent.app.llm.Http
import com.pocketagent.app.llm.LlmException
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class GhRepo(val fullName: String, val name: String, val owner: String, val cloneUrl: String, val private: Boolean, val description: String?, val defaultBranch: String)
data class GhUser(val id: Long, val login: String, val name: String?, val email: String?)
/** v1.3.3: a /user check of a token: the user and the token's OAuth scopes (X-OAuth-Scopes; null when GitHub sends none). */
data class GhAuth(val user: GhUser, val scopes: String?)
/** An HTTP error from GitHub with its status code (401 = bad / expired token). */
class GhHttpException(val code: Int, message: String) : Exception(message)
data class GhIssue(val number: Int, val title: String, val state: String, val body: String?, val user: String, val isPr: Boolean, val url: String)

/**
 * GitHub REST API. [token] null = anonymous (public data only). v1.3.5: with [anonymousFallback] a read (GET) that GitHub
 * answers with 401 (the saved sign-in was revoked or expired) is repeated once without the Authorization header, so public
 * repositories stay readable; [anonymous] then becomes true. Writes (POST) never fall back.
 */
class GitHubApi(private val token: String?, private val base: String = "https://api.github.com", private val anonymousFallback: Boolean = false) {

    /** True after a read went out without a token (no account, or the token was rejected and [anonymousFallback] was on). */
    @Volatile var anonymous: Boolean = token == null
        private set
    /** True once GitHub answered 401 to this token. */
    @Volatile var tokenRejected: Boolean = false
        private set

    private fun req(path: String, auth: Boolean = true) = Request.Builder().url(base + path).apply {
            if (auth && token != null) header("Authorization", "Bearer $token")
        }
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", "PocketAgent")

    private suspend fun get(path: String): JsonElement {
        val first = Http.execute(req(path, auth = !anonymous).get().build()) { r ->
            if (r.code == 401 && token != null && !anonymous) { tokenRejected = true; if (anonymousFallback) return@execute null }
            if (!r.isSuccessful) throw GhHttpException(r.code, "GitHub " + Http.errorText(r))
            AppJson.parseToJsonElement(Http.readLimited(r, MAX_JSON).first)
        }
        if (first != null) return first
        anonymous = true
        return Http.execute(req(path, auth = false).get().build()) { r ->
            if (!r.isSuccessful) throw GhHttpException(r.code, "GitHub " + Http.errorText(r) +
                (if (r.code == 404) " (read without sign-in: the repository does not exist or is private)" else ""))
            AppJson.parseToJsonElement(Http.readLimited(r, MAX_JSON).first)
        }
    }

    private suspend fun post(path: String, body: JsonObject): JsonElement = Http.execute(
        req(path).post(body.toString().toRequestBody("application/json".toMediaType())).build()
    ) { r ->
        if (r.code == 401) tokenRejected = true
        if (!r.isSuccessful) throw GhHttpException(r.code, "GitHub " + Http.errorText(r))
        AppJson.parseToJsonElement(Http.readLimited(r, MAX_JSON).first)
    }

    /** v1.4 batch 3: PUT (merge). Never falls back to anonymous. */
    private suspend fun put(path: String, body: JsonObject): JsonElement = Http.execute(
        req(path).put(body.toString().toRequestBody("application/json".toMediaType())).build()
    ) { r ->
        if (r.code == 401) tokenRejected = true
        if (!r.isSuccessful) throw GhHttpException(r.code, "GitHub " + Http.errorText(r))
        AppJson.parseToJsonElement(Http.readLimited(r, MAX_JSON).first)
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    // ------------------------------------------------------------ v1.4 batch 3: pull requests

    suspend fun pulls(owner: String, repo: String, state: String = "open"): List<GhPull> =
        GhParse.pulls(get(repoPath(owner, repo) + "/pulls?state=${enc(state)}&per_page=50&sort=updated&direction=desc"))

    suspend fun pull(owner: String, repo: String, number: Int): GhPull = GhParse.pull(get(repoPath(owner, repo) + "/pulls/$number"))

    /** Check runs of [sha] plus legacy commit statuses (both may be empty). */
    suspend fun checks(owner: String, repo: String, sha: String): List<GhCheck> {
        if (sha.isBlank()) return emptyList()
        val runs = GhParse.checkRuns(get(repoPath(owner, repo) + "/commits/${enc(sha)}/check-runs?per_page=100"))
        val st = runCatching { GhParse.statuses(get(repoPath(owner, repo) + "/commits/${enc(sha)}/status")) }.getOrDefault(emptyList())
        return runs + st.filter { s -> runs.none { it.name == s.name } }
    }

    suspend fun pullReviewComments(owner: String, repo: String, number: Int): List<GhComment> =
        GhParse.reviewComments(get(repoPath(owner, repo) + "/pulls/$number/comments?per_page=100"))

    /** General comments and review bodies, oldest first. */
    suspend fun pullConversation(owner: String, repo: String, number: Int): List<GhComment> = GhParse.conversation(
        GhParse.issueComments(get(repoPath(owner, repo) + "/issues/$number/comments?per_page=100")),
        GhParse.reviews(get(repoPath(owner, repo) + "/pulls/$number/reviews?per_page=100")))

    /** PUT /pulls/{n}/merge. [sha] = the head the user saw (GitHub answers 409 when it moved). Returns (merged, message). */
    suspend fun merge(owner: String, repo: String, number: Int, method: MergeMethod, sha: String? = null): Pair<Boolean, String> =
        GhParse.mergeResult(put(repoPath(owner, repo) + "/pulls/$number/merge", buildJsonObject {
            put("merge_method", method.key); if (!sha.isNullOrBlank()) put("sha", sha)
        }))

    /** v1.4 batch 3: like [createPr] but returns the parsed pull request; [draft] by default. */
    suspend fun openPull(owner: String, repo: String, title: String, body: String, head: String, base: String, draft: Boolean = true): GhPull =
        GhParse.pull(post(repoPath(owner, repo) + "/pulls", buildJsonObject {
            put("title", title); put("body", body); put("head", head); put("base", base); put("draft", draft)
        }))

    suspend fun user(): Pair<String, String?> = userInfo().let { it.login to it.name }

    /** /user: id, login, display name and the public email (null when the user keeps it private). */
    suspend fun userInfo(): GhUser {
        val o = get("/user").jsonObject
        return GhUser(o["id"]?.jsonPrimitive?.longOrNull ?: 0, o.s("login") ?: throw LlmException("GitHub: no login in /user"),
            o.s("name")?.ifBlank { null }, o.s("email")?.ifBlank { null })
    }

    /** GET /user with the status code kept (401 → [GhHttpException]) and the token's scopes. */
    suspend fun auth(): GhAuth = Http.execute(req("/user").get().build()) { r ->
        if (!r.isSuccessful) throw GhHttpException(r.code, "GitHub " + Http.errorText(r))
        val o = AppJson.parseToJsonElement(Http.readLimited(r, MAX_JSON).first).jsonObject
        GhAuth(GhUser(o["id"]?.jsonPrimitive?.longOrNull ?: 0, o.s("login") ?: throw LlmException("GitHub: no login in /user"),
            o.s("name")?.ifBlank { null }, o.s("email")?.ifBlank { null }), r.header("X-OAuth-Scopes"))
    }

    /**
     * v1.3.3: can this token push to owner/repo? (GET /repos → permissions.push). 404 / 403 → false (no access);
     * other errors throw (unknown). Used for fine-grained tokens, which have no classic scopes.
     */
    suspend fun canPush(owner: String, repo: String): Boolean = Http.execute(req(repoPath(owner, repo)).get().build()) { r ->
        if (r.code == 404 || r.code == 403) return@execute false
        if (!r.isSuccessful) throw GhHttpException(r.code, "GitHub " + Http.errorText(r))
        val o = AppJson.parseToJsonElement(Http.readLimited(r, MAX_JSON).first).jsonObject
        (o["permissions"] as? JsonObject)?.let { p -> (p["push"] as? JsonPrimitive)?.booleanOrNull } ?: false
    }

    suspend fun repos(): List<GhRepo> = get("/user/repos?per_page=100&sort=updated&affiliation=owner,collaborator,organization_member").jsonArray.map {
        val o = it.jsonObject
        GhRepo(o.s("full_name") ?: "", o.s("name") ?: "", (o["owner"] as? JsonObject)?.s("login") ?: "", o.s("clone_url") ?: "",
            o["private"]?.jsonPrimitive?.booleanOrNull ?: false, o.s("description"), o.s("default_branch") ?: "main")
    }

    /** v1.3.5: public repositories of [login] (works without a token). */
    suspend fun publicRepos(login: String): List<GhRepo> = get("/users/${enc(login)}/repos?per_page=100&sort=updated").jsonArray.map {
        val o = it.jsonObject
        GhRepo(o.s("full_name") ?: "", o.s("name") ?: "", (o["owner"] as? JsonObject)?.s("login") ?: "", o.s("clone_url") ?: "",
            o["private"]?.jsonPrimitive?.booleanOrNull ?: false, o.s("description"), o.s("default_branch") ?: "main")
    }

    suspend fun defaultBranch(owner: String, repo: String): String = get(repoPath(owner, repo)).jsonObject.s("default_branch") ?: "main"

    private fun issue(o: JsonObject) = GhIssue(
        o["number"]?.jsonPrimitive?.intOrNull ?: 0, o.s("title") ?: "", o.s("state") ?: "", o.s("body"),
        o["user"]?.jsonObject?.s("login") ?: "", o.containsKey("pull_request"), o.s("html_url") ?: ""
    )

    suspend fun issues(owner: String, repo: String, state: String = "open"): List<GhIssue> =
        get(repoPath(owner, repo) + "/issues?state=${enc(state)}&per_page=50").jsonArray.map { issue(it.jsonObject) }.filter { !it.isPr }

    suspend fun issue(owner: String, repo: String, number: Int): GhIssue = issue(get(repoPath(owner, repo) + "/issues/$number").jsonObject)

    suspend fun issueComments(owner: String, repo: String, number: Int): List<Pair<String, String>> =
        get(repoPath(owner, repo) + "/issues/$number/comments?per_page=50").jsonArray.map {
            val o = it.jsonObject; (o["user"]?.jsonObject?.s("login") ?: "") to (o.s("body") ?: "")
        }

    // v1.2 hotfix: read a repository through the API (no clone, no HTML scraping)
    data class RepoMeta(val fullName: String, val description: String?, val defaultBranch: String, val private: Boolean, val language: String?, val stars: Int)

    suspend fun repoMeta(owner: String, repo: String): RepoMeta {
        val o = get(repoPath(owner, repo)).jsonObject
        return RepoMeta(o.s("full_name") ?: "$owner/$repo", o.s("description"), o.s("default_branch") ?: "main",
            o["private"]?.jsonPrimitive?.booleanOrNull ?: false, o.s("language"), o["stargazers_count"]?.jsonPrimitive?.intOrNull ?: 0)
    }

    /** Recursive file tree (path, "blob"|"tree"); truncated by GitHub for very large repos. */
    suspend fun tree(owner: String, repo: String, ref: String): List<Pair<String, String>> =
        get(repoPath(owner, repo) + "/git/trees/${enc(ref)}?recursive=1").jsonObject["tree"]?.jsonArray?.map {
            val o = it.jsonObject; (o.s("path") ?: "") to (o.s("type") ?: "blob")
        } ?: emptyList()

    /** A file's text, or a directory listing ("dir" to names). */
    suspend fun contents(owner: String, repo: String, path: String, ref: String?): Pair<String, String> {
        val e = get(repoPath(owner, repo) + "/contents/" + path.trim('/').split('/').joinToString("/") { enc(it) } + (ref?.let { "?ref=" + enc(it) } ?: ""))
        if (e is JsonArray) return "dir" to e.joinToString("\n") { val o = it.jsonObject; (if (o.s("type") == "dir") "📁 " else "") + (o.s("path") ?: "") }
        val o = e.jsonObject
        val b64 = o.s("content") ?: return "file" to "(no content: ${o.s("type")})"
        val bytes = java.util.Base64.getMimeDecoder().decode(b64)
        return "file" to (if (bytes.take(4000).any { it == 0.toByte() }) "(binary file, ${bytes.size} bytes)" else String(bytes, Charsets.UTF_8))
    }

    suspend fun readme(owner: String, repo: String): String? = runCatching {
        val o = get(repoPath(owner, repo) + "/readme").jsonObject
        String(java.util.Base64.getMimeDecoder().decode(o.s("content") ?: ""), Charsets.UTF_8)
    }.getOrNull()

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** v1.3.4 (GIT-02): owner / repo always URL-encoded (they can come from a remote URL or the model). */
    private fun repoPath(owner: String, repo: String) = "/repos/" + enc(owner) + "/" + enc(repo)

    companion object { const val MAX_JSON = 20_000_000L }

    /** Returns the PR html url. */
    suspend fun createPr(owner: String, repo: String, title: String, body: String, head: String, base: String): String {
        val o = post(repoPath(owner, repo) + "/pulls", buildJsonObject {
            put("title", title); put("body", body); put("head", head); put("base", base)
        }).jsonObject
        return "#${o["number"]?.jsonPrimitive?.intOrNull} ${o.s("html_url")}"
    }
}
