package com.pocketagent.app.util

import java.net.URLDecoder

/** Pure helpers for the agent's web tools (unit-tested). */
object WebSearch {
    data class Result(val title: String, val url: String, val snippet: String)

    private val ddgBlock = Regex("(?is)<a[^>]+class=\"[^\"]*result__a[^\"]*\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>(.*?)(?=<a[^>]+class=\"[^\"]*result__a|$)")
    private val ddgSnippet = Regex("(?is)class=\"[^\"]*result__snippet[^\"]*\"[^>]*>(.*?)</(?:a|div|td)>")

    /** Parses html.duckduckgo.com/html results. */
    fun parseDuckDuckGo(html: String, max: Int = 8): List<Result> {
        val out = ArrayList<Result>()
        for (m in ddgBlock.findAll(html)) {
            if (out.size >= max) break
            val url = unwrapDdg(decodeEntities(m.groupValues[1]))
            if (url.isBlank() || url.contains("duckduckgo.com/y.js") || url.contains("ad_provider")) continue
            val title = clean(m.groupValues[2])
            val snippet = ddgSnippet.find(m.groupValues[3])?.groupValues?.get(1)?.let { clean(it) } ?: ""
            if (title.isNotBlank()) out += Result(title, url, snippet)
        }
        return out.distinctBy { it.url }
    }

    /** DDG wraps links as //duckduckgo.com/l/?uddg=<encoded>&rut=… */
    fun unwrapDdg(href: String): String {
        val h = if (href.startsWith("//")) "https:$href" else href
        val q = h.substringAfter("uddg=", "")
        if (q.isNotEmpty()) return URLDecoder.decode(q.substringBefore('&'), "UTF-8")
        return h
    }

    /** Brave Search API JSON → results. */
    fun parseBrave(json: String, max: Int = 8): List<Result> {
        val o = runCatching { com.pocketagent.app.data.AppJson.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject }.getOrNull() ?: return emptyList()
        val arr = ((o["web"] as? kotlinx.serialization.json.JsonObject)?.get("results") as? kotlinx.serialization.json.JsonArray) ?: return emptyList()
        return arr.mapNotNull { el ->
            val r = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            fun s(k: String) = (r[k] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
            Result(clean(s("title")), s("url"), clean(s("description")))
        }.filter { it.url.isNotBlank() }.take(max)
    }

    fun render(query: String, results: List<Result>): String = if (results.isEmpty()) "No results for \"$query\"." else buildString {
        appendLine("Search results for \"$query\":")
        results.forEachIndexed { i, r -> appendLine(); appendLine("${i + 1}. ${r.title}"); appendLine("   ${r.url}"); if (r.snippet.isNotBlank()) appendLine("   ${r.snippet}") }
        appendLine(); append("Use web_fetch(url) to read a page.")
    }

    private fun clean(s: String) = decodeEntities(s.replace(Regex("<[^>]+>"), "")).replace(Regex("\\s+"), " ").trim()

    fun decodeEntities(s: String): String = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&#x27;", "'").replace("&nbsp;", " ").replace("&#x2F;", "/")
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
}

/** Readable text from HTML for web_fetch: drops scripts/nav/footer, keeps headings, list items, code and links as markdown-ish text. */
object Readable {
    fun fromHtml(html: String): Pair<String, String> {
        val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)?.let { WebSearch.decodeEntities(it).trim() } ?: ""
        var body = Regex("(?is)<(main|article)[^>]*>(.*)</\\1>").find(html)?.groupValues?.get(2) ?: html
        body = body.replace(Regex("(?is)<(script|style|noscript|svg|nav|footer|header|aside|form|iframe)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?is)<!--.*?-->"), " ")
        body = body.replace(Regex("(?is)<pre[^>]*>(.*?)</pre>")) { m -> "\n```\n" + m.groupValues[1].replace(Regex("<[^>]+>"), "") + "\n```\n" }
            .replace(Regex("(?is)<h([1-6])[^>]*>(.*?)</h\\1>")) { m -> "\n\n" + "#".repeat(m.groupValues[1].toInt()) + " " + m.groupValues[2].replace(Regex("<[^>]+>"), "").trim() + "\n" }
            .replace(Regex("(?is)<li[^>]*>"), "\n- ")
            .replace(Regex("(?is)<a[^>]+href=\"(https?://[^\"]+)\"[^>]*>(.*?)</a>")) { m -> val t = m.groupValues[2].replace(Regex("<[^>]+>"), "").trim(); if (t.isEmpty()) "" else "[$t](${m.groupValues[1]})" }
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>|</table>|</ul>|</ol>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
        val text = WebSearch.decodeEntities(body).replace(Regex("[ \\t\\x0B\\f]+"), " ").lines().joinToString("\n") { it.trim() }
            .replace(Regex("\\n{3,}"), "\n\n").trim()
        return title to text
    }

    /** Slices [text] for paging: returns the chunk and a footer telling the model how to continue. */
    fun page(text: String, start: Int, maxChars: Int): String {
        val s = start.coerceIn(0, text.length)
        val e = minOf(text.length, s + maxChars)
        val chunk = text.substring(s, e)
        return if (e < text.length) "$chunk\n\n[showing chars $s-$e of ${text.length}; call web_fetch with start=$e for more]" else chunk
    }
}

/** Detects a local dev-server URL in process output (vite, next, webpack, flask, django, http.server, rails…). */
object PortDetector {
    private val url = Regex("https?://(?:localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0|\\[::\\]|\\[::1\\])(?::(\\d{2,5}))?(/[^\\s'\"]*)?", RegexOption.IGNORE_CASE)
    private val pyHttp = Regex("Serving HTTP on [0-9.:]+ port (\\d{2,5})")
    private val listening = Regex("(?:listening|running|started|server)\\b[^\\n]{0,40}?\\bport\\s*:?\\s*(\\d{2,5})", RegexOption.IGNORE_CASE)

    fun detect(output: String): String? {
        val clean = com.pocketagent.app.exec.Ansi.strip(output)
        url.findAll(clean).lastOrNull()?.let { m ->
            val port = m.groupValues[1].ifEmpty { "80" }
            return "http://127.0.0.1:$port" + m.groupValues[2].trimEnd('.', ',', ')')
        }
        pyHttp.find(clean)?.let { return "http://127.0.0.1:${it.groupValues[1]}/" }
        listening.findAll(clean).lastOrNull()?.let { return "http://127.0.0.1:${it.groupValues[1]}/" }
        return null
    }
}

/** Structured view of a run_command tool result (CmdResult.render() + optional duration line), for the terminal card. */
object CommandOutput {
    data class Parsed(val exitCode: Int?, val error: String?, val stdout: String, val stderr: String, val durationMs: Long?, val stillRunning: Boolean, val processId: String?)

    fun parse(content: String): Parsed {
        var exit: Int? = null; var error: String? = null; var dur: Long? = null
        val so = StringBuilder(); val se = StringBuilder()
        var mode = 0 // 0 header, 1 stdout, 2 stderr
        for (line in content.lines()) {
            when {
                line == "--- stdout ---" -> { mode = 1; continue }
                line == "--- stderr ---" -> { mode = 2; continue }
                mode == 0 && line.startsWith("exit code: ") -> { exit = line.removePrefix("exit code: ").trim().toIntOrNull(); continue }
                mode == 0 && line.startsWith("ERROR: ") -> { error = line.removePrefix("ERROR: "); continue }
                line.startsWith("[duration ") && line.endsWith(" ms]") -> { dur = line.removePrefix("[duration ").removeSuffix(" ms]").trim().toLongOrNull(); continue }
                mode == 0 && line == "(no output)" -> continue
            }
            when (mode) { 1 -> so.appendLine(line); 2 -> se.appendLine(line); else -> if (line.isNotBlank()) so.appendLine(line) }
        }
        val out = so.toString().trimEnd()
        val running = Regex("\\[still running in background — process id (\\w+)").find(out)
        return Parsed(exit, error, out.replace(Regex("\\n?\\[still running in background[^\\]]*\\]"), "").trimEnd(), se.toString().trimEnd(), dur, running != null, running?.groupValues?.get(1))
    }

    fun formatDuration(ms: Long): String = when {
        ms < 1000 -> "${ms}ms"
        ms < 60_000 -> String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
        else -> "${ms / 60_000}m ${(ms % 60_000) / 1000}s"
    }
}
