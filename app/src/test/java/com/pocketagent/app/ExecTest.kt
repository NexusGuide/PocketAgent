package com.pocketagent.app

import com.pocketagent.app.exec.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class ExecTest {
    private fun res(name: String) = javaClass.classLoader!!.getResourceAsStream("exec/$name")!!

    /** v1.3.4 (TEST-06): tests that need a host bash are skipped (not passed) where there is none. */
    private fun bash(script: String): Process {
        org.junit.Assume.assumeTrue("needs bash on the build machine", listOf("/bin/bash", "/usr/bin/bash").any { File(it).exists() })
        return ProcessBuilder("bash", "-c", script).redirectErrorStream(true).start()
    }

    // ------------------------------------------------------------ quoting / wrapping

    @Test fun shellQuoting() {
        assertEquals("'abc'", ShellQuote.single("abc"))
        assertEquals("'it'\\''s'", ShellQuote.single("it's"))
        assertEquals("ls -la 'a b' 'x'\\''y' '\$HOME'", ShellQuote.join(listOf("ls", "-la", "a b", "x'y", "\$HOME")))
        // round-trip through a real shell
        val nasty = "a'b\"c \$(echo no) `echo no` \\ ; | & * \n new\tline سلام"
        val p = bash("printf %s " + ShellQuote.single(nasty))
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8); p.waitFor()
        assertEquals(nasty, out)
    }

    @Test fun wrapperRunsCommandAndWritesExitAndLog() {
        val dir = Files.createTempDirectory("run").toFile()
        val cwd = File(dir, "my proj 'x'").apply { mkdirs() }
        File(cwd, "f.txt").writeText("data")
        val cmd = "echo out; echo err >&2; cat f.txt; echo; printf '%s\\n' \"it's ok\"; exit 3"
        val script = CommandWrapper.wrap(cmd, dir.absolutePath, cwd.absolutePath, mapOf("FOO" to "b'ar"))
        val p = bash(script); assertTrue(p.waitFor(20, TimeUnit.SECONDS))
        assertEquals(3, CommandWrapper.parseExit(File(dir, "exit").readText()))
        val log = File(dir, "log").readText()
        assertTrue(log, log.contains("out") && log.contains("err") && log.contains("data") && log.contains("it's ok"))
        assertTrue(File(dir, "pid").readText().trim().toInt() > 0)
        // env export + quoting
        val d2 = Files.createTempDirectory("run2").toFile()
        bash(CommandWrapper.wrap("echo \"[\$FOO]\"", d2.absolutePath, cwd.absolutePath, mapOf("FOO" to "b'ar"))).waitFor(20, TimeUnit.SECONDS)
        assertEquals("[b'ar]", File(d2, "log").readText().trim())
        assertEquals(0, CommandWrapper.parseExit(File(d2, "exit").readText()))
        // bad cwd → exit 1, error in log
        val d3 = Files.createTempDirectory("run3").toFile()
        bash(CommandWrapper.wrap("echo never", d3.absolutePath, "/nonexistent/dir")).waitFor(20, TimeUnit.SECONDS)
        assertEquals(1, CommandWrapper.parseExit(File(d3, "exit").readText()))
        assertFalse(File(d3, "log").readText().contains("never"))
        assertNull(CommandWrapper.parseExit("")); assertNull(CommandWrapper.parseExit(null))
    }

    @Test fun killScriptStopsProcessGroup() {
        val dir = Files.createTempDirectory("kill").toFile()
        val p = bash(CommandWrapper.wrap("sleep 30 & sleep 30; echo done", dir.absolutePath, dir.absolutePath))
        val pidF = File(dir, "pid")
        var waited = 0; while (!pidF.exists() && waited < 50) { Thread.sleep(100); waited++ }
        assertTrue(pidF.exists())
        val k = bash(CommandWrapper.killScript(dir.absolutePath)); assertTrue(k.waitFor(20, TimeUnit.SECONDS))
        assertTrue("wrapper should end after kill", p.waitFor(10, TimeUnit.SECONDS))
        val code = CommandWrapper.parseExit(File(dir, "exit").readText())!!
        assertTrue("killed by signal → 128+n, got $code", code >= 128)
        assertFalse(File(dir, "log").readText().contains("done"))
    }

    // ------------------------------------------------------------ log tailing

    @Test fun logTailerIncrementalAndUtf8Safe() {
        val f = File.createTempFile("log", ".txt")
        val t = LogTailer(f)
        assertEquals("", t.poll())
        f.appendText("hello ")
        assertEquals("hello ", t.poll())
        assertEquals("", t.poll())
        val fa = "سلام".toByteArray(Charsets.UTF_8) // 8 bytes, 2 per letter
        f.appendBytes(fa.copyOfRange(0, 3)) // split inside a letter
        assertEquals("س", t.poll())
        f.appendBytes(fa.copyOfRange(3, fa.size) + "\n😀".toByteArray())
        assertEquals("لام\n😀", t.poll())
        // truncation (log rotated) → restart from 0
        f.writeText("new")
        assertEquals("new", t.poll())
        // chunking
        val big = File.createTempFile("big", ".txt"); big.writeText("a".repeat(10_000))
        val t2 = LogTailer(big, maxChunk = 1000)
        assertEquals(1000, t2.poll().length)
        assertEquals(9000, t2.drain().length)
        assertEquals(LogTailer.completeUtf8Prefix(byteArrayOf(0x61, 0xD8.toByte())), 1)
        assertEquals(LogTailer.completeUtf8Prefix("😀".toByteArray().copyOf(3)), 0)
        assertEquals(LogTailer.completeUtf8Prefix("😀".toByteArray()), 4)
        assertFalse(LogTailer(File("/nonexistent/x")).poll().isNotEmpty())
    }

    @Test fun tailerFollowsLiveWrapperOutput() {
        val dir = Files.createTempDirectory("live").toFile()
        val p = bash(CommandWrapper.wrap("for i in 1 2 3; do echo line\$i; sleep 0.3; done", dir.absolutePath, dir.absolutePath))
        val t = LogTailer(File(dir, "log"))
        val sb = StringBuilder(); var polls = 0; var chunks = 0
        while (!File(dir, "exit").exists() && polls < 100) { val s = t.poll(); if (s.isNotEmpty()) { chunks++; sb.append(s) }; Thread.sleep(100); polls++ }
        sb.append(t.drain()); p.waitFor()
        assertEquals("line1\nline2\nline3\n", sb.toString())
        assertTrue("output should arrive in several chunks, got $chunks", chunks >= 2)
    }

    @Test fun outputBufferKeepsTail() {
        val b = OutputBuffer(10); b.append("12345"); b.append("67890abc")
        assertEquals("4567890abc", b.toString())
    }

    // ------------------------------------------------------------ path mapping

    @Test fun pathMapping() {
        assertEquals("/storage/emulated/0/PocketAgent/projects/app", PathMapper.toTermux("/sdcard/PocketAgent/projects/app"))
        assertEquals("/storage/emulated/0/PocketAgent/projects/app", PathMapper.toTermux("/storage/emulated/0/PocketAgent/projects/./x/../app/"))
        assertEquals("/storage/emulated/0/PocketAgent", PathMapper.toTermux("/storage/self/primary/PocketAgent"))
        assertEquals("~/storage/shared/PocketAgent/projects/app", PathMapper.toTermuxDisplay("/storage/emulated/0/PocketAgent/projects/app"))
        assertNull(PathMapper.toTermux("/data/user/0/com.pocketagent.app/files/projects/app"))
        assertNull(PathMapper.toTermux("/storage/emulated/0/Android/data/com.pocketagent.app/files/projects/app"))
        assertNull(PathMapper.toTermux("/sdcardx/foo"))
        assertEquals("/storage/emulated/0/PocketAgent/projects/a", PathMapper.fromTermux("~/storage/shared/PocketAgent/projects/a"))
        assertEquals("/storage/emulated/0/x", PathMapper.fromTermux("/data/data/com.termux/files/home/storage/shared/x"))
        assertEquals("/storage/emulated/0/x", PathMapper.fromTermux("/sdcard/x"))
        assertNull(PathMapper.fromTermux("/data/data/com.termux/files/home/proj"))
        val binds = listOf("/storage/emulated/0/Android/data/com.pocketagent.app/files/projects" to "/projects", "/storage/emulated/0" to "/sdcard")
        assertEquals("/projects/app/src", PathMapper.toGuest("/storage/emulated/0/Android/data/com.pocketagent.app/files/projects/app/src", binds))
        assertEquals("/projects", PathMapper.toGuest("/storage/emulated/0/Android/data/com.pocketagent.app/files/projects", binds))
        assertEquals("/sdcard/Download", PathMapper.toGuest("/storage/emulated/0/Download", binds))
        assertNull(PathMapper.toGuest("/data/local/tmp", binds))
        assertNull(PathMapper.toGuest("/storage/emulated/00", binds))
        assertEquals("/storage/emulated/0/Download/a", PathMapper.toHost("/sdcard/Download/a", binds))
        assertEquals("/a/c", PathMapper.normalize("a//b/../c/."))
    }

    // ------------------------------------------------------------ Alpine yaml

    @Test fun alpineYamlParsing() {
        val y = res("latest-releases-aarch64.yaml").readBytes().toString(Charsets.UTF_8)
        val all = AlpineReleases.parse(y)
        assertTrue(all.size >= 5)
        assertTrue(all.first()["desc"]!!.contains("Raspberry") || all.any { it["desc"]?.contains("\n") == true })
        val r = AlpineReleases.minirootfs(y)!!
        assertEquals("alpine-minirootfs", r.flavor)
        assertEquals("aarch64", r.arch)
        assertTrue(r.file, r.file.matches(Regex("alpine-minirootfs-[0-9.]+-aarch64\\.tar\\.gz")))
        assertEquals(64, r.sha256!!.length)
        assertTrue(r.size!! in 1_000_000..20_000_000)
        assertTrue(r.version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")))
        assertEquals("armv7", AlpineReleases.minirootfs(res("latest-releases-armv7.yaml").readBytes().toString(Charsets.UTF_8))!!.arch)
        assertTrue(AlpineReleases.minirootfs(res("latest-releases-x86_64.yaml").readBytes().toString(Charsets.UTF_8))!!.file.endsWith("x86_64.tar.gz"))
        val synthetic = "---\n-\n  title: \"Mini root filesystem\"\n  flavor: alpine-minirootfs\n  file: 'alpine-minirootfs-9.9.9-x.tar.gz'\n  version: 9.9.9\n  arch: x\n  size: 12\n"
        assertEquals("alpine-minirootfs-9.9.9-x.tar.gz", AlpineReleases.minirootfs(synthetic)!!.file)
        assertNull(AlpineReleases.minirootfs("---\n-\n  flavor: alpine-netboot\n  file: a.tar.gz\n"))
        assertEquals("aarch64", AlpineReleases.archFor("arm64-v8a")); assertEquals("armv7", AlpineReleases.archFor("armeabi-v7a"))
        assertNull(AlpineReleases.archFor("mips"))
    }

    // ------------------------------------------------------------ tar extraction

    @Test fun tarExtraction() {
        for (fx in listOf("fixture-gnu.tar.gz", "fixture-pax.tar.gz")) {
            val dest = Files.createTempDirectory("tx").toFile()
            val st = res(fx).use { TarExtractor.extractTarGz(it, dest) }
            assertEquals("hello\n", File(dest, "dir/a.txt").readText())
            assertEquals("hello\n", File(dest, "dir/hard.txt").readText())
            assertTrue(Files.isSymbolicLink(File(dest, "dir/link").toPath()))
            assertEquals("hello\n", File(dest, "dir/link").readText())
            assertEquals("/bin/busybox", Files.readSymbolicLink(File(dest, "dir/abslink").toPath()).toString())
            assertTrue(File(dest, "dir/run.sh").canExecute())
            assertEquals("سلام", File(dest, "dir/fa.txt").readText())
            assertTrue(File(dest, "dir/sub/" + "x".repeat(120) + ".txt").exists())
            assertEquals(1, st.hardlinks); assertEquals(2, st.symlinks)
        }
        assertEquals("", TarExtractor.relPath("./")); assertEquals(".hidden", TarExtractor.relPath("./.hidden")); assertEquals("a/b", TarExtractor.relPath("/a/b/"))
    }

    /** Extracts the real Alpine minirootfs when it was downloaded to the build machine (skipped otherwise). */
    @Test fun realAlpineMinirootfs() {
        val f = File("/workspace/tools/alpine/mini-aarch64.tar.gz")
        org.junit.Assume.assumeTrue("Alpine fixture not on this machine", f.exists())   // v1.3.4 (TEST-02): skipped, not silently passed
        val dest = Files.createTempDirectory("alpine").toFile()
        val st = f.inputStream().use { TarExtractor.extractTarGz(it, dest) }
        assertTrue(st.files > 50 && st.symlinks > 300)
        assertTrue(File(dest, "bin/busybox").canExecute())
        assertEquals("/bin/busybox", Files.readSymbolicLink(File(dest, "bin/sh").toPath()).toString())
        assertTrue(File(dest, "etc/alpine-release").readText().trim().matches(Regex("[0-9.]+")))
        assertTrue(File(dest, "sbin/apk").exists() || File(dest, "usr/sbin/apk").exists() || Files.isSymbolicLink(File(dest, "sbin/apk").toPath()))
        dest.deleteRecursively()
    }

    // ------------------------------------------------------------ misc

    @Test fun termuxClassificationAndPackages() {
        assertEquals(TermuxCheck.Kind.MISSING, TermuxCheck.classify(false, 0, null, null))
        assertEquals(TermuxCheck.Kind.OK, TermuxCheck.classify(true, 118, "0.118.1", "org.fdroid.fdroid"))
        assertEquals(TermuxCheck.Kind.OK, TermuxCheck.classify(true, 1002, "0.119.0-beta.1", null))
        assertEquals(TermuxCheck.Kind.OUTDATED, TermuxCheck.classify(true, 75, "0.75", null))
        assertEquals(TermuxCheck.Kind.PLAY_STORE, TermuxCheck.classify(true, 1000, "googleplay.2024.01", null))
        assertEquals(TermuxCheck.Kind.PLAY_STORE, TermuxCheck.classify(true, 101, "0.101", "com.android.vending"))
        assertEquals("F-Droid", TermuxCheck.sourceLabel("org.fdroid.fdroid"))
        assertEquals("export DEBIAN_FRONTEND=noninteractive; pkg install -y -o Dpkg::Options::=--force-confnew git python", PackageCommands.termux(listOf("git", " python ")))
        assertTrue(PackageCommands.termux(listOf("git"), update = true).contains("pkg update -y"))
        assertEquals("apk update && apk add --no-progress python3 py3-pip go", PackageCommands.alpine(PackageCommands.toAlpine(listOf("python", "golang")), true))
        try { PackageCommands.termux(listOf("git; rm -rf /")); fail() } catch (_: IllegalArgumentException) {}
        val spans = Ansi.parse("\u001B[1;31mred\u001B[0m plain \u001B[92mgreen\u001B[m\r\nx")
        assertEquals("red", spans[0].text); assertEquals(1, spans[0].fg); assertTrue(spans[0].bold)
        assertEquals(" plain ", spans[1].text); assertNull(spans[1].fg)
        assertEquals(10, spans[2].fg)
        assertEquals("red plain green\nx", Ansi.strip("\u001B[1;31mred\u001B[0m plain \u001B[92mgreen\u001B[m\r\nx"))
        assertEquals("done", Ansi.strip("50%\r100%\rdone"))
    }

    @Test fun agentExecToolsWiring() = kotlinx.coroutines.runBlocking {
        val names = com.pocketagent.app.agent.ToolSpecs.forMode(com.pocketagent.app.agent.AgentMode.AGENT).map { it.name }
        assertTrue("install_package" in names && "stop_process" in names && "run_command" in names)
        val ask = com.pocketagent.app.agent.ToolSpecs.forMode(com.pocketagent.app.agent.AgentMode.ASK).map { it.name }
        assertFalse("install_package" in ask || "stop_process" in ask)
        var installed: List<String>? = null
        var ran: Pair<String, Boolean>? = null
        val tmp = Files.createTempDirectory("x").toFile()
        val ex = com.pocketagent.app.agent.ExtraTools(tmp, com.pocketagent.app.agent.SkillRepo(File(tmp, "s")), com.pocketagent.app.agent.MemoryStore(File(tmp, "m.md")),
            { emptyMap() }, { _, _ -> true }, autoApproveCommands = { true },
            runCommand = { c, _, _, _, keep -> ran = c to keep; "ok" }, installPackages = { n -> installed = n; "installed" }, stopProcess = { "stopped $it" }, engineName = { "builtin" })
        val o1 = ex.execute("install_package", kotlinx.serialization.json.Json.parseToJsonElement("""{"names":["python","git"]}""") as kotlinx.serialization.json.JsonObject)!!
        assertEquals("installed", o1.text); assertEquals(listOf("python", "git"), installed)
        ex.execute("install_package", kotlinx.serialization.json.Json.parseToJsonElement("""{"names":"nodejs-lts, rust"}""") as kotlinx.serialization.json.JsonObject)
        assertEquals(listOf("nodejs-lts", "rust"), installed)
        ex.execute("run_command", kotlinx.serialization.json.Json.parseToJsonElement("""{"cmd":"npm run dev","keep_running":true}""") as kotlinx.serialization.json.JsonObject)
        assertEquals("npm run dev" to true, ran)
        assertEquals("stopped ab12", ex.execute("stop_process", kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"ab12"}""") as kotlinx.serialization.json.JsonObject)!!.text)
        val declined = com.pocketagent.app.agent.ExtraTools(tmp, com.pocketagent.app.agent.SkillRepo(File(tmp, "s")), com.pocketagent.app.agent.MemoryStore(File(tmp, "m.md")),
            { emptyMap() }, { _, _ -> false }, installPackages = { "x" })
        assertTrue(declined.execute("install_package", kotlinx.serialization.json.Json.parseToJsonElement("""{"names":["git"]}""") as kotlinx.serialization.json.JsonObject)!!.isError)
    }
}
