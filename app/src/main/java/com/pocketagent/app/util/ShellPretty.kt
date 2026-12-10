package com.pocketagent.app.util

/** v1.2: shows a long one-line shell script as readable lines (breaks after ; && || | outside quotes) and tokenizes it for colouring. */
object ShellPretty {
    fun lines(cmd: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder(); var q: Char? = null; var i = 0
        fun flush() { val s = cur.toString().trim(); if (s.isNotEmpty()) out += s; cur.setLength(0) }
        while (i < cmd.length) {
            val c = cmd[i]
            if (q != null) { cur.append(c); if (c == '\\' && q == '"' && i + 1 < cmd.length) { cur.append(cmd[i + 1]); i += 2; continue }; if (c == q) q = null; i++; continue }
            when {
                c == '\'' || c == '"' -> { q = c; cur.append(c) }
                c == '\\' && i + 1 < cmd.length && cmd[i + 1] == '\n' -> { cur.append(" \\"); flush(); i++ }
                c == '\n' -> flush()
                c == ';' && cmd.getOrNull(i + 1) != ';' -> { cur.append(';'); flush() }
                (c == '&' && cmd.getOrNull(i + 1) == '&') || (c == '|' && cmd.getOrNull(i + 1) == '|') -> { cur.append(c).append(c); flush(); i++ }
                c == '|' -> { cur.append('|'); flush() }
                else -> cur.append(c)
            }
            i++
        }
        flush()
        return out
    }

    enum class Tok { COMMAND, FLAG, STRING, OPERATOR, VARIABLE, COMMENT, TEXT }

    /** Splits one line into coloured tokens (whitespace kept as TEXT). */
    fun tokens(line: String): List<Pair<String, Tok>> {
        val out = ArrayList<Pair<String, Tok>>()
        var i = 0; var expectCmd = true
        while (i < line.length) {
            val c = line[i]
            when {
                c.isWhitespace() -> { val s = i; while (i < line.length && line[i].isWhitespace()) i++; out += line.substring(s, i) to Tok.TEXT; continue }
                c == '#' && (i == 0 || line[i - 1].isWhitespace()) -> { out += line.substring(i) to Tok.COMMENT; break }
                c == '\'' || c == '"' -> {
                    val s = i; i++
                    while (i < line.length && line[i] != c) { if (line[i] == '\\' && c == '"') i++; i++ }
                    i = minOf(i + 1, line.length); out += line.substring(s, i) to Tok.STRING; expectCmd = false; continue
                }
                c == '$' -> { val s = i; i++; while (i < line.length && (line[i].isLetterOrDigit() || line[i] == '_' || line[i] == '{' || line[i] == '}')) i++; out += line.substring(s, i) to Tok.VARIABLE; continue }
                c in ";&|<>" -> { val s = i; while (i < line.length && line[i] in ";&|<>") i++; out += line.substring(s, i) to Tok.OPERATOR; expectCmd = line.substring(s, i).let { it != ">" && it != ">>" && it != "<" }; continue }
                else -> {
                    val s = i; while (i < line.length && !line[i].isWhitespace() && line[i] !in ";&|<>'\"") i++
                    val w = line.substring(s, i)
                    val t = when { expectCmd && !w.contains('=') -> Tok.COMMAND; w.startsWith("-") -> Tok.FLAG; else -> Tok.TEXT }
                    if (expectCmd && !w.contains('=')) expectCmd = false
                    out += w to t; continue
                }
            }
        }
        return out
    }
}
