# Changelog

## v1.3 (versionCode 5) — 2026-12-10
Installs over v1.2 (same package, same signing key). Database v5 (adds `chats.effort`, migration keeps every chat at Medium).

- **Effort selector** — the model picker has an "Effort" section (like claude.ai): Low / Medium (Recommended) / High / Extra / Max ("5× or more usage"), check mark on the selected one. Per chat, remembered; new chats start at the last-used effort (default Medium). A small effort chip sits next to the model chip in the composer (hidden at Medium next to the mode chip). Options are greyed out for models without effort control, and nothing extra is sent for them.
- **Per-provider mapping** — OpenAI / Groq / custom reasoning models (o-series, GPT-5, gpt-oss): `reasoning_effort` low/medium/high, Max → `xhigh` on GPT-5.2+ / codex-max. OpenRouter: `reasoning: {effort}`. Anthropic (Claude 3.7 / 4.x): extended thinking, Low off, Medium 4096, High 16000, Extra 32000, Max 64000 budget tokens (kept under the model's output cap, `max_tokens` always above the budget, no temperature); thinking blocks are kept with the turn's tool calls and sent back, and a step whose open tool turn has none runs without thinking. Gemini 2.5: `thinking_budget` (Low off / 128 on Pro, 4096, 16384, 24576, 32768); Gemini 3: `reasoning_effort`. DeepSeek: Low/Medium use the chat model, High+ the reasoner when one is configured (its `reasoning_content` goes back within the tool turn).
- **Never breaks a request** — an HTTP 400 that names the effort parameter is retried once without it (or `xhigh` → `high`), and the model is remembered so later requests send nothing.
- **Agent** — sub-agents run at their chat's effort; Extra / Max allow a few more steps (+25 % / +50 %, sub-agents 40 / 50).
- **Usage** — reasoning tokens counted as output when the API reports them only in the total (Gemini).
- Tests: new EffortTest (mapping per provider, request bodies, 400 fallback incl. mock-server round trips) and migration 4→5.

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
