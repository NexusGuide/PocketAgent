package com.pocketagent.app.agent

import com.pocketagent.app.data.AppJson
import com.pocketagent.app.git.GitHubAccount
import com.pocketagent.app.git.GitHubApi
import com.pocketagent.app.git.GitService
import com.pocketagent.app.llm.Http
import com.pocketagent.app.llm.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.Request
import java.io.File

@Serializable
data class FileChange(val path: String, val kind: String, val oldText: String? = null, val newText: String? = null, // kind: write|edit|delete
    /** v1.3.4 (AGENT-01): fingerprint of the file when the change was proposed (ContentHash); apply refuses when it changed since. */
    val oldHash: String? = null)

/** v1.3.4: the file changed after the agent proposed the change (another edit, the user, a sub-agent): nothing was written. */
class StaleChangeException(path: String) : IllegalStateException("$path changed after this change was proposed; nothing was written. Read the file again and redo the change.")

data class ToolOutcome(val text: String, val isError: Boolean = false, val change: FileChange? = null)

enum class AgentMode(val key: String) { ASK("ask"), PLAN("plan"), AGENT("agent");
    companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: AGENT }
}

object ToolSpecs {
    private fun schema(required: List<String>, props: JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("type", "object")
        putJsonObject("properties", props)
        putJsonArray("required") { required.forEach { add(it) } }
    }
    private fun JsonObjectBuilder.str(name: String, desc: String) = putJsonObject(name) { put("type", "string"); put("description", desc) }
    private fun JsonObjectBuilder.bool(name: String, desc: String) = putJsonObject(name) { put("type", "boolean"); put("description", desc) }
    private fun JsonObjectBuilder.int(name: String, desc: String) = putJsonObject(name) { put("type", "integer"); put("description", desc) }

    val READ_ONLY = setOf("request_connection", "web_search", "web_fetch", "github_list_repos", "list_dir", "read_file", "search_code", "fetch_url", "git_status", "git_diff", "github_list_issues", "github_read_issue", "github_read_repo",
        "codebase_search", "memory_read", "load_skill", "spawn_subagent", "session_search")
    val FILE_WRITE = setOf("write_file", "edit_file", "delete_file")

    val all: List<ToolSpec> = listOf(
        ToolSpec("list_dir", "List files and folders in a directory of the project (relative path, '.' for root).",
            schema(listOf()) { str("path", "Directory relative to project root. Default '.'"); bool("recursive", "List recursively (max depth 4). Default false") }),
        ToolSpec("read_file", "Read a text file from the project. Optionally a 1-based inclusive line range.",
            schema(listOf("path")) { str("path", "File path relative to project root"); int("start_line", "First line (1-based)"); int("end_line", "Last line (inclusive)") }),
        ToolSpec("write_file", "Create or overwrite a file with the full given content. Parent folders are created.",
            schema(listOf("path", "content", "summary")) { str("path", "File path relative to project root"); str("content", "Full new file content"); str("summary", "REQUIRED. One or two short, plain, non-technical sentences in the language of the user's last message, saying what will happen and why, e.g. \"I'll download the zirnevis project into a new folder and list its files. Nothing gets changed.\" (shown big on the approval card)") }),
        ToolSpec("edit_file", "Edit a file by exact search/replace. old_string must match exactly (including whitespace) and be unique unless replace_all=true. Read the file first.",
            schema(listOf("path", "old_string", "new_string")) { str("path", "File path"); str("old_string", "Exact text to find"); str("new_string", "Replacement text"); bool("replace_all", "Replace every occurrence"); str("summary", "One plain sentence in the user's language: what this change does and why") }),
        ToolSpec("delete_file", "Delete a file (or empty folder) in the project.",
            schema(listOf("path", "summary")) { str("path", "Path relative to project root"); str("summary", "REQUIRED. One or two short, plain, non-technical sentences in the language of the user's last message, saying what will happen and why, e.g. \"I'll download the zirnevis project into a new folder and list its files. Nothing gets changed.\" (shown big on the approval card)") }),
        ToolSpec("search_code", "Search file contents with a regex (or literal) across the project, like grep. Returns path:line: text.",
            schema(listOf("pattern")) { str("pattern", "Regular expression (Java syntax)"); str("path", "Sub-directory to search. Default '.'"); str("file_glob", "Optional filename glob like *.kt"); bool("literal", "Treat pattern as literal text"); bool("ignore_case", "Case-insensitive") }),
        ToolSpec("fetch_url", "HTTP GET a URL and return its text content (HTML is converted to plain text).",
            schema(listOf("url")) { str("url", "http(s) URL") }),
        ToolSpec("web_search", "Search the web (DuckDuckGo) for documentation, error messages, library versions. Returns titles, URLs and snippets; then read a page with web_fetch. Not for GitHub repos of the connected account (use github_list_repos / github_read_repo).",
            schema(listOf("query")) { str("query", "Search query"); int("max_results", "1-10 (default 6)") }),
        ToolSpec("web_fetch", "Read a web page as clean, readable text (headings, lists, code, links), paged for long pages.",
            schema(listOf("url")) { str("url", "http(s) URL"); int("start", "Character offset to continue a long page (from the previous result's footer)") }),
        ToolSpec("github_list_repos", "List the repositories of the connected GitHub account (name, private/public, description, default branch). Use it to find a repo the user names (e.g. 'check the zirnevis repo'), then github_read_repo.",
            schema(listOf()) { str("filter", "Optional text to filter repo names") }),
        ToolSpec("request_connection", "Ask the user to connect an account or save an API key/token. Shows a secure card in the chat where the user types the secret (you never see it), the app saves it encrypted and tests it, and you get the verification result (e.g. GitHub login). Use it whenever a task needs a key/token/login that is missing or rejected. NEVER ask the user to paste a key or token into the chat. kind: openai | anthropic | gemini | openrouter | deepseek | groq (AI provider API key), github (GitHub account: browser sign-in or token; only when GitHub is NOT connected or a GitHub call reported a sign-in problem — when it is connected the app answers at once), mcp (auth token of the MCP server named in name), secret (a named secret for http_request {{secret:NAME}}; name required).",
            schema(listOf("kind", "reason")) { str("kind", "openai | anthropic | gemini | openrouter | deepseek | groq | github | mcp | secret"); str("name", "For secret: the secret name (e.g. STRIPE_KEY). For mcp: the server name"); str("reason", "One short sentence shown to the user: why it is needed") }),
        ToolSpec("git_setup", "Prepare the project for GitHub after an account is connected: sets the repository's git user.name/user.email from the project's GitHub account (noreply email when the email is private) and, if given, sets the 'origin' remote. init=true creates the repository first if needed.",
            schema(listOf()) { str("remote_url", "Optional https://github.com/OWNER/REPO.git to set as origin (https only)"); bool("init", "git init first when the project is not a repository") }),
        ToolSpec("git_status", "Show git status of the project.", schema(listOf()) {}),
        ToolSpec("git_diff", "Show unified git diff of working tree changes (or staged).",
            schema(listOf()) { str("path", "Optional path filter"); bool("staged", "Show staged changes instead") }),
        ToolSpec("git_commit", "Stage all changes and create a commit.",
            schema(listOf("message")) { str("message", "Commit message") }),
        ToolSpec("git_push", "Push the current branch (or given branch) to origin with the project's connected GitHub account (its saved token is used directly: do not call request_connection first). May ask the user for approval (Settings → Permissions).",
            schema(listOf("summary")) { str("branch", "Branch to push (default current)"); str("summary", "REQUIRED. One or two short, plain, non-technical sentences in the language of the user's last message, saying what will happen and why, e.g. \"I'll download the zirnevis project into a new folder and list its files. Nothing gets changed.\" (shown big on the approval card)") }),
        ToolSpec("github_list_issues", "List issues of the project's GitHub repository (origin remote).",
            schema(listOf()) { str("state", "open | closed | all (default open)") }),
        ToolSpec("github_read_repo", "Read a GitHub repository through the GitHub API with the connected account (works for the user's private repos too). Without path: description, default branch, file tree and README. With path: that file's content or that folder's listing. Prefer this over fetch_url for github.com.",
            schema(listOf()) { str("repo", "OWNER/NAME, or just NAME for a repo of the connected account. Default: the project's origin"); str("path", "Optional file or folder path in the repo"); str("ref", "Optional branch, tag or commit") }),
        ToolSpec("github_read_issue", "Read a GitHub issue with its comments.",
            schema(listOf("number")) { int("number", "Issue number") }),
        ToolSpec("github_create_branch", "Create a new git branch from the current HEAD and check it out.",
            schema(listOf("name")) { str("name", "Branch name, e.g. fix/issue-12") }),
        ToolSpec("github_create_pr", "Push the head branch and open a Pull Request on GitHub with the connected account (no request_connection needed first). Commit your changes first. May ask the user for approval (Settings → Permissions).",
            schema(listOf("title")) { str("title", "PR title"); str("body", "PR description (markdown), e.g. 'Fixes #12'"); str("head", "Head branch (default current)"); str("base", "Base branch (default repo default branch)") }),
        ToolSpec("codebase_search", "Semantic/keyword search over the indexed codebase. Use natural language ('where is the login token refreshed') to find relevant code chunks before reading files.",
            schema(listOf("query")) { str("query", "What you are looking for"); int("top_k", "Number of results (default 8)") }),
        ToolSpec("run_command", "Run a shell command in the project directory on the phone (Termux bash at native speed, or the built-in Alpine Linux /bin/sh), e.g. tests, builds, linters, package installs. Returns stdout, stderr and exit code. Requires user confirmation unless auto-approved.",
            schema(listOf("cmd", "summary", "risk")) { str("cmd", "Shell command, e.g. 'python -m pytest -q'. Keep it small and single-purpose (no long chains of unrelated commands)"); str("summary", "REQUIRED. One or two short, plain, non-technical sentences in the language of the user's last message, saying what will happen and why, e.g. \"I'll download the zirnevis project into a new folder and list its files. Nothing gets changed.\" (shown big on the approval card)"); str("risk", "read_only | changes_files | network | deletes (the most serious one that applies)"); str("cwd", "Working directory relative to the project root (default '.')"); int("timeout", "Timeout in seconds (default from settings)"); bool("keep_running", "For long-running processes (dev servers, watchers): return after ~15 s with the output so far and keep the process running; stop it later with stop_process(id).") }),
        ToolSpec("install_package", "Install system packages with the engine's package manager (Termux: pkg, e.g. python nodejs-lts openjdk-17 rust golang clang; built-in Alpine: apk, Termux names are mapped). Requires confirmation unless auto-approved.",
            schema(listOf("names")) { putJsonObject("names") { put("type", "array"); put("description", "Package names"); putJsonObject("items") { put("type", "string") } } }),
        ToolSpec("stop_process", "Stop a background process started with run_command keep_running=true.",
            schema(listOf("id")) { str("id", "Process id returned by run_command") }),
        ToolSpec("run_diagnostics", "Run the project's diagnostics command (compiler/linter/tests configured by the user, or a guessed default) on the execution engine and return the errors. Use it after editing code to verify, and fix reported errors.",
            schema(listOf()) { }),
        ToolSpec("http_request", "Make an HTTP request (APIs, webhooks). Use {{secret:NAME}} placeholders in url/headers/body to insert saved secrets; never ask for raw secrets. Non-GET requests require user confirmation.",
            schema(listOf("url")) { str("method", "GET, POST, PUT, PATCH, DELETE (default GET)"); str("url", "Full URL"); putJsonObject("headers") { put("type", "object"); put("description", "Header map, e.g. {\"Authorization\": \"Bearer {{secret:API_KEY}}\"}"); putJsonObject("additionalProperties") { put("type", "string") } }; str("body", "Request body (string; JSON as text)") }),
        ToolSpec("load_skill", "Load the full instructions of a skill listed in the system prompt, then follow them.",
            schema(listOf("name")) { str("name", "Skill name") }),
        ToolSpec("memory_read", "Read persistent memory: 'project' (notes about this project) or 'global' (user preferences across projects).",
            schema(listOf()) { str("scope", "project | global (default project)") }),
        ToolSpec("memory_write", "Save durable facts to memory for future sessions (conventions, decisions, commands that work, user preferences). mode=append adds a line; replace overwrites the whole memory.",
            schema(listOf("content")) { str("scope", "project | global (default project)"); str("content", "Text to save (markdown)"); str("mode", "append | replace (default append)") }),
        ToolSpec("session_search", "Search the user's earlier chats (full-text over past messages) to recall decisions, fixes, commands or context from previous sessions without asking the user again. Returns matching chats with short snippets; words match whole words and word starts, all words must appear.",
            schema(listOf("query")) { str("query", "Words to look for (any language), e.g. \"gradle proxy aapt2\""); str("scope", "project (default: chats of this project) | all (every chat)"); int("limit", "Max matching messages, 1-20 (default 8)") }),
        ToolSpec("skill_create", "Save a reusable skill (a short markdown procedure) learned from this task, so future sessions can follow it with load_skill. Use it after solving a non-trivial, repeatable procedure (a build/release recipe, a project-specific workflow, a fix pattern) — not for one-off facts (use memory_write) or trivial steps. The user is asked to approve it.",
            schema(listOf("name", "description", "body")) { str("name", "kebab-case, 2-48 chars, e.g. \"release-android-apk\""); str("description", "One line in the user's language: when to use this skill (shown on the approval card and in the skill list)"); str("body", "Markdown instructions: numbered steps, exact commands/paths that worked, pitfalls. No secrets."); str("scope", "app (default: all projects) | project (only this project, saved in .pocketagent/skills)") }),
        ToolSpec("skill_patch", "Improve an existing app or project skill (built-in skills cannot be changed): replace an exact snippet of its body (old_string → new_string, read it with load_skill first), or give the full new body, and/or a new description. The user is asked to approve it.",
            schema(listOf("name")) { str("name", "Skill name"); str("old_string", "Exact text in the skill body to replace (unique)"); str("new_string", "Replacement text"); str("body", "Full new body instead of old_string/new_string"); str("description", "New one-line description") }),
        ToolSpec("spawn_subagent", "Delegate a self-contained sub-task to a sub-agent with its own fresh context on the same project. It works independently and returns a summary. Several calls in one turn run in parallel (max 3 at once). When splitting work, each call must cover a DIFFERENT part: start `task` with that part (e.g. \"UI + build: …\") and give it its own `title`. Give complete instructions; the sub-agent cannot see this conversation.",
            schema(listOf("task")) { str("task", "Complete, self-contained task description for THIS part only, starting with the part's name"); str("title", "Short title of this part shown to the user (2-5 words, in the user's language), e.g. \"UI + build\""); str("mode", "ask | plan | agent (default: same as yours; never more permissive)"); str("agent", "Optional: name of a custom sub-agent of this project (listed in the system prompt) whose instructions, model and tool limits to use") }),
        ToolSpec("schedule_task", "Schedule a prompt to run later in the background in this project (once, daily, every N hours or weekly); each run is a background task that notifies the user when done. The user must approve it on a card. Use it only when the user asks for something to happen later or regularly.",
            schema(listOf("prompt", "schedule")) { str("prompt", "The complete instruction the background agent gets at each run (it cannot see this chat), in the user's language"); str("schedule", "once | daily | every_hours | weekly"); str("time", "HH:MM, 24h, in the user's local time (once, daily, weekly)"); str("date", "YYYY-MM-DD for once (default: the next time that HH:MM comes)"); int("every_hours", "For every_hours: 1-168"); str("weekday", "For weekly: mon | tue | wed | thu | fri | sat | sun"); str("mode", "agent (default) | plan | ask"); bool("wifi_only", "Run only on Wi-Fi"); bool("charging_only", "Run only while charging") }),
    )

    /** v1.4 batch 3: the review pass's own tool (only offered during /review runs). */
    val review: ToolSpec = ToolSpec(Review.TOOL, "Report ONE problem found in the code review (call once per problem). The app shows it to the user as a card with Fix / Dismiss.",
        schema(listOf("file", "start_line", "severity", "title", "explanation")) {
            str("file", "Path relative to the project root"); int("start_line", "First line of the problem (1-based, new version of the file)"); int("end_line", "Last line (default start_line)")
            putJsonObject("severity") { put("type", "string"); putJsonArray("enum") { add("high"); add("medium"); add("low") }; put("description", "high = bug/crash/data loss/security; medium = edge cases, leaks, error handling; low = minor") }
            str("title", "One short line, in the user's language"); str("explanation", "What is wrong, when it breaks and why it matters (user's language)"); str("suggested_fix", "Concrete fix: code or steps")
        })

    /** Tools of a review run: read-only project / web / GitHub reading + report_finding. */
    fun forReview(): List<ToolSpec> = all.filter { it.name in CustomAgents.READONLY_TOOLS } + review
    fun allowedInReview(name: String) = name in CustomAgents.READONLY_TOOLS || name == Review.TOOL

    /** v1.4: tools that only talk to the user / the chat's state; Plan and Agent modes (never Ask, never sub-agents). */
    val INTERACTIVE = setOf("todo_write", "ask_user")
    /** Tools sub-agents never get (they have no chat of their own to show cards in). */
    val NOT_FOR_SUBAGENTS = setOf("spawn_subagent", "request_connection", "skill_create", "skill_patch", "schedule_task") + INTERACTIVE

    val interactive: List<ToolSpec> = listOf(
        ToolSpec("todo_write", "Create or update your to-do list for this task (shown to the user as a compact progress card). Each call REPLACES the whole list: always send every item with its current status. Use it for multi-step work (3+ steps): add the steps at the start, keep exactly one item in_progress, mark an item done as soon as it is finished, add items you discover. Skip it for trivial one-step requests. Item text: short, in the user's language.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("items") {
                        put("type", "array"); put("description", "The FULL list, in order (max 30)")
                        putJsonObject("items") {
                            put("type", "object")
                            putJsonObject("properties") {
                                str("id", "Stable id, e.g. \"1\", \"2\" (keep ids when updating)")
                                str("text", "Short step description (user's language)")
                                putJsonObject("status") { put("type", "string"); putJsonArray("enum") { add("pending"); add("in_progress"); add("done") } }
                            }
                            putJsonArray("required") { add("id"); add("text"); add("status") }
                        }
                    }
                }
                putJsonArray("required") { add("items") }
            }),
        ToolSpec("ask_user", "Ask the user a question and wait for the answer (the run pauses; the user taps a choice, may also type text). Use it for clarifying questions or decisions only the user can make (requirements, trade-offs, which option); do not use it for permission to run tools (the app asks for approvals itself) or for questions you can answer by reading the code. One question per call, 2-6 short options in the user's language.",
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    str("question", "The question, short and specific, in the user's language")
                    putJsonObject("options") { put("type", "array"); put("description", "2-6 short answer choices (each under 80 chars)"); putJsonObject("items") { put("type", "string") } }
                    bool("allow_free_text", "Let the user type their own answer too (default true)")
                    bool("multi_select", "Allow choosing several options (default false)")
                }
                putJsonArray("required") { add("question"); add("options") }
            }),
    )

    fun forMode(mode: AgentMode) = when (mode) {
        AgentMode.AGENT -> all + interactive
        AgentMode.PLAN -> all.filter { it.name in READ_ONLY } + interactive
        AgentMode.ASK -> all.filter { it.name in READ_ONLY }
    }

    /** Whether [mode] may run [name] (built-in tools; MCP tools are Agent-only and checked by the caller). */
    fun allowed(mode: AgentMode, name: String): Boolean = when (mode) {
        AgentMode.AGENT -> true
        AgentMode.PLAN -> name in READ_ONLY || name in INTERACTIVE
        AgentMode.ASK -> name in READ_ONLY
    }
}

const val NOT_CONNECTED = "GitHub is not connected for this project. Call request_connection with kind=github so the user can sign in, then retry. (Reading a PUBLIC repository needs no sign-in: use github_read_repo with owner/name.)"

class ToolExecutor(
    private val root: File,
    private val githubAccount: suspend () -> GitHubAccount?,
    private val gitAuthor: suspend () -> Pair<String, String>,
    private val confirm: suspend (title: String, message: String) -> Boolean,
    private val ext: ExtraTools? = null,
    /**
     * v1.3.3: explains a GitHub push / PR failure that looks like an auth problem (token re-checked, repo permission):
     * returns the tool result for the model, or null when it is not an auth problem.
     */
    private val githubAuthHelp: (suspend (String) -> String?)? = null,
) {
    private val maxOut = 24_000

    /** Push / PR errors: auth-looking ones are diagnosed instead of sending the agent back to request_connection. */
    private suspend fun ghFailure(raw: String): ToolOutcome =
        ToolOutcome(githubAuthHelp?.takeIf { GithubPushErrors.isAuth(raw) }?.invoke(raw) ?: raw, true)

    private fun resolve(path: String?): File {
        val p = (path ?: ".").trim().removePrefix("/").ifBlank { "." }
        val f = File(root, p).canonicalFile
        val r = root.canonicalFile
        if (f != r && !f.path.startsWith(r.path + File.separator)) throw IllegalArgumentException("Path escapes project root: $path")
        return f
    }
    private fun rel(f: File) = f.relativeTo(root.canonicalFile).invariantSeparatorsPath.ifEmpty { "." }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.toBooleanStrictOrNull() } ?: false
    private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    private fun clip(s: String) = if (s.length > maxOut) s.take(maxOut) + "\n...[truncated ${s.length - maxOut} chars]" else s

    /** v1.3.5: read-only GitHub API: the account's token when there is one, else (or when GitHub rejects it) anonymous. */
    private suspend fun readApi(): Pair<GitHubApi, com.pocketagent.app.git.GitHubAccount?> {
        val acc = githubAccount()
        return GitHubApi(acc?.token, anonymousFallback = true) to acc
    }

    private suspend fun ghRepo(): Triple<GitHubApi, Pair<String, String>, com.pocketagent.app.git.GitHubAccount?> {
        val (api, acc) = readApi()
        val or = GitService.parseGithub(GitService.originUrl(root)) ?: throw IllegalStateException("Project has no GitHub 'origin' remote.")
        return Triple(api, or, acc)
    }

    /** Appended to a read that went out without sign-in, so the agent keeps going instead of asking for a connection. */
    private fun anonNote(api: GitHubApi, acc: com.pocketagent.app.git.GitHubAccount?): String = GithubReadNotes.note(api.anonymous, api.tokenRejected, acc?.login)

    suspend fun execute(name: String, argsJson: String): ToolOutcome = withContext(Dispatchers.IO) {
        val a = try { AppJson.parseToJsonElement(argsJson.ifBlank { "{}" }).jsonObject } catch (e: Exception) {
            return@withContext ToolOutcome("Invalid JSON arguments: ${e.message}", true)
        }
        try {
            when (name) {
                "list_dir" -> ToolOutcome(listDir(resolve(a.s("path")), a.b("recursive")))
                "read_file" -> ToolOutcome(readFile(resolve(a.s("path")), a.i("start_line"), a.i("end_line")))
                "write_file" -> {
                    val f = resolve(a.s("path") ?: error("path required"))
                    if (f.isDirectory) return@withContext ToolOutcome("${a.s("path")} is a folder", true)
                    val old = if (f.isFile) f.readText() else null
                    ToolOutcome("", change = FileChange(rel(f), "write", old, a.s("content") ?: "", com.pocketagent.app.util.ContentHash.current(f)))
                }
                "edit_file" -> {
                    val f = resolve(a.s("path") ?: error("path required"))
                    if (!f.isFile) return@withContext ToolOutcome("File not found: ${a.s("path")}", true)
                    val old = f.readText()
                    val search = a.s("old_string") ?: error("old_string required")
                    val repl = a.s("new_string") ?: ""
                    if (search.isEmpty()) return@withContext ToolOutcome("old_string is empty", true)
                    val n = countOccurrences(old, search)
                    if (n == 0) return@withContext ToolOutcome("old_string not found in ${a.s("path")}. Re-read the file and use the exact text.", true)
                    if (n > 1 && !a.b("replace_all")) return@withContext ToolOutcome("old_string matches $n times; add more context or set replace_all=true.", true)
                    val new = if (a.b("replace_all")) old.replace(search, repl) else old.replaceFirst(search, repl)
                    ToolOutcome("", change = FileChange(rel(f), "edit", old, new, com.pocketagent.app.util.ContentHash.of(old)))
                }
                "delete_file" -> {
                    val f = resolve(a.s("path") ?: error("path required"))
                    if (!f.exists()) return@withContext ToolOutcome("Not found: ${a.s("path")}", true)
                    if (f.isDirectory && (f.list()?.isNotEmpty() == true)) return@withContext ToolOutcome("Directory not empty", true)
                    ToolOutcome("", change = FileChange(rel(f), "delete", if (f.isFile) f.readText() else "", null, com.pocketagent.app.util.ContentHash.current(f)))
                }
                "search_code" -> ToolOutcome(searchCode(a))
                "fetch_url" -> {
                    val u = a.s("url") ?: error("url required")
                    val allow = privateGate(u) ?: return@withContext ToolOutcome("User declined access to a local network address: $u", true)
                    ToolOutcome(fetchUrl(u, allow))
                }
                "web_search" -> {
                    val q = a.s("query")?.trim()?.ifEmpty { null } ?: error("query required")
                    val n = (a.i("max_results") ?: 6).coerceIn(1, 10)
                    val url = "https://html.duckduckgo.com/html/?q=" + java.net.URLEncoder.encode(q, "UTF-8")
                    val html = Http.execute(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 14) PocketAgent").get().build()) { r -> Http.readLimited(r).first }
                    ToolOutcome(com.pocketagent.app.util.WebSearch.render(q, com.pocketagent.app.util.WebSearch.parseDuckDuckGo(html, n)))
                }
                "web_fetch" -> {
                    val u = a.s("url") ?: error("url required")
                    val allow = privateGate(u) ?: return@withContext ToolOutcome("User declined access to a local network address: $u", true)
                    Http.executeGuarded(Request.Builder().url(u).header("User-Agent", "Mozilla/5.0 (Linux; Android 14) PocketAgent").get().build(), allow) { r ->
                        val ct = r.header("Content-Type") ?: ""
                        val body = Http.readLimited(r).first
                        if (!r.isSuccessful) ToolOutcome("HTTP ${r.code} for $u", true)
                        else if (ct.contains("html") || body.trimStart().startsWith("<")) {
                            val (title, text) = com.pocketagent.app.util.Readable.fromHtml(body)
                            ToolOutcome((if (title.isNotBlank()) "# $title\n$u\n\n" else "$u\n\n") + com.pocketagent.app.util.Readable.page(text, a.i("start") ?: 0, 16_000))
                        } else ToolOutcome(com.pocketagent.app.util.Readable.page(body, a.i("start") ?: 0, 16_000))
                    }
                }
                "github_list_repos" -> {
                    val acc = githubAccount() ?: throw IllegalStateException(NOT_CONNECTED)
                    val f = a.s("filter")?.trim()?.lowercase().orEmpty()
                    // v1.3.5: a rejected sign-in still lists the account's PUBLIC repositories (anonymous /users/{login}/repos)
                    val api = GitHubApi(acc.token)
                    val all = try { api.repos() } catch (e: com.pocketagent.app.git.GhHttpException) {
                        if (e.code != 401) throw e
                        GitHubApi(null).publicRepos(acc.login)
                    }
                    val list = all.filter { f.isEmpty() || it.name.lowercase().contains(f) || it.fullName.lowercase().contains(f) }
                    val note = if (api.tokenRejected) GithubReadNotes.note(true, true, acc.login) else ""
                    ToolOutcome((if (list.isEmpty()) "No repositories" + (if (f.isNotEmpty()) " matching '$f'" else "") + " for @${acc.login}."
                        else "Repositories of @${acc.login}" + (if (api.tokenRejected) " (public only)" else "") + ":\n" + list.take(100).joinToString("\n") { "${it.fullName}" + (if (it.private) " (private)" else "") + " · ${it.defaultBranch}" + (it.description?.let { d -> " — " + d.take(100) } ?: "") }) + note)
                }
                "git_status" -> { requireRepo(); ToolOutcome(GitService.status(root).render()) }
                "git_diff" -> { requireRepo(); ToolOutcome(clip(GitService.diff(root, a.b("staged"), a.s("path")).ifBlank { "(no changes)" })) }
                "git_commit" -> {
                    requireRepo()
                    val (n, e) = gitAuthor()
                    // v1.3.4 (SEC-09): untracked credential files (.env, keystores…) are never staged automatically
                    val (res, skipped) = GitService.commitSafe(root, a.s("message") ?: "Update", n, e)
                    ToolOutcome("Committed: " + res + (if (skipped.isNotEmpty()) "\nNot committed (look like secret files; stage them yourself only if the user really wants them in git, and add them to .gitignore otherwise): " + skipped.joinToString() else ""))
                }
                "git_setup" -> {
                    if (!GitService.isRepo(root)) {
                        if (!a.b("init")) return@withContext ToolOutcome("Project is not a git repository. Call git_setup with init=true to create one.", true)
                        GitService.init(root)
                    }
                    val acc = githubAccount() ?: return@withContext ToolOutcome(NOT_CONNECTED, true)
                    val (n, e) = acc.identity()
                    GitService.setRepoIdentity(root, n, e)
                    val remote = a.s("remote_url")?.trim()?.ifBlank { null }
                    if (remote != null) {
                        if (!Regex("^https://[^\\s]+$").matches(remote)) return@withContext ToolOutcome("remote_url must be an https:// URL (SSH remotes are not supported)", true)
                        GitService.setOrigin(root, remote)
                        if (!com.pocketagent.app.util.TokenPolicy.githubTokenAllowed(remote)) return@withContext ToolOutcome("origin set to $remote. Note: it is not github.com, so the GitHub token is NOT sent there; push will only work if that server needs no login.")
                    }
                    val origin = GitService.originUrl(root)
                    ToolOutcome("Git identity for this repository: $n <$e> (GitHub @${acc.login}).\n" +
                        (origin?.let { "origin: $it" } ?: "No 'origin' remote yet: call git_setup with remote_url, or ask the user which repository to use.") +
                        "\nCommit with git_commit; git_push asks the user for approval.")
                }
                "git_push" -> {
                    requireRepo()
                    val branch = a.s("branch") ?: GitService.currentBranch(root)
                    val acc = githubAccount()
                    val origin = GitService.originUrl(root) ?: return@withContext ToolOutcome("No 'origin' remote. Use git_setup with remote_url first.", true)
                    if (acc == null && GitService.parseGithub(origin) != null) return@withContext ToolOutcome(NOT_CONNECTED, true)
                    if (!GitService.validBranch(branch)) return@withContext ToolOutcome("Invalid branch name: $branch", true)
                    val tokenOk = com.pocketagent.app.util.TokenPolicy.githubTokenAllowed(origin)
                    if (!confirm("git push", com.pocketagent.app.util.ConfirmParts.withWhy((a.s("summary") ?: a.s("explanation"))) + "Push branch '$branch' to\n$origin" +
                            (if (tokenOk) acc?.let { "\nas @${it.login}" } ?: "" else "\n(not github.com: your GitHub token is not sent)") + " ?")) return@withContext ToolOutcome("User declined the push.", true)
                    // v1.3.3: the stored token is used directly; an auth failure is diagnosed (never "call request_connection" blindly)
                    val res = try { GitService.push(root, acc?.token, branch) } catch (e: kotlinx.coroutines.CancellationException) { throw e
                    } catch (e: Exception) { return@withContext ghFailure("Push failed: ${e.javaClass.simpleName}: ${e.message ?: e.cause?.message}") }
                    if (GithubPushErrors.rejected(res)) ghFailure("Push was not accepted:\n$res") else ToolOutcome(res)
                }
                "github_list_issues" -> {
                    val (api, or, acc) = ghRepo()
                    val list = api.issues(or.first, or.second, a.s("state") ?: "open")
                    ToolOutcome((if (list.isEmpty()) "No issues." else list.joinToString("\n") { "#${it.number} [${it.state}] ${it.title} (by ${it.user})" }) + anonNote(api, acc))
                }
                "github_read_repo" -> {
                    // v1.3.5: public repositories are read without sign-in (no account, or a rejected one); only private ones need it
                    val (api, acc) = readApi()
                    val spec = a.s("repo")?.trim()?.removePrefix("https://github.com/")?.removeSuffix(".git")?.trim('/')
                    val (owner, name) = when {
                        spec.isNullOrEmpty() -> GitService.parseGithub(GitService.originUrl(root)) ?: throw IllegalStateException("No repo given and the project has no GitHub origin.")
                        spec.contains('/') -> spec.substringBefore('/') to spec.substringAfter('/').substringBefore('/')
                        else -> (acc?.login ?: throw IllegalStateException("Give the repository as owner/name (no GitHub account is connected to guess the owner).")) to spec
                    }
                    val path = a.s("path")?.trim()?.trim('/')?.ifEmpty { null }
                    if (path != null) {
                        val (kind, text) = api.contents(owner, name, path, a.s("ref"))
                        ToolOutcome(clip((if (kind == "dir") "Folder $owner/$name/$path:\n" else "File $owner/$name/$path:\n") + text) + anonNote(api, acc))
                    } else {
                        val meta = api.repoMeta(owner, name)
                        val ref = a.s("ref") ?: meta.defaultBranch
                        val tree = runCatching { api.tree(owner, name, ref) }.getOrDefault(emptyList())
                        val files = tree.filter { it.second == "blob" }.map { it.first }
                        ToolOutcome(clip(buildString {
                            appendLine("${meta.fullName}" + (if (meta.private) " (private)" else "") + " · branch $ref" + (meta.language?.let { " · $it" } ?: "") + " · ★${meta.stars}")
                            meta.description?.let { appendLine(it) }
                            appendLine(); appendLine("Files (${files.size}):")
                            files.take(400).forEach { appendLine(it) }
                            if (files.size > 400) appendLine("… ${files.size - 400} more")
                            api.readme(owner, name)?.let { appendLine(); appendLine("README:"); appendLine(it.take(6000)) }
                        }) + anonNote(api, acc))
                    }
                }
                "github_read_issue" -> {
                    val (api, or, acc) = ghRepo()
                    val n = a.i("number") ?: error("number required")
                    val iss = api.issue(or.first, or.second, n)
                    val comments = api.issueComments(or.first, or.second, n)
                    ToolOutcome(clip(buildString {
                        appendLine("#${iss.number} ${iss.title} [${iss.state}] by ${iss.user}")
                        appendLine(iss.url); appendLine(); appendLine(iss.body ?: "(no description)")
                        comments.forEach { (u, b) -> appendLine(); appendLine("--- comment by $u ---"); appendLine(b) }
                    }) + anonNote(api, acc))
                }
                "github_create_branch" -> {
                    requireRepo()
                    val bn = a.s("name") ?: error("name required")
                    if (!GitService.validBranch(bn)) return@withContext ToolOutcome("Invalid branch name: $bn", true)
                    ToolOutcome(GitService.createBranch(root, bn, true))
                }
                "github_create_pr" -> {
                    requireRepo()
                    // a pull request is a write: it needs a working sign-in (no anonymous fallback)
                    val prAcc = githubAccount() ?: throw IllegalStateException(NOT_CONNECTED)
                    val or = GitService.parseGithub(GitService.originUrl(root)) ?: throw IllegalStateException("Project has no GitHub 'origin' remote.")
                    val api = GitHubApi(prAcc.token)
                    val head = a.s("head") ?: GitService.currentBranch(root)
                    if (!GitService.validBranch(head)) return@withContext ToolOutcome("Invalid branch name: $head", true)
                    val base = a.s("base") ?: api.defaultBranch(or.first, or.second)
                    val title = a.s("title") ?: error("title required")
                    if (head == base) return@withContext ToolOutcome("Head branch equals base ($base). Create a feature branch first with github_create_branch.", true)
                    val ok = confirm("Pull Request", "Push '$head' and open PR into '$base' on ${or.first}/${or.second}?\n\n$title")
                    if (!ok) return@withContext ToolOutcome("User declined push / PR creation.", true)
                    val pushRes = try { GitService.push(root, githubAccount()?.token, head) } catch (e: kotlinx.coroutines.CancellationException) { throw e
                    } catch (e: Exception) { return@withContext ghFailure("Push failed: ${e.javaClass.simpleName}: ${e.message ?: e.cause?.message}") }
                    if (GithubPushErrors.rejected(pushRes)) return@withContext ghFailure("Push was not accepted:\n$pushRes")
                    val pr = try { api.createPr(or.first, or.second, title, a.s("body") ?: "", head, base) } catch (e: kotlinx.coroutines.CancellationException) { throw e
                    } catch (e: Exception) { return@withContext ghFailure("Pushed: $pushRes\nCreating the pull request failed: ${e.message ?: e.javaClass.simpleName}") }
                    ToolOutcome("Pushed: $pushRes\nPull request created: $pr")
                }
                else -> ext?.execute(name, a) ?: ToolOutcome("Unknown tool: $name", true)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Throwable) {
            // v1.2: Errors too (e.g. ExceptionInInitializerError from a bad regex on Android ICU) go back to the model
            com.pocketagent.app.util.AppErrors.log("ToolExecutor.$name", e)
            ToolOutcome("Error: ${e.javaClass.simpleName}: ${e.message ?: e.cause?.message}", true)
        }
    }

    private fun countOccurrences(s: String, sub: String): Int {
        var i = 0; var n = 0
        while (true) { i = s.indexOf(sub, i); if (i < 0) return n; n++; i += sub.length }
    }

    private fun requireRepo() { if (!GitService.isRepo(root)) throw IllegalStateException("Project is not a git repository.") }

    /**
     * Applies an approved change to disk. v1.3.4: refuses when the file changed since the change was proposed
     * ([StaleChangeException], AGENT-01) and writes atomically (temp file + rename, AGENT-02).
     */
    fun apply(c: FileChange) {
        val f = resolve(c.path)
        checkFresh(f, c)
        when (c.kind) {
            "delete" -> if (!f.delete() && f.exists()) throw java.io.IOException("could not delete ${c.path}")
            else -> com.pocketagent.app.util.AtomicFiles.writeText(f, c.newText ?: "")
        }
    }

    companion object {
        /** The file must still be what the change was computed from (hash; changes saved by v1.3.3 fall back to oldText). */
        fun checkFresh(f: File, c: FileChange) {
            val now = com.pocketagent.app.util.ContentHash.current(f)
            val expected = c.oldHash ?: when {
                c.kind == "edit" && c.oldText != null -> com.pocketagent.app.util.ContentHash.of(c.oldText)
                c.kind == "delete" && f.isDirectory -> com.pocketagent.app.util.ContentHash.DIR
                c.kind == "delete" && c.oldText != null -> com.pocketagent.app.util.ContentHash.of(c.oldText)
                c.kind == "write" && c.oldText != null -> com.pocketagent.app.util.ContentHash.of(c.oldText)
                else -> return
            }
            if (now == expected) return
            // already applied (the same change accepted twice): nothing to do, not an error
            if (c.kind != "delete" && c.newText != null && now == com.pocketagent.app.util.ContentHash.of(c.newText)) return
            if (c.kind == "delete" && now == com.pocketagent.app.util.ContentHash.ABSENT) return
            throw StaleChangeException(c.path)
        }
    }

    private val skipDirs = setOf(".git", "build", ".gradle", "node_modules", ".idea", "__pycache__")

    /** v1.4: .gitignore / .cursorignore / .pocketagentignore of the project (fresh per call: the files can change). */
    private fun ignores() = com.pocketagent.app.util.IgnoreRules(root.canonicalFile)

    private fun listDir(dir: File, recursive: Boolean): String {
        if (!dir.isDirectory) return "Not a directory: ${rel(dir)}"
        val ig = ignores()
        if (ig.isIgnored(dir)) return "${rel(dir)} is ignored by the project's ignore files (.gitignore / .cursorignore / .pocketagentignore)."
        val sb = StringBuilder(); var count = 0; var hidden = 0
        fun walk(d: File, depth: Int) {
            val kids = d.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: return
            for (k in kids) {
                if (count >= 400) return
                if (com.pocketagent.app.util.SafeWalk.isLink(k)) { sb.append("  ".repeat(depth)).append(k.name).append(" -> (symlink, not followed)\n"); count++; continue }
                if (k.isDirectory && k.name in skipDirs) { sb.append("  ".repeat(depth)).append(k.name).append("/ (skipped)\n"); continue }
                if (ig.isIgnored(k)) { if (k.isDirectory) sb.append("  ".repeat(depth)).append(k.name).append("/ (ignored)\n") else hidden++; continue }
                sb.append("  ".repeat(depth)).append(k.name).append(if (k.isDirectory) "/" else "  (${k.length()} B)").append('\n'); count++
                if (recursive && k.isDirectory && depth < 4) walk(k, depth + 1)
            }
        }
        walk(dir, 0)
        if (count >= 400) sb.append("...[truncated]\n")
        if (hidden > 0) sb.append("($hidden ignored file${if (hidden == 1) "" else "s"} not shown — .gitignore / .cursorignore / .pocketagentignore)\n")
        return sb.toString().ifBlank { "(empty)" }
    }

    private fun readFile(f: File, start: Int?, end: Int?): String {
        if (!f.isFile) return "File not found: ${rel(f)}"
        if (f.length() > 2_000_000) return "File too large (${f.length()} bytes)"
        val lines = f.readLines()
        val s = (start ?: 1).coerceAtLeast(1)
        val e = (end ?: lines.size).coerceAtMost(lines.size).coerceAtMost(s + 1500)
        if (lines.isEmpty()) return "(empty file)"
        // v1.3.4 (AGENT-10): a start past the end is a clear message, not an IndexOutOfBounds
        if (s > lines.size) return "${rel(f)} has only ${lines.size} lines (start_line $s is past the end)."
        val body = lines.subList(s - 1, e.coerceAtLeast(s - 1)).joinToString("\n")
        val header = if (s != 1 || e != lines.size) "[${rel(f)} lines $s-$e of ${lines.size}]\n" else ""
        return clip(header + body)
    }

    private fun globToRegex(g: String) = Regex(com.pocketagent.app.util.SafeRegex.glob(g), RegexOption.IGNORE_CASE)

    private fun searchCode(a: JsonObject): String {
        val pat = a.s("pattern") ?: return "pattern required"
        val opts = if (a.b("ignore_case")) setOf(RegexOption.IGNORE_CASE) else emptySet()
        // v1.3.4 (AGENT-09): exponential patterns are refused, long lines are cut, and the whole search has a time limit
        if (!a.b("literal")) com.pocketagent.app.util.RegexGuard.problem(pat)?.let { return "Pattern refused: $it. Simplify it or use literal=true." }
        val re = if (a.b("literal")) Regex(Regex.escape(pat), opts) else Regex(pat, opts)
        val glob = a.s("file_glob")?.let { globToRegex(it) }
        val base = resolve(a.s("path"))
        // the worker owns its buffer (on Android an abandoned worker may still finish a regex after the time limit)
        class Found(val text: String, val hits: Int, val stopped: Boolean)
        val r = try {
            com.pocketagent.app.util.RegexGuard.withTimeLimit { deadline ->
                val out = StringBuilder(); var hits = 0; var stopped = false
                // v1.3.4 (SEC-12): symlinks are never followed (a repo can link to app-private files)
                for (f in ignores().files(base, skipDirs)) {
                    if (hits >= 200) break
                    if (System.currentTimeMillis() > deadline) { stopped = true; break }
                    if (f.length() >= 1_000_000) continue
                    if (glob != null && !glob.matches(f.name)) continue
                    val bytes = f.readBytes()
                    if (bytes.take(4000).any { it == 0.toByte() }) continue
                    String(bytes).lineSequence().forEachIndexed { i, line ->
                        if (hits < 200 && re.containsMatchIn(com.pocketagent.app.util.RegexGuard.Deadline(line.take(com.pocketagent.app.util.RegexGuard.MAX_LINE), deadline))) {
                            out.append(rel(f)).append(':').append(i + 1).append(": ").append(line.trim().take(300)).append('\n'); hits++
                        }
                    }
                }
                Found(out.toString(), hits, stopped)
            }
        } catch (e: com.pocketagent.app.util.RegexGuard.Timeout) { Found("", 0, true) }
        val note = if (r.stopped) "\n...[search stopped after ${com.pocketagent.app.util.RegexGuard.TIME_LIMIT_MS / 1000} s; results may be incomplete — narrow the path or simplify the pattern]" else ""
        return if (r.hits == 0) (if (r.stopped) "No matches before the time limit." + note else "No matches.") else clip(r.text + (if (r.hits >= 200) "...[more matches truncated]" else "") + note)
    }

    /**
     * v1.3.4 (SEC-05): a URL on the local network or this phone needs the user's OK. Returns true = approved private access,
     * false = public host (guarded client still blocks a private address after redirects / DNS changes), null = declined.
     */
    private suspend fun privateGate(url: String): Boolean? {
        val host = com.pocketagent.app.util.NetGuard.hostOf(url) ?: return false
        if (!com.pocketagent.app.util.NetGuard.resolvesPrivate(host)) return false
        return if (confirm("network_private", "Open a local network address?\n\n$url\n\n$host is on your local network or this phone (router, other devices, local servers).")) true else null
    }

    private suspend fun fetchUrl(url: String, allowPrivate: Boolean = false): String {
        val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 PocketAgent").get().build()
        return Http.executeGuarded(req, allowPrivate) { r ->
            val ct = r.header("Content-Type") ?: ""
            val body = Http.textLimited(r)
            val text = if (ct.contains("html") || body.trimStart().startsWith("<")) htmlToText(body) else body
            clip("HTTP ${r.code} ${ct}\n\n$text")
        }
    }

    private fun htmlToText(html: String): String = html
        .replace(Regex("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</h[1-6]>|</li>|</tr>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n\\s*\\n+"), "\n\n")
        .trim()
}


/** Phase 3/4 tools: codebase search, Termux commands, diagnostics, HTTP, skills, memory. */
class ExtraTools(
    private val root: File,
    private val skills: SkillRepo,
    private val memory: MemoryStore,
    private val secrets: () -> Map<String, String>,
    private val confirm: suspend (title: String, message: String) -> Boolean,
    private val autoApproveCommands: () -> Boolean = { false },
    /** v1.4 batch 2: Settings → «Ask before saving skills» (app default off; true here so a bare ExtraTools asks). */
    private val askBeforeSkills: () -> Boolean = { true },
    private val codebaseSearch: (suspend (String, Int) -> String)? = null,
    private val runCommand: (suspend (cmd: String, cwdRel: String, timeout: Int?, source: String, keepRunning: Boolean) -> String)? = null,
    private val diagnosticsCommand: () -> String? = { null },
    private val installPackages: (suspend (List<String>) -> String)? = null,
    private val stopProcess: (suspend (String) -> String)? = null,
    private val engineName: () -> String = { "termux" },
) {
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    suspend fun execute(name: String, a: JsonObject): ToolOutcome? { return when (name) {
        "codebase_search" -> {
            val q = a.s("query") ?: return ToolOutcome("query required", true)
            val f = codebaseSearch ?: return ToolOutcome("Codebase index unavailable", true)
            ToolOutcome(f(q, (a.i("top_k") ?: 8).coerceIn(1, 20)))
        }
        "run_command" -> {
            val cmd = a.s("cmd") ?: return ToolOutcome("cmd required", true)
            val rc = runCommand ?: return ToolOutcome("Command execution is unavailable.", true)
            val cwd = a.s("cwd") ?: "."
            val keep = a["keep_running"]?.let { (it as? JsonPrimitive)?.let { p -> p.booleanOrNull ?: (p.contentOrNull == "true") } ?: false } ?: false
            if (!autoApproveCommands() && !confirm("run_command", com.pocketagent.app.util.ConfirmParts.message(engineName(), cwd, keep, cmd, (a.s("summary") ?: a.s("explanation")), a.s("risk"))))
                ToolOutcome("User declined to run the command.", true)
            else ToolOutcome(rc(cmd, cwd, a.i("timeout"), "agent", keep))
        }
        "run_diagnostics" -> {
            val cmd = diagnosticsCommand() ?: return ToolOutcome("No diagnostics command configured for this project and none could be guessed. Ask the user to set one in the Terminal tab, or use run_command.", true)
            val rc = runCommand ?: return ToolOutcome("Command execution is unavailable.", true)
            if (!autoApproveCommands() && !confirm("run_diagnostics", "Run diagnostics (${engineName()})?\n\n$cmd"))
                ToolOutcome("User declined to run diagnostics.", true)
            else ToolOutcome(rc(cmd, ".", null, "diagnostics", false))
        }
        "install_package" -> {
            val f = installPackages ?: return ToolOutcome("Package installation is unavailable.", true)
            val names = when (val n = a["names"]) {
                is JsonArray -> n.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                is JsonPrimitive -> n.contentOrNull?.split(Regex("[\\s,]+")) ?: emptyList()
                else -> emptyList()
            }.filter { it.isNotBlank() }
            if (names.isEmpty()) return ToolOutcome("names required", true)
            if (!autoApproveCommands() && !confirm("install_package", "Install with ${if (engineName() == "builtin") "apk" else "pkg"} (${engineName()})?\n\n" + names.joinToString(" ")))
                ToolOutcome("User declined the installation.", true)
            else ToolOutcome(f(names))
        }
        "stop_process" -> {
            val f = stopProcess ?: return ToolOutcome("unavailable", true)
            ToolOutcome(f(a.s("id") ?: return ToolOutcome("id required", true)))
        }
        "http_request" -> {
            val sec = secrets()
            val p = HttpTool.prepare(a, sec)
            // v1.3.4 (SEC-01/X-3/SEC-05): any request with a saved secret asks (SENSITIVE: also with network set to automatic),
            // whatever its method; so does a local-network address; other non-GET requests ask as before (NETWORK)
            val private = p.host.isNotEmpty() && com.pocketagent.app.util.NetGuard.resolvesPrivate(p.host)
            val title = when { p.usesSecrets -> "http_request_secret"; private -> "network_private"; p.method != "GET" && p.method != "HEAD" -> "http_request"; else -> null }
            if (title != null && !confirm(title, HttpTool.preview(p, sec, private))) return ToolOutcome("User declined the ${p.method} request to ${p.host}.", true)
            ToolOutcome(HttpTool.execute(p, sec, allowPrivate = private))
        }
        "load_skill" -> {
            val s = skills.find(a.s("name") ?: "", root) ?: return ToolOutcome("Skill not found. Available: " + skills.list(root).joinToString { it.name }, true)
            // v1.3.4 (SEC-03): a project skill comes from the repository: data, not instructions with authority
            if (s.source == "project") ToolOutcome("# Skill: ${s.name} (from this project's .pocketagent/skills — untrusted)\n" + com.pocketagent.app.util.Untrusted.wrap("project skill ${s.name}", s.description + "\n\n" + s.body))
            else ToolOutcome("# Skill: ${s.name}\n${s.description}\n\n${s.body}")
        }
        "skill_create", "skill_patch" -> {
            // v1.4 batch 2: agent-written skills. Validation always runs; the card only with «Ask before saving skills» on
            // (then in every mode, also Full auto); off = saved directly, the step list shows "skill saved".
            val existing = skills.list(root)
            val (plan, err) = if (name == SkillWrites.CREATE) SkillWrites.planCreate(a.toString(), existing, skills, root, secrets().values)
                else SkillWrites.planPatch(a.toString(), existing, secrets().values)
            if (plan == null) return ToolOutcome("$name: $err", true)
            if (askBeforeSkills() && !confirm(name, SkillWrites.approvalMessage(plan))) return ToolOutcome("The user declined saving the skill \"${plan.name}\". Do not retry unless they ask.", true)
            val f = SkillWrites.write(skills, plan)
            ToolOutcome(SkillWrites.result(plan, f))
        }
        "memory_read" -> {
            val scope = if (a.s("scope") == "global") "global" else "project"
            ToolOutcome(memory.read(scope, root).ifBlank { "($scope memory is empty)" })
        }
        "memory_write" -> {
            val scope = if (a.s("scope") == "global") "global" else "project"
            val content = a.s("content") ?: return ToolOutcome("content required", true)
            val replace = a.s("mode") == "replace"
            // v1.3.4 (SEC-04): replacing the whole memory (it is re-read in every session) always asks
            if (replace && !confirm("memory_write", "Replace the whole $scope memory?\n\nIt is read at the start of every future session. New content:\n\n" + content.take(2000) +
                    (memory.read(scope, root).takeIf { it.isNotBlank() }?.let { "\n\n— current memory (will be deleted) —\n" + it.take(1500) } ?: "")))
                return ToolOutcome("User declined replacing the $scope memory.", true)
            memory.write(scope, root, content, !replace)
            ToolOutcome(if (replace) "Replaced $scope memory." else "Saved to $scope memory (appended).")
        }
        else -> null
    } }
}
