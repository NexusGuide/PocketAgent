# Pocket Agent (پاکت ایجنت) — v1.4.0

An AI coding agent and editor for Android, modelled on Cursor. It runs on the phone, and the user brings their own API keys.

- Package: `com.pocketagent.app` · versionName `1.4.0` · versionCode `12` (installs over v0.1–v1.3.5, same signing key)
- minSdk 26 · targetSdk/compileSdk 35 · Kotlin 1.9.24 · Jetpack Compose (BOM 2024.06.00) · Material 3
- UI: Persian (`values-fa`, full RTL, the app's default language setting) and English (`values`, the fallback for every other system language since v1.3.4). Onboarding and Settings → Language offer a choice. A unit test keeps both string files in sync; new strings are added to both files with `tools/add_strings.py` (a key / Persian / English TSV).
- Signed APK: `releases/PocketAgent-v1.3.5.apk` is the latest published build (GitHub pre-release `v1.3.5`); v1.4.0 is not released yet. What's new: see `CHANGELOG.md`. Security model and build: `BUILD_NOTES.md`.

## New in v1.4 (batch 1 + batch 2)

| # | Feature | Details | Status |
|---|---|---|---|
| 1 | **To-do list (`todo_write`)** | Plan and Agent modes. The agent sends the full list each time (`items`: id, text, status pending / in_progress / done). Stored per chat in `filesDir/todos/<chatId>.json`, so it survives compaction, restarts and the process dying. The live list is part of the system prompt each step and of the compaction input. In the chat it is one compact card pinned to the top of the run that wrote it ("۳ از ۷ انجام شد" + the current item, thin progress ring and bar); tap to expand the checklist. No step row per update, so the quiet run view stays quiet. | ✅ logic / 🟡 UI on device |
| 2 | **Questions (`ask_user`)** | Plan and Agent modes (not sub-agents). `question`, `options` (2–6), `allow_free_text` (default on), `multi_select`. The run pauses and shows a card with one-tap choice chips (a single choice answers at once) and an optional text field; the answer is the tool result and the run continues. Typing in the composer while a question waits answers it. Background or hidden chats get a notification «ایجنت یک سؤال دارد» that opens the chat. Unanswered questions expire like approvals (15 min background task / 60 min chat) and the agent is told to continue on its own judgement; Stop cancels the card. After the app was closed, answering the card continues the task. Plan mode tells the model to ask clarifying questions with `ask_user`. | ✅ logic / 🟡 UI on device |
| 3 | **Steering from the composer** | While a run is active the composer stays usable: a Send button appears next to Stop as soon as there is text. The message is queued (same path as notification replies) and injected as one user message before the agent's next step; a queued message that arrives while the model writes its final answer gets one more step. Queued messages show as small bubbles «در صف — بعد از قدم فعلی می‌رسه» with × (back to the composer). Leftovers after the run: sent as the next turn; after Stop they go back to the composer. | ✅ queue / 🟡 UI on device |
| 4 | **Ignore files** | `.gitignore`, `.cursorignore` and `.pocketagentignore` (gitignore syntax incl. negation, folder patterns, anchoring, `**`, nested files; `.git/info/exclude`) are honoured by the code index / `codebase_search`, `search_code`, `list_dir` (ignored folders shown as "(ignored)", ignored files counted), @folder mentions, the composer's file lists, checkpoints (ignored files are neither saved nor touched by a restore) and project export. The fixed skip lists and the secret-file filter stay. | ✅ |
| 5 | **Plan files + «Build plan»** | The final answer of a Plan-mode run (when it is a plan: 2+ steps) is saved to `.pocketagent/plans/<slug>.md` in the project (slug from the plan's title; re-planning in the same chat updates the same file; atomic write). Under the answer a plan card shows the file with **ویرایش / Edit** (opens the editor) and **ساختش کن / Build plan**: switches the chat to Agent mode, pins the (edited) plan into the system prompt every step (survives compaction), seeds `todo_write` from the plan's steps and starts the build. Per-chat plan state in `filesDir/plans/<chatId>.json`; **Unpin** on the card. | ✅ logic / 🟡 UI on device |
| 6 | **Slash commands** | Typing `/` in the composer opens a popup: `/plan` `/agent` `/ask` (switch mode; text after the command is sent in the new mode), `/compact`, `/review` (prompt-based review of the diff vs HEAD, findings by severity), `/new` (new chat in the same project), every skill by name (`/code-review …`), and custom commands from `.cursor/commands/*.md` and `.pocketagent/commands/*.md` (body = prompt, `$ARGUMENTS` = the text after the command, optional front matter `description`; `.pocketagent` wins on the same name; built-in names are reserved). The chat shows what was typed; the expanded prompt goes to the model as hidden context. | ✅ parsing / 🟡 UI on device |
| 7 | **More @ context** | `@terminal` (latest Terminal-history command with output, ANSI stripped, head+tail trimmed; `@terminal:3` for the last 3), `@branch` (committed diff of the current branch since it left main/master, like `git diff main...HEAD`, trimmed), `@chat:<id>` (another chat's summary + last messages; picker lists the project's chats), `@rule:<name>` (rules from `.cursor/rules` / `.pocketagent/rules`; `@rule` = all manual rules). Rules: `CLAUDE.md` (root or `.claude/`) loads like AGENTS.md, `.pocketagent/rules` like `.cursor/rules`, manual rules (no description / globs / alwaysApply) only via @rule, and the nearest `AGENTS.md` / `CLAUDE.md` in sub-folders of the files being worked on is added (max 4, framed as repository content). | ✅ |
| 8 | **Agent-written skills** | Agent-mode tools `skill_create` (name, description, body, scope app/project) and `skill_patch` (exact old→new in the body, full body and/or description; built-in skills can't be changed). Validated (kebab-case name, one-line description, body ≤ 20 000 chars, no saved secret values, no duplicates) and shown on the approval card «ایجنت می‌خواد یه مهارت جدید ذخیره کنه» with the description big and the skill (or a diff) behind «نمایش جزئیات». Written atomically into the existing skill folders with `author: agent`, so they appear in Skills (chip «نوشتهٔ ایجنت») where they can be edited or deleted. Sensitive permission kind: asks unless Full auto or allowed for the chat. | ✅ |
| 9 | **Session search** | Room FTS4 table `messages_fts` (external content over `messages.content`, Room's sync triggers; DB v6, migration 5→6 rebuilds the index for existing chats). Tool `session_search` (all modes, also general chats): query → matching chats with «highlighted» snippets, this project by default or `scope=all`, never the asking chat; user text becomes safe prefix terms (no FTS syntax errors). Search box in the project's chat list (title + message text, snippet under each hit); the drawer search uses the index too. | ✅ |

## New in v1.1

### A. Execution engines (Termux first, built-in Linux fallback)
| # | Feature | Details | Status |
|---|---|---|---|
| 1 | **Termux setup wizard** | Settings → Execution (also opens automatically the first time the Terminal tab is used while Termux isn't connected). Detects Termux and classifies it (`TermuxCheck`): missing, Google Play build (installer `com.android.vending` or a `googleplay` versionName), outdated (versionCode < 118) or OK, with its source (F-Droid / GitHub). Links to F-Droid and GitHub releases. Requests `com.termux.permission.RUN_COMMAND`. Shows the one manual command with **Copy** and **Open Termux**. **Test connection** runs `echo ok` via RUN_COMMAND and retries every 3 s (up to 2 min); it also re-tests automatically when the user comes back from Termux, and once per app start after an upgrade. | 🟡 |
| 1 | Dev tools | One tap: `pkg update -y && pkg install -y …` (DEBIAN_FRONTEND=noninteractive, `--force-confnew`), user ticks git, python, nodejs-lts, openjdk-17, clang, make, cmake, rust, golang. Live output. On the built-in engine the same names map to `apk add` (python3 py3-pip, nodejs npm, openjdk17-jdk, rust cargo, go, clang build-base…). Agent tool **`install_package(names)`** (asks first unless auto-approve). | ✅ command building / 🟡 device |
| 2 | Projects reachable by Termux | Wizard step "Project folder": requests All-files access, turns on the shared folder `/sdcard/PocketAgent/projects` (new projects then go there) and offers **one-tap migrate** of existing private projects. `PathMapper` maps Android ↔ Termux paths (`/storage/emulated/0/…` ↔ `~/storage/shared/…`, handles `/sdcard`, `/storage/self/primary`; refuses `Android/data`). Project header and cards show the Termux path. | ✅ mapping / 🟡 device |
| 3 | **Live output streaming** | `CommandWrapper` runs `bash -c` with `set -m`, the user command in its own process group, output appended to `/sdcard/PocketAgent/.run/<id>/log`, pgid in `pid`, exit status written atomically to `exit`. `LogTailer` tails the log (UTF-8-safe across chunk boundaries, handles truncation) every 250 ms into the Terminal tab and the agent's tool result. Timeout and **Cancel** kill the whole process group (TERM, then KILL). **Keep running** (UI chip / `run_command keep_running=true`) returns after ~15 s with output so far; a running-processes strip has Stop; agent tool `stop_process(id)`. Without All-files access, Termux falls back to the v1.0 non-streamed PendingIntent result. | ✅ wrapper/tailer/kill (real bash) / 🟡 Termux round-trip |
| 4 | **Interactive terminal tab** | Console with ANSI colour rendering (16 colours + bold, `\r` progress lines collapsed), input line with history (↑/↓ buttons and hardware keys, Enter to run), cwd, Clear, Copy output, Keep-running chip, command history (Room), diagnostics card, engine status dot, **Open in Termux** (RUN_COMMAND foreground session in the project dir). | 🟡 |
| 5 | **Built-in Linux fallback** | proot from Termux's package repo (5.1.107.104) bundled as `jniLibs/<abi>/libproot.so` for arm64-v8a, armeabi-v7a and x86_64, with `libtalloc.so` and `libandroid-shmem.so` (NEEDED/soname patched with patchelf, RUNPATH removed) and `libproot-loader.so` / `libproot-loader32.so` (set via `PROOT_LOADER`/`PROOT_LOADER_32`). Executed from `nativeLibraryDir` (`extractNativeLibs=true`, works with targetSdk 34 W^X). First use downloads the Alpine minirootfs for the device ABI (parses `latest-releases.yaml`, verifies SHA-256), extracts with an in-app tar reader (symlinks, hardlinks, PAX/GNU long names), writes `resolv.conf`/`hosts`. Runs `proot --kill-on-exit --link2symlink -0 -r rootfs -b /dev -b /proc -b /sys -b <projects>:/projects -b <sdcard>:/sdcard -w <cwd> /usr/bin/env -i … /bin/sh -c`. Labelled slower for file-heavy work. Install / Reinstall / Test / Remove in Settings → Execution. | ✅ yaml + tar (real Alpine 3.25 rootfs) / 🟡 proot on device |
| 6 | Engine selector | Settings → Execution: **Auto** (Termux if connected, else built-in) / Termux / Built-in, with status indicator (also in the Terminal tab). | 🟡 |
| 7 | Agent & diagnostics | `run_command`, `run_diagnostics`, **Fix errors** loop and `install_package` all go through `ExecManager` and the selected engine; the system prompt describes the active engine. | ✅ tool wiring / 🟡 device |

### B. Redesign — "Nocturne" visual language (original)
- **Information architecture:** a floating pill nav at the top — **Chat · Code · Tasks** — plus an avatar button (initials from the Git name or GitHub login) that opens Settings.
  - **Chat**: general AI chat with any provider/model, not tied to a project (no tools, global memory/rules injected). Greeting, suggestion cards, recent conversations, a quick composer that starts a new chat, a conversations drawer (☰) and New chat inside the chat. Attachments and Markdown as before.
  - **Code**: projects list → project workspace (pill tabs: Agent sessions · Files · Git · Terminal, editor button, skills/memory/rules menu). The coding agent lives here.
  - **Tasks**: background agent tasks.
- **Settings hub** (from the avatar): identity header (app icon, user name, version) and grouped frosted cards: Providers & Models, Accounts & Connections, Execution · Skills, Memory, Rules, Secrets, Agent & editor · Appearance, Language, Security · Crash logs, About. Rows are icon tile + title + subtitle + chevron. Floating search pill filters rows.
- **Accounts & Connections**: segmented control **Connected / Available**; sections **AI providers** (OpenAI, Anthropic, Google Gemini, OpenRouter, DeepSeek, Groq, Custom — brand marks drawn as vector drawables), **Developer** (GitHub, MCP servers), **On this device** (Termux, Storage access, Notifications) with pill Connect/Manage buttons and a floating search pill.
- **Visual language:** dark-first ink background with a slowly drifting three-blob accent mesh (blurred with RenderEffect via `Modifier.blur` on API 31+, soft radial falloff below), frosted translucent cards with hairline borders, 24 dp card radii, full-pill buttons, sliding segmented control, press-scale animations, haptic ticks, floating icon empty states, animated screen transitions (direction-aware for RTL). Five accent palettes (Aurora, Ember, Lagoon, Orchid, Jade), dark/light/system theme, text size 85–130 % (Settings → Appearance). Bundled fonts: **Inter** (English UI) and **Vazirmatn** (Persian UI; it also covers Latin), both SIL OFL 1.1, licences in `assets/licenses/`.
- **Chat composer:** rounded multi-line input, attach (+) menu, model chip with provider logo, mode chip (Ask/Plan/Agent, project chats only), gradient send button that morphs into Stop. User messages are gradient bubbles, assistant replies carry a ✦ mark, code blocks have a header with language, Copy (✓ feedback) and Apply, tool calls are collapsible cards with an animated chevron, and diff cards show +/− counts and pill Accept/Reject.
- **Onboarding** (3 pages, first launch only; existing installs skip it): welcome + language choice (System / فارسی / English), connect a provider (brand list), optional GitHub/Termux.
- **Security:** optional app lock (BiometricPrompt, biometric or device credential) when returning to the app.
- **New adaptive app icon:** an open "pocket" with a rising agent spark on an indigo→teal gradient, plus a monochrome layer for themed icons.

## Features (carried over from v1.0)

Status legend: ✅ verified by JVM unit tests in the sandbox · 🟡 compiled and wired up but untested (no device or emulator) · ⚪ stub or partial

### Carried over from v0.1
| Area | What's there | Status |
|---|---|---|
| Providers | OpenAI, Anthropic (native), Gemini, OpenRouter, DeepSeek, Groq, Custom OpenAI-compatible. Keys are encrypted. Models can be fetched from the provider. | ✅ parsers / 🟡 real calls |
| Chat and agent | Streaming, token counters, Stop, Ask / Plan / Agent modes, compaction | ✅ core / 🟡 UI |
| File tools, review | read/write/edit/delete/search/list, diff cards with Accept/Reject | ✅ |
| Git and GitHub | JGit clone/commit/branch/push/pull, issues, PRs, "Fix with agent" | ✅ JGit / 🟡 GitHub |

### New in v1.0, Phase 3
| # | Feature | Details | Status |
|---|---|---|---|
| 1 | **Termux integration** | `TermuxRunner` sends the `com.termux.RUN_COMMAND` intent to `RunCommandService` with `bash -c`, a workdir and background mode. A mutable `PendingIntent` goes to `TermuxResultReceiver`, which returns stdout, stderr, exit code and errors. The agent tool `run_command(cmd, cwd, timeout)` is Agent-mode only and asks for confirmation unless **Auto-approve commands** is on. | 🟡 |
| 1 | Project location for Termux | **Approach chosen:** an optional *Shared project folder*, `/sdcard/PocketAgent/projects`, behind the `MANAGE_EXTERNAL_STORAGE` "All files access" toggle (`WRITE_EXTERNAL_STORAGE` on Android ≤ 9). Termux reaches it after `termux-setup-storage`. A "Move projects" button moves them between private and shared storage. In private storage, `run_command` returns a clear error. | 🟡 |
| 1 | Termux setup screen | Settings → Integrations → Termux setup covers five steps: install from F-Droid or GitHub, copy the `allow-external-apps` command, grant the permission, turn on the shared folder, and **Test connection**. It also holds the auto-approve switch and the command timeout. | 🟡 |
| 1 | Terminal tab | The project's 4th tab. Run commands, set a cwd, and see the history (stored in Room) with expandable stdout/stderr/exit code and re-run. Entries come from the user, the agent or diagnostics. | 🟡 |
| 2 | **MCP client** | Streamable HTTP (POST, JSON or SSE response, `Mcp-Session-Id`, `MCP-Protocol-Version`, DELETE on close) and legacy HTTP+SSE (endpoint event, async responses). Runs initialize, `notifications/initialized`, `tools/list` (with pagination) and `tools/call`. Tools reach the agent as `server__tool`. Each server has an enable switch, each tool a "requires approval" switch, and auth header/value are stored encrypted. Presets: GitHub (`api.githubcopilot.com/mcp/`, pre-filled with the GitHub token), Context7, DeepWiki (HTTP and SSE), and custom URL. Tools can be tried from the UI. | ✅ JSON-RPC + mock HTTP server / 🟡 SSE transport and real servers |
| 3 | **`http_request`** | Takes method, url, headers and body. `{{secret:NAME}}` placeholders are filled from encrypted named secrets (Settings → Secrets). Secrets are masked in the output and in the confirmation dialog. Every non-GET request asks first. | ✅ |

### Phase 4
| # | Feature | Details | Status |
|---|---|---|---|
| 4 | **Skills** | Built-in (fix-github-issue, write-tests, refactor, code-review), app-wide (`filesDir/skills/*.md`) and per-project (`.pocketagent/skills/*.md`) skills, with front matter `name` and `description`. Since v1.3.4 a project skill can no longer replace a built-in or app skill of the same name (it comes from the repository, so it is shown to the model as untrusted content); app skills still override built-ins. The list goes into the system prompt and the agent loads one with `load_skill`. There is a UI to create, edit and delete them. | ✅ core / 🟡 UI |
| 5 | **Memory** | Global (`filesDir/memory.md`) and project (`.pocketagent/memory.md`) memory. Tools: `memory_read` and `memory_write` (append or replace). Memory is injected into the system prompt and can be viewed and edited in the UI. | ✅ core / 🟡 UI |
| 6 | **Multi-agent** | `spawn_subagent(task, mode)` runs a child loop with its own in-memory context on the same project. Several spawns in one turn run in parallel, capped at 3 by a semaphore. A sub-agent's mode is never more permissive than its parent's, and sub-agents cannot spawn. A sub-agent's file edits show up as diff cards in the parent chat. A progress card in the chat shows state, steps and current tool. | 🟡 |
| 7 | **Background runs** | `AgentService` is a foreground service of type `dataSync`. Its ongoing notification shows the running chats and their status, with a **Stop** action. It stops itself when idle. The app asks for `POST_NOTIFICATIONS` on Android 13+. An "awaiting approval" notification appears when the app is in the background. | 🟡 |
| 8 | **Sessions** | Multiple chats per project, with rename (list and chat menu) and delete (which also removes checkpoints). | 🟡 |

### Cursor-equivalent features (user priority A–G)
| | Feature | Details | Status |
|---|---|---|---|
| A | **Editor** | Multiple tabs (kept across navigation), **quick open** (fuzzy), **command palette**, **find/replace** (with match case and count), **undo/redo** (coalesced history of 300), **go to line**, Save all. **Inline AI edit** (Cmd+K): select code, write a prompt, the replacement streams in, then a diff card lets you Accept or Reject. **Add selection to chat** (Ctrl+L) adds a chip to the latest chat. **AI ghost-text autocomplete**: debounced 750 ms, uses its own provider/model (Settings → Editor), accept with Tab or the ⇥ button, Esc dismisses, toggle in Settings and the palette. Hardware shortcuts: Ctrl+S/Z/Y/P/F/G/K/L. | 🟡 |
| B | **Chat context** | `@file:` `@folder:` `@codebase` `@git` (diff) `@web:URL` `@docs:URL` `@selection` (v1.4: `@terminal` `@branch` `@chat:` `@rule:`), with an autocomplete popup (fuzzy file and folder matches). Mentions resolve into hidden context sent with the message. **Apply** on code blocks offers *Replace file* or *Smart apply* (an AI merge), then a diff preview, then Accept. **Checkpoints**: the project is zipped (without `.git` or build dirs; files ≤ 2 MB; project ≤ 60 MB; last 30 per chat) before every user turn, and "⏪ Restore checkpoint" appears on each user message. | ✅ parsing and checkpoints / 🟡 UI |
| B | Attachments | Images (downscaled to ≤ 1568 px JPEG) are sent in OpenAI `image_url` / Anthropic `image` format, and Gemini uses the OpenAI-compatible format. Images go out with the 3 most recent user messages that have them. Text files are inlined as context. | ✅ request shape / 🟡 picker |
| C | **Codebase index** | 40-line chunks with 8 lines of overlap. **BM25** always runs. **Embeddings** (OpenAI-compatible `/embeddings`, chosen in Settings → Codebase index) are combined 0.65 cosine + 0.35 BM25. Stored in `filesDir/index/<project>.json`. Updates are incremental on mtime/size and re-index automatically before each search. Tool: `codebase_search`. Also `@codebase` and "Reindex" in the project menu and palette. | ✅ |
| D | **Rules** | `AGENTS.md`, `CLAUDE.md` (v1.4) and `.cursorrules` always apply; nested `AGENTS.md` near the touched files and manual rules via `@rule` (v1.4). `.cursor/rules/*.mdc` supports front matter `description`, `globs` (a string or YAML list) and `alwaysApply`. Glob rules are included in full once a file they match has been touched or mentioned. The others are listed by description so the agent can request them. Global user rules live in Settings → Rules. The Rules screen creates new `.mdc`, `AGENTS.md` and `.cursorrules` files. | ✅ core / 🟡 UI |
| E | **Source control** | Changed files split into staged and unstaged, with per-file stage, unstage and discard, plus Stage all. A diff viewer shows unified or side-by-side (HEAD↔index, index↔working tree). **AI commit message** button (✨). Commit staged, or commit all when nothing is staged. A **branch switcher** covers local branches, remote branches (creates a tracking branch) and new branches. Fetch, pull and push. **History** log with per-commit diff. PR creation and issues. | ✅ JGit basics / 🟡 UI |
| F | **Background agent** | The ⏱ button in the Chats tab queues a task in a chosen mode. Up to 2 run at once in the foreground service, each finish posts a notification that opens the chat, and a Tasks screen (⏱ on Home) lists queued, running and finished tasks with Stop and Cancel. Tasks left running when the process dies are marked `stopped` on the next start. | 🟡 |
| G | **Diagnostics loop** | A per-project diagnostics command in `.pocketagent/config.json`, with a guessed default for Gradle, tsc, npm, cargo, go and python. Tool: `run_diagnostics`. The **"✨ Fix errors"** button runs it. On failure it opens an Agent chat with the errors and tells the agent to fix them and re-run `run_diagnostics` until it passes (at most 5 rounds). | 🟡 |

### Polish
| # | Item | Status |
|---|---|---|
| 9 | Markdown rendering, own parser (`util/Markdown.kt`): headings, paragraphs, bold/italic/strike/inline code, links (tappable, plus auto-links), ordered/unordered/task lists with nesting, quotes, tables (horizontal scroll), rules, fenced code with Copy and Apply. RTL-aware. | ✅ parser / 🟡 rendering |
| 10 | Editor find/replace, undo/redo, go to line (see A) | 🟡 |
| 11 | Image and file attachments for vision models (see B) | ✅ / 🟡 |
| 12 | R8 minify | ⚪ **Left OFF** (see Known limitations) |
| 13 | Crash safety: a global `UncaughtExceptionHandler` writes `filesDir/crash/crash-*.txt` (version, device, thread, stack trace; keeps 20). Settings → About → Crash logs lets the user view, share (FileProvider) and clear them. | 🟡 |

## Architecture (new and changed files)

```
app/src/main/java/com/pocketagent/app/
├── PocketAgentApp.kt          DI + crash handler + foreground tracking + resumes queued tasks
├── agent/
│   ├── AgentManager.kt        Generic loop over LoopIo (ChatIo = Room, SubIo = in-memory sub-agent); MCP routing; checkpoints;
│   │                          @-mention resolution; attachments; background queue; quick() single-shot helper; fixErrors()
│   ├── Tools.kt               Tool specs (+ codebase_search, run_command, run_diagnostics, http_request, load_skill, memory_*, spawn_subagent)
│   │                          and ExtraTools executor
│   └── Knowledge.kt           FrontMatter, SkillRepo + BuiltinSkills, MemoryStore, Rules (.cursorrules/.mdc/AGENTS.md, globs),
│                              SecretTemplating + HttpTool, Checkpoints, ProjectConfig
├── index/CodeIndex.kt, IndexManager.kt    Chunking, BM25, embeddings, incremental store
├── mcp/Mcp.kt, McpManager.kt              JSON-RPC, Streamable HTTP + SSE client, presets, agent tool routing
├── termux/Termux.kt                       TermuxRunner (+ sendBackground, openSession) + TermuxResultReceiver
├── exec/ExecCore.kt                       v1.1 pure logic: ShellQuote, CommandWrapper, LogTailer, PathMapper, AlpineReleases, TarExtractor, TermuxCheck, PackageCommands, Ansi
├── exec/Engines.kt                        v1.1 ExecManager (Termux streaming / built-in proot runs, process list) + BuiltinLinux (Alpine install)
├── service/AgentService.kt                Foreground service + notifications
├── util/Markdown.kt                       Markdown parser, Mentions parser, fuzzy matcher
├── data/Db.kt                             Room v2 (+ terminal table, chat background/taskState, message extraContext/attachments/checkpoint)
│                                          with MIGRATION_1_2 (keeps v0.1 chats)
├── ui/components/Glass.kt                 v1.1 design system: AppBackground mesh, GlassCard, SettingRow, PillButton, SegmentedPill, SearchPill, PillNav, EmptyState
├── ui/screens/MainScreens.kt, SettingsHub.kt, ExecutionScreens.kt   v1.1 Chat/Code/Tasks shell, onboarding, settings hub, accounts, appearance, security, execution wizard, terminal
└── ui/screens/ ChatScreen, EditorScreen (tabs, palette, inline edit, ghost text), SourceControl, IntegrationScreens
                (Terminal, Termux setup, MCP), KnowledgeScreens (Skills, Memory, Rules, Secrets, Crash logs, Tasks), Settings, Project
```

## Build
Any machine with JDK 17 and the Android SDK: `./gradlew testReleaseUnitTest lintRelease assembleRelease` (CI does the same in `.github/workflows/ci.yml`, unsigned). Release signing reads `keystore/keystore.properties` (template: `keystore/keystore.properties.example`) or `PA_KEYSTORE_*` environment variables. Machine-specific settings (custom aapt2, proxy) go in `~/.gradle/gradle.properties`. Instrumented tests: `./gradlew connectedDebugAndroidTest` on a device. Details: `BUILD_NOTES.md`.

## v1.1 status (honest)
- Verified in the sandbox: clean build; **27/27 JVM tests** pass (15 `CoreTest` + 12 `ExecTest`: shell quoting round-trip through real bash, the wrapper producing log/pid/exit, process-group kill, live tailing of a running wrapper, UTF-8-split tailing, path mapping, Alpine yaml for aarch64/armv7/x86_64, tar extraction of GNU/PAX fixtures and of the real Alpine 3.25 aarch64 minirootfs, Termux classification, package commands, ANSI parsing, agent tool wiring for install_package/keep_running/stop_process). APK signed with the same key (cert SHA-256 `98:06:47:…:92:8a`), aapt2 shows versionCode 3 / versionName 1.1, native code arm64-v8a, armeabi-v7a, x86_64.
- **Not verified** (no device/emulator): every Compose screen of the redesign, the Termux RUN_COMMAND round-trip and streaming on a phone, proot actually running Alpine on Android, the biometric lock, RenderEffect blur.
- Limitations: proot binaries are Termux's (built for Android 7+, bionic); some vendor kernels/seccomp setups break proot (then use Termux). Built-in Linux is slower for file-heavy work. Termux streaming needs All-files access in Pocket Agent and `termux-setup-storage` in Termux. Default (non-fa/en) system languages fall back to Persian resources. The animated mesh + blur redraws continuously while visible; low-end phones may prefer the light theme (no impact measured).
- Licences: proot (GPL-2.0) and libtalloc (LGPL-3.0) ship unmodified except ELF NEEDED/soname/RUNPATH patching; sources at https://github.com/termux/termux-packages and https://github.com/termux/proot. Inter and Vazirmatn are SIL OFL 1.1.

## Status (honest)

Verified in the sandbox:
- Clean compile. 15/15 JVM tests pass in `CoreTest`: v0.1 tests, MCP JSON-RPC build/parse (batch, SSE, errors, tool results, namespacing), the **MCP client against a local mock Streamable-HTTP server** (initialize → session id → SSE tools/list → tools/call), skills loading and override order, memory tools, http_request secret substitution, redaction and confirmation, the Markdown parser, rules/globs/.mdc and @-mentions/fuzzy matching, the codebase index (BM25, incremental, persisted, fake embeddings), checkpoint create and restore, vision request shapes for OpenAI and Anthropic, embeddings parsing, and tool specs per mode.
- The Room 1→2 migration SQL was checked against `schemas/2.json`. A migrated v1 SQLite database matches a fresh v2 database column for column.
- The APK is signed with the v0.1 key (cert SHA-256 `98:06:47:…:92:8a`). `apksigner verify` passes (v2), and `aapt2` shows versionCode 2 / versionName 1.0.

**Not verified** (no device or emulator): all Compose UI, Termux round-trips, the foreground service and notifications, the all-files-access flow, the SSE MCP transport against real servers, real provider and embeddings calls, image picking, and the background queue across process death.

## Known limitations
- **R8/minify is OFF.** The JVM tests run against un-minified classes, and there is no device in the sandbox to smoke-test a minified APK (JGit and Tink use reflection and ServiceLoader). Turning it on unverified risked a crash on start. APK is ≈11.2 MB.
- Termux: commands only run when projects are in the shared folder. Files on `/sdcard` can't be executed directly (use `sh ./gradlew`, `bash x.sh`), symlinks aren't supported there, and very large builds (Gradle/Android) may be slow or fail on the phone. Termux truncates output to about 100 KB.
- JGit on shared storage may report file-mode changes (no exec bit on sdcard). This is untested.
- The ghost-text autocomplete is a chat-completion call, not a dedicated FIM endpoint, so latency and cost depend on the chosen model. Use a fast, cheap model.
- Inline edit and smart apply use the first provider's default model, not a separate setting.
- Diagnostics run a command and feed its output back; there is no LSP and no inline squiggles.
- Sub-agents share the parent chat's approval flow. Parallel sub-agents writing the same file can conflict, because there is no locking.
- Checkpoints skip files over 2 MB and projects over 60 MB, and don't touch `.git`. Restoring doesn't rewind the chat messages.
- The codebase index stores chunk text and vectors as JSON. That's fine up to roughly 3,000 files, but large repos will index slowly.
- The MCP client supports tools only (no resources, prompts or sampling) and no OAuth flow; use a bearer token or header.
- The editor is still a `BasicTextField`: highlighting turns off above about 150 KB and files over 3 MB don't open.
