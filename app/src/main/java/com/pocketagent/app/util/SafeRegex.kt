package com.pocketagent.app.util

/**
 * v1.2: Android's ICU regex engine rejects literal `{` / `}` that the JVM accepts (e.g. `\s*}}`), which crashed the app on
 * device (ExceptionInInitializerError in SecretTemplating). Helpers to build patterns safely and a strict checker used by
 * the unit tests over every Regex literal in the sources.
 */
object SafeRegex {
    /** Simple file glob (`*`, `?`, `{a,b}`) → regex with every other metacharacter escaped. */
    fun glob(g: String): String {
        val sb = StringBuilder("^")
        var depth = 0
        for (c in g.trim()) {
            when {
                c == '*' -> sb.append(".*")
                c == '?' -> sb.append('.')
                c == '{' -> { sb.append("(?:"); depth++ }
                c == '}' && depth > 0 -> { sb.append(')'); depth-- }
                c == ',' && depth > 0 -> sb.append('|')
                "\\.[]()+^$|{}".contains(c) -> sb.append('\\').append(c)
                else -> sb.append(c)
            }
        }
        repeat(depth) { sb.append(')') }
        return sb.append('$').toString()
    }

    /** Positions of `{` / `}` / `]` that are neither escaped, inside a character class, nor part of a `{n}`, `{n,}`, `{n,m}` quantifier. */
    fun unescapedBraces(p: String): List<Int> {
        val bad = ArrayList<Int>()
        var i = 0
        var inClass = false
        while (i < p.length) {
            val c = p[i]
            if (c == '\\') { i += 2; continue }
            if (inClass) { if (c == ']') inClass = false; i++; continue }
            when (c) {
                '[' -> { inClass = true; i++; if (p.getOrNull(i) == '^') i++; if (p.getOrNull(i) == ']') i++; continue }
                '{' -> {
                    val m = Regex("^\\{\\d+(,\\d*)?\\}").find(p.substring(i))
                    if (m != null) { i += m.value.length; continue }
                    bad += i
                }
                '}', ']' -> bad += i   // a lone ']' is literal on the JVM; escape it too to be safe on ICU
            }
            i++
        }
        return bad
    }
}
