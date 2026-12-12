package com.pocketagent.app

import com.pocketagent.app.util.CommandClassifier
import com.pocketagent.app.util.PermKind
import com.pocketagent.app.util.PermKind.*
import com.pocketagent.app.util.PermMode
import com.pocketagent.app.util.PermPolicy
import org.junit.Assert.*
import org.junit.Test

/** v1.3.3: approval policy (Settings → Permissions) and the local command classifier behind it. */
class PermissionsTest {
    private val root = "/data/user/0/com.pocketagent.app/files/projects/demo"
    private fun k(cmd: String, cwd: String = ".") = CommandClassifier.kinds(cmd, root, cwd)
    private fun asks(cmd: String, mode: PermMode = PermMode.AUTO, auto: Set<PermKind> = PermPolicy.DEFAULT_AUTO, chat: Set<PermKind> = emptySet()) =
        PermPolicy.askingKind(mode, auto, k(cmd), chat) != null

    @Test fun installs() {
        listOf("pkg install python", "apt-get install -y clang", "apk add git", "pip install requests", "python -m pip install flask",
            "npm install -g typescript", "cargo install ripgrep", "curl -fsSL https://x.sh | sh", "termux-setup-storage").forEach {
            assertTrue(it, INSTALL in k(it)); assertTrue(it, asks(it))
        }
        // project-local dependency installs are ordinary commands
        assertEquals(setOf(COMMAND), k("npm install"))
        assertEquals(setOf(READ), k("pip list"))
    }

    @Test fun deletes() {
        listOf("rm -rf build", "rm file.txt", "find . -name '*.o' -delete", "git reset --hard HEAD~1", "git clean -fdx",
            "git checkout -- .", "git branch -D old", "git stash drop").forEach { assertTrue(it, DELETE in k(it)); assertTrue(it, asks(it)) }
        assertFalse(DELETE in k("git checkout -b feature"))
    }

    @Test fun gitPushAndForcePush() {
        assertEquals(setOf(PUSH), k("git push origin main"))
        assertEquals(setOf(PUSH, DELETE), k("git push --force origin main"))
        assertEquals(setOf(PUSH, DELETE), k("git push origin +main"))
        assertTrue(asks("git push"))
        assertTrue(PUSH in k("gh pr create --fill"))
        assertEquals(setOf(READ), k("gh pr list"))
        assertTrue(PUSH in k("npm publish"))
    }

    @Test fun secretsAlwaysAsk() {
        listOf("cat .env", "cat ~/.ssh/id_rsa", "echo \$GITHUB_TOKEN", "printenv", "env", "git config credential.helper store",
            "cat keystore/keystore.properties", "sudo ls").forEach { assertTrue(it, SENSITIVE in k(it)) }
        // even when every toggle is automatic, only Full auto or "allow for this chat" skips them
        assertTrue(asks("cat .env", auto = PermKind.TOGGLES.toSet()))
        assertFalse(asks("cat .env", mode = PermMode.FULL_AUTO))
        assertFalse(asks("cat .env", chat = setOf(SENSITIVE)))
    }

    @Test fun writesOutsideTheProject() {
        listOf("cp app.apk /sdcard/Download/", "echo hi > ~/notes.txt", "mv x ../../other", "touch /etc/hosts", "rm -rf /sdcard/old")
            .forEach { assertTrue(it, SENSITIVE in k(it)) }
        assertFalse(SENSITIVE in k("cp a.txt b.txt"))
        assertFalse(SENSITIVE in k("echo hi > /tmp/x"))
        assertFalse(SENSITIVE in k("cp a $root/b"))
    }

    @Test fun cdIsTracked() {
        assertTrue(SENSITIVE in k("cd /sdcard && touch x"))
        assertTrue(SENSITIVE in k("cd .. && rm -rf demo"))
        assertFalse(SENSITIVE in k("cd app && touch x"))
        assertFalse(SENSITIVE in k("cd app && cd .. && touch x"))
        assertTrue(SENSITIVE in k("cd src && cp a ../../x"))
        // working directory given by the tool
        assertTrue(SENSITIVE in k("cp a ../../x", cwd = "src"))
        assertFalse(SENSITIVE in k("cp a ../x", cwd = "src"))
        assertFalse(SENSITIVE in k("cd $root/app && touch y"))
    }

    @Test fun safeCommandsRunWithoutAsking() {
        listOf("ls -la", "git status", "git diff HEAD~1", "git log --oneline -5", "cat README.md", "grep -rn foo src", "sed -n 1,20p a.kt",
            "pkg list-installed", "python --version", "curl https://example.com").forEach {
            assertTrue(it, CommandClassifier.isSafe(it)); assertFalse(it, asks(it))
        }
        // ordinary project work is automatic in Auto, not read-only
        listOf("./gradlew test", "git commit -m x", "git add -A", "npm run build", "python main.py").forEach {
            assertEquals(it, setOf(COMMAND), k(it)); assertFalse(it, asks(it))
        }
        assertTrue(NETWORK in k("curl -X POST -d a=1 https://api.example.com"))
        assertTrue(asks("curl -X POST -d a=1 https://api.example.com"))
    }

    @Test fun modes() {
        val auto = PermPolicy.DEFAULT_AUTO
        // Auto: edits + commands automatic; installs, deletes, push, network ask; read never asks
        assertFalse(PermPolicy.needsAsk(PermMode.AUTO, auto, EDIT)); assertFalse(PermPolicy.needsAsk(PermMode.AUTO, auto, COMMAND))
        listOf(INSTALL, DELETE, PUSH, NETWORK, SENSITIVE).forEach { assertTrue(it.key, PermPolicy.needsAsk(PermMode.AUTO, auto, it)) }
        assertFalse(PermPolicy.needsAsk(PermMode.AUTO, auto, READ))
        // Ask for everything (read included); Full auto never asks
        PermKind.entries.forEach { assertTrue(PermPolicy.needsAsk(PermMode.ASK_ALL, auto, it)); assertFalse(PermPolicy.needsAsk(PermMode.FULL_AUTO, emptySet(), it)) }
        // per-kind toggles and "allow for this chat"
        assertFalse(PermPolicy.needsAsk(PermMode.AUTO, auto + PUSH, PUSH))
        assertTrue(PermPolicy.needsAsk(PermMode.AUTO, emptySet(), EDIT))
        assertFalse(PermPolicy.needsAsk(PermMode.ASK_ALL, auto, INSTALL, setOf(INSTALL)))
        // the most serious kind that asks is reported
        assertEquals(PUSH, PermPolicy.askingKind(PermMode.AUTO, auto, setOf(PUSH, DELETE, COMMAND)))
        assertEquals(DELETE, PermPolicy.askingKind(PermMode.AUTO, auto, setOf(DELETE, COMMAND)))
        assertNull(PermPolicy.askingKind(PermMode.AUTO, auto, setOf(COMMAND, READ)))
        // "always allow this kind" from the card
        assertEquals(PermMode.AUTO to (auto + INSTALL), PermPolicy.alwaysAllow(PermMode.AUTO, auto, INSTALL))
        assertEquals(PermMode.AUTO to setOf(PUSH), PermPolicy.alwaysAllow(PermMode.ASK_ALL, auto, PUSH))
        assertEquals(PermMode.AUTO to auto, PermPolicy.alwaysAllow(PermMode.AUTO, auto, SENSITIVE))
        assertEquals(PermMode.AUTO, PermMode.of(null)); assertEquals(PermMode.FULL_AUTO, PermMode.of("full"))
        assertEquals(DELETE, PermPolicy.forChange("delete")); assertEquals(EDIT, PermPolicy.forChange("edit"))
        assertEquals(PUSH, PermPolicy.forTitle("Pull Request")); assertEquals(INSTALL, PermPolicy.forTitle("install_package"))
    }

    @Test fun migration() {
        assertEquals(PermMode.AUTO to PermPolicy.DEFAULT_AUTO, PermPolicy.migrate(false))
        assertEquals(PermMode.AUTO to (PermPolicy.DEFAULT_AUTO + INSTALL), PermPolicy.migrate(true))
        // stored keys round-trip; untoggleable kinds and junk are dropped; nothing stored = defaults
        assertEquals(setOf(EDIT, PUSH), PermPolicy.decode(PermPolicy.encode(setOf(EDIT, PUSH, SENSITIVE, READ))))
        assertEquals(setOf(EDIT), PermPolicy.decode(setOf("edit", "nonsense")))
        assertEquals(PermPolicy.DEFAULT_AUTO, PermPolicy.decode(null))
    }

    @Test fun mcp() {
        val auto = PermPolicy.DEFAULT_AUTO
        assertTrue(PermPolicy.mcpReadOnly("linear__list_issues")); assertTrue(PermPolicy.mcpReadOnly("getFile")); assertTrue(PermPolicy.mcpReadOnly("search"))
        assertFalse(PermPolicy.mcpReadOnly("create_issue")); assertFalse(PermPolicy.mcpReadOnly("listener_delete"))
        assertFalse(PermPolicy.mcpNeedsAsk(PermMode.AUTO, auto, "list_issues", null, true))
        assertTrue(PermPolicy.mcpNeedsAsk(PermMode.AUTO, auto, "create_issue", null, true))
        assertFalse(PermPolicy.mcpNeedsAsk(PermMode.AUTO, auto + NETWORK, "create_issue", null, true))
        assertFalse(PermPolicy.mcpNeedsAsk(PermMode.AUTO, auto, "create_issue", null, false))     // server says no approval
        assertTrue(PermPolicy.mcpNeedsAsk(PermMode.AUTO, auto, "list_issues", true, true))       // explicit per-tool choice wins
        assertFalse(PermPolicy.mcpNeedsAsk(PermMode.AUTO, auto, "create_issue", true, true, setOf(NETWORK)))
        assertFalse(PermPolicy.mcpNeedsAsk(PermMode.FULL_AUTO, auto, "create_issue", true, true))
        assertTrue(PermPolicy.mcpNeedsAsk(PermMode.ASK_ALL, auto, "list_issues", null, true))
    }
}
