package com.pocketagent.app

import com.pocketagent.app.agent.HttpTool
import com.pocketagent.app.util.SafeRegex
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Android ICU rejects literal braces the JVM accepts, so the JVM tests could not catch the v1.1 crash. Check every literal. */
class RegexSafetyTest {
    /** String literals of a Kotlin source: (start, end, raw content, isRaw). Manual scan (a regex overflows the stack on long files). */
    private fun literals(src: String): List<Triple<IntRange, String, Boolean>> {
        val out = ArrayList<Triple<IntRange, String, Boolean>>()
        var i = 0
        while (i < src.length) {
            when {
                src.startsWith("//", i) -> { i = src.indexOf('\n', i).let { if (it < 0) src.length else it } }
                src.startsWith("/*", i) -> { i = src.indexOf("*/", i + 2).let { if (it < 0) src.length else it + 2 } }
                src[i] == '\'' -> { i++; while (i < src.length && src[i] != '\'') { if (src[i] == '\\') i++; i++ }; i++ }
                src.startsWith("\"\"\"", i) -> { val e = src.indexOf("\"\"\"", i + 3).let { if (it < 0) src.length - 3 else it }; out += Triple(i..e + 2, src.substring(i + 3, e), true); i = e + 3 }
                src[i] == '"' -> {
                    val s0 = i; i++
                    val sb = StringBuilder()
                    while (i < src.length && src[i] != '"') {
                        if (src[i] == '\\') { sb.append(src[i]); i++ }
                        else if (src[i] == '$' && src.getOrNull(i + 1) == '{') {   // template: skip to the matching brace
                            var d = 0
                            while (i < src.length) { val c = src[i]; sb.append(c); if (c == '{') d++ else if (c == '}') { d--; if (d == 0) break }; i++ }
                        }
                        sb.append(src.getOrElse(i) { ' ' }); i++
                    }
                    out += Triple(s0..i, sb.toString(), false); i++
                }
                else -> i++
            }
        }
        return out
    }

    private fun unescapeKotlin(s: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) { 'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r'); '\\' -> sb.append('\\'); '"' -> sb.append('"'); '$' -> sb.append('$'); else -> sb.append('\\').append(n) }
                i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    @Test fun noUnescapedBracesInAnyRegexLiteral() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val problems = mutableListOf<String>()
        var checked = 0
        root.walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            val src = f.readText()
            literals(src).forEach { (range, content, isRaw) ->
                val before = src.substring(maxOf(0, range.first - 20), range.first).trimEnd()
                val after = src.substring(range.last + 1, minOf(src.length, range.last + 12))
                if (!(before.endsWith("Regex(") || before.endsWith("Pattern.compile(") || after.startsWith(".toRegex("))) return@forEach
                if ("\${" in content) return@forEach
                val raw = if (isRaw) content else unescapeKotlin(content)
                checked++
                if (SafeRegex.unescapedBraces(raw).isNotEmpty()) problems += "${f.name}:${src.substring(0, range.first).count { it == '\n' } + 1}  $raw"
            }
        }
        assertTrue("checked only $checked literals", checked > 50)
        assertTrue("Unescaped braces (crash on Android ICU):\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun checkerAndGlob() {
        assertEquals(listOf(34, 35), SafeRegex.unescapedBraces("\\{\\{\\s*secret:([A-Za-z0-9_.-]+)\\s*}}"))
        assertTrue(SafeRegex.unescapedBraces("\\{\\{\\s*secret:([A-Za-z0-9_.-]+)\\s*\\}\\}").isEmpty())
        assertTrue(SafeRegex.unescapedBraces("^#{1,6}\\s[{}]a{2}b{3,}").isEmpty())
        val g = Regex(SafeRegex.glob("*.{kt,java}"))
        assertTrue(g.matches("A.kt")); assertTrue(g.matches("B.java")); assertFalse(g.matches("C.js"))
        assertTrue(SafeRegex.unescapedBraces(SafeRegex.glob("a}{b")).isEmpty())
    }

    @Test fun secretTemplatingStillWorks() {
        val p = HttpTool.prepare(buildJsonObject { put("url", "https://x.test/?k={{ secret:KEY }}") }, mapOf("KEY" to "abc"))
        assertEquals("https://x.test/?k=abc", p.url)
    }
}
