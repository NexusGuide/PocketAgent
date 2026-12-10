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
data class GhIssue(val number: Int, val title: String, val state: String, val body: String?, val user: String, val isPr: Boolean, val url: String)

class GitHubApi(private val token: String, private val base: String = "https://api.github.com") {

    private fun req(path: String) = Request.Builder().url(base + path)
        .header("Authorization", "Bearer $token")
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", "PocketAgent")

    private suspend fun get(path: String): JsonElement = Http.execute(req(path).get().build()) { r ->
        if (!r.isSuccessful) throw LlmException("GitHub " + Http.errorText(r))
        AppJson.parseToJsonElement(r.body!!.string())
    }

    private suspend fun post(path: String, body: JsonObject): JsonElement = Http.execute(
        req(path).post(body.toString().toRequestBody("application/json".toMediaType())).build()
    ) { r ->
        if (!r.isSuccessful) throw LlmException("GitHub " + Http.errorText(r))
        AppJson.parseToJsonElement(r.body!!.string())
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    suspend fun user(): Pair<String, String?> = userInfo().let { it.login to it.name }

    /** /user: id, login, display name and the public email (null when the user keeps it private). */
    suspend fun userInfo(): GhUser {
        val o = get("/user").jsonObject
        return GhUser(o["id"]?.jsonPrimitive?.longOrNull ?: 0, o.s("login") ?: throw LlmException("GitHub: no login in /user"),
            o.s("name")?.ifBlank { null }, o.s("email")?.ifBlank { null })
    }

    suspend fun repos(): List<GhRepo> = get("/user/repos?per_page=100&sort=updated&affiliation=owner,collaborator,organization_member").jsonArray.map {
        val o = it.jsonObject
        GhRepo(o.s("full_name")!!, o.s("name")!!, o["owner"]!!.jsonObject.s("login")!!, o.s("clone_url")!!,
            o["private"]?.jsonPrimitive?.booleanOrNull ?: false, o.s("description"), o.s("default_branch") ?: "main")
    }

    suspend fun defaultBranch(owner: String, repo: String): String = get("/repos/$owner/$repo").jsonObject.s("default_branch") ?: "main"

    private fun issue(o: JsonObject) = GhIssue(
        o["number"]!!.jsonPrimitive.int, o.s("title") ?: "", o.s("state") ?: "", o.s("body"),
        o["user"]?.jsonObject?.s("login") ?: "", o.containsKey("pull_request"), o.s("html_url") ?: ""
    )

    suspend fun issues(owner: String, repo: String, state: String = "open"): List<GhIssue> =
        get("/repos/$owner/$repo/issues?state=$state&per_page=50").jsonArray.map { issue(it.jsonObject) }.filter { !it.isPr }

    suspend fun issue(owner: String, repo: String, number: Int): GhIssue = issue(get("/repos/$owner/$repo/issues/$number").jsonObject)

    suspend fun issueComments(owner: String, repo: String, number: Int): List<Pair<String, String>> =
        get("/repos/$owner/$repo/issues/$number/comments?per_page=50").jsonArray.map {
            val o = it.jsonObject; (o["user"]?.jsonObject?.s("login") ?: "") to (o.s("body") ?: "")
        }

    /** Returns the PR html url. */
    suspend fun createPr(owner: String, repo: String, title: String, body: String, head: String, base: String): String {
        val o = post("/repos/$owner/$repo/pulls", buildJsonObject {
            put("title", title); put("body", body); put("head", head); put("base", base)
        }).jsonObject
        return "#${o["number"]?.jsonPrimitive?.intOrNull} ${o.s("html_url")}"
    }
}
