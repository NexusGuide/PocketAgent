package com.pocketagent.app

import com.pocketagent.app.util.CommandSummary
import com.pocketagent.app.util.Risk
import com.pocketagent.app.util.ShellPretty
import com.pocketagent.app.util.ToolArgs
import org.junit.Assert.*
import org.junit.Test

class ApprovalTest {
    @Test fun longOneLinerBecomesLines() {
        val cmd = "git clone https://github.com/u/zirnevis.git z && cd z; echo \"a;b\" | head -n 5 || true"
        assertEquals(listOf("git clone https://github.com/u/zirnevis.git z &&", "cd z;", "echo \"a;b\" |", "head -n 5 ||", "true"), ShellPretty.lines(cmd))
    }

    @Test fun tokens() {
        val t = ShellPretty.tokens("ls -la \$HOME | grep 'x' # hi").filter { it.second != ShellPretty.Tok.TEXT || it.first.isNotBlank() }
        assertEquals(ShellPretty.Tok.COMMAND, t[0].second); assertEquals("ls", t[0].first)
        assertEquals(ShellPretty.Tok.FLAG, t[1].second)
        assertEquals(ShellPretty.Tok.VARIABLE, t[2].second)
        assertEquals(ShellPretty.Tok.OPERATOR, t[3].second)
        assertEquals(ShellPretty.Tok.COMMAND, t[4].second); assertEquals("grep", t[4].first)
        assertEquals(ShellPretty.Tok.STRING, t[5].second)
        assertEquals(ShellPretty.Tok.COMMENT, t.last().second)
    }

    @Test fun summaryArgAndPushRisk() {
        assertEquals("I'll download it.", ToolArgs.explanation("{\"cmd\":\"x\",\"summary\":\" I'll download it. \"}"))
        assertEquals("old", ToolArgs.explanation("{\"explanation\":\"old\"}"))
        assertEquals(Risk.PUSHES, Risk.parse("pushes"))
        assertEquals(setOf(Risk.PUSHES), CommandSummary.risks(CommandSummary.parts("git push origin main", false)))
    }
}
