package com.pocketagent.app.util

/** v1.2: file extension → TextMate scope name of the grammars bundled in assets/textmate (see languages.json). */
object EditorLang {
    private val map = mapOf(
        "java" to "source.java",
        "kt" to "source.kotlin", "kts" to "source.kotlin",
        "py" to "source.python", "pyw" to "source.python",
        "xml" to "text.xml", "svg" to "text.xml", "plist" to "text.xml",
        "html" to "text.html.basic", "htm" to "text.html.basic", "vue" to "text.html.basic",
        "js" to "source.js", "mjs" to "source.js", "cjs" to "source.js", "jsx" to "source.js",
        "ts" to "source.ts", "tsx" to "source.ts", "mts" to "source.ts", "cts" to "source.ts",
        "md" to "text.html.markdown", "markdown" to "text.html.markdown",
        "json" to "source.json", "jsonc" to "source.json",
        "sh" to "source.shell", "bash" to "source.shell", "zsh" to "source.shell",
        "go" to "source.go",
        "rs" to "source.rust",
        "c" to "source.c", "h" to "source.c", "cpp" to "source.c", "cc" to "source.c", "hpp" to "source.c",
        "css" to "source.css", "scss" to "source.css",
        "yml" to "source.yaml", "yaml" to "source.yaml",
        "ini" to "source.ini", "properties" to "source.ini", "toml" to "source.ini", "cfg" to "source.ini", "conf" to "source.ini",
    )

    /** Scope for an extension (case-insensitive, with or without the dot), or null for plain text. */
    fun scopeFor(ext: String): String? = map[ext.trim().removePrefix(".").lowercase()]
}
