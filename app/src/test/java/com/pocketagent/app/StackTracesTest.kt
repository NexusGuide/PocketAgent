package com.pocketagent.app

import com.pocketagent.app.ui.screens.normalizePreviewUrl
import com.pocketagent.app.util.EditorLang
import com.pocketagent.app.util.StackFrame
import com.pocketagent.app.util.StackTraces
import org.junit.Assert.*
import org.junit.Test

class StackTracesTest {
    private val root = "/storage/emulated/0/PocketAgent/demo"

    @Test fun pythonInnermostFirstAndLibrariesDropped() {
        val out = """
            Traceback (most recent call last):
              File "/storage/emulated/0/PocketAgent/demo/main.py", line 10, in <module>
                run()
              File "/data/data/com.termux/files/usr/lib/python3.12/site-packages/x/y.py", line 3, in helper
              File "/storage/emulated/0/PocketAgent/demo/app/core.py", line 42, in run
                1 / 0
            ZeroDivisionError: division by zero
        """.trimIndent()
        val f = StackTraces.parse(out, root)
        assertEquals(StackFrame("app/core.py", 42, "run"), f.first())
        assertEquals(StackFrame("main.py", 10, "<module>"), f[1])
        assertEquals(2, f.size)
    }

    @Test fun nodeFramesSkipNodeModulesAndInternals() {
        val out = """
            /home/demo/src/index.js:5
            TypeError: x is not a function
                at handler (/projects/demo/src/routes.js:17:9)
                at Layer.handle (/projects/demo/node_modules/express/lib/router/layer.js:95:5)
                at Object.<anonymous> (/projects/demo/src/index.js:5:1)
                at node:internal/main/run_main_module:28:49
        """.trimIndent()
        val f = StackTraces.parse(out, root)
        assertEquals(listOf(StackFrame("src/routes.js", 17, "handler"), StackFrame("src/index.js", 5, "Object.<anonymous>")), f)
    }

    @Test fun jvmGoRustDart() {
        val jvm = StackTraces.parse("Exception in thread \"main\" java.lang.IllegalStateException\n\tat com.demo.MainKt.main(Main.kt:12)\n\tat com.demo.MainKt.main(Main.kt)", root)
        assertEquals(StackFrame("Main.kt", 12, "com.demo.MainKt.main"), jvm.single())
        val go = StackTraces.parse("goroutine 1 [running]:\nmain.main()\n\t/projects/demo/main.go:9 +0x1d\nexit status 2", root)
        assertEquals(StackFrame("main.go", 9, null), go.single())
        val rust = StackTraces.parse("thread 'main' panicked at src/main.rs:4:5:\nboom\n  --> src/lib.rs:7:3", root)
        assertTrue(rust.contains(StackFrame("src/lib.rs", 7, null)))
        val dart = StackTraces.parse("#0      main (file:///projects/demo/bin/app.dart:3:3)\n#1      _rootRun (dart:async/zone.dart:1399:13)", root)
        assertEquals(StackFrame("bin/app.dart", 3, "main"), dart.first())
    }

    @Test fun ansiIsStrippedAndNothingFoundIsEmpty() {
        assertTrue(StackTraces.parse("all good\nexit 0", root).isEmpty())
        val f = StackTraces.parse("\u001B[31m  File \"/projects/demo/a.py\", line 2, in f\u001B[0m", root)
        assertEquals(StackFrame("a.py", 2, "f"), f.single())
    }

    @Test fun runCommandByExtension() {
        assertEquals("python3 -X faulthandler 'a b.py'", StackTraces.runCommand("a b.py"))
        assertEquals("node --enable-source-maps 'x.js'", StackTraces.runCommand("x.js"))
        assertEquals("bash -x 'it'\\''s.sh'", StackTraces.runCommand("it's.sh"))
        assertNull(StackTraces.runCommand("README.md"))
    }

    @Test fun editorLanguageScopes() {
        assertEquals("source.kotlin", EditorLang.scopeFor("KT"))
        assertEquals("source.ts", EditorLang.scopeFor(".tsx"))
        assertEquals("text.html.basic", EditorLang.scopeFor("html"))
        assertNull(EditorLang.scopeFor("bin"))
    }

    @Test fun previewAddressNormalizing() {
        assertEquals("http://localhost:3000", normalizePreviewUrl("3000"))
        assertEquals("http://localhost:5173", normalizePreviewUrl(":5173"))
        assertEquals("http://127.0.0.1:8000/x", normalizePreviewUrl("127.0.0.1:8000/x"))
        assertEquals("https://example.com", normalizePreviewUrl(" https://example.com "))
        assertEquals("file:///sdcard/a/index.html", normalizePreviewUrl("/sdcard/a/index.html"))
    }
}
