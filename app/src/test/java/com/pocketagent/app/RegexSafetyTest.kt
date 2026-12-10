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
    private val lit = Regex("(?:Regex|Pattern\\.compile)\\(\\s*(\"\"\"([\\s\\S]*?)\"\"\"|\"((?:\\\\.|[^\"\\\\])*)\")")
    private val lit2 = Regex("(\"\"\"([\\s\\S]*?)\"\"\"|\"((?:\\\\.|[^\"\\\\])*)\")\\.toRegex\\(")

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
            (lit.findAll(src) + lit2.findAll(src)).forEach { m ->
                val raw = m.groups[2]?.value ?: m.groups[3]?.value?.let(::unescapeKotlin) ?: return@forEach
                if ("\${" in raw) return@forEach
                checked++
                val bad = SafeRegex.unescapedBraces(raw)
                if (bad.isNotEmpty()) problems += "${f.name}:${src.substring(0, m.range.first).count { it == '\n' } + 1}  $raw"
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
