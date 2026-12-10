# Changelog

## v1.2 (versionCode 4) — 2026-12-10
Installs over v1.1 (same package `com.pocketagent.app`, same signing key, cert SHA-256 `980647895cd0…bfc928a`). R8/minify off.

- **Termux tools & background runs** — terminal cards, quiet agent-run view, background resume, notifications; per-condition "Termux check" (installed, permission, allow-external-apps, bootstrap, storage, background, overlay), failure markers with their own fixes, preflight + batch package install, built-in Linux (Alpine) fallback.
- **Reliability** — crash fixes (ICU regex brackets/braces, reader IOException, Throwable in tools), network retry and offline wait, HyperOS/Xiaomi background tips.
- **Approvals** — approval card summaries, "always in this chat", GitHub tools in general chats, web tools.
- **Code editor (new)** — sora-editor with TextMate highlighting (Java, Kotlin, Python, JS/TS, HTML, CSS, JSON, XML, Markdown, shell, Go, Rust, C, YAML, INI), tabs, find/replace with regex, command palette, word wrap, Problems panel with squiggles and "Fix with agent", FIM autocomplete (DeepSeek/Codestral; chat-model fallback), Run & debug (stack trace → file:line). The previous editor stays as "Classic editor" (inline AI edit).
- **Web preview** — project tab/route that opens the project's `index.html` or a localhost dev server in a WebView.
- **Usage & cost** — Settings → Usage & cost: per-provider tokens and estimated cost, live balance for DeepSeek/OpenRouter with a low-balance warning, reset.
- **Checkpoints** — restore "Files & chat" (rewinds the conversation, puts the message back in the composer) or "Files only".
- **Sub-agents** — per-chat file locks so parallel sub-agents never overwrite each other's files.
- Tests: 127 unit tests (new: stack-trace parser, editor language map, preview address).
