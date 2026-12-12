# BUILD_NOTES — exact toolchain that worked (sandbox: Debian 13 aarch64, 2 CPU, 7 GB RAM)

## 1. JDK
- JDK 17 aarch64 at `/workspace/tools/jdk` (pre-installed). `export JAVA_HOME=/workspace/tools/jdk`.

## 2. Network proxy (the reason `sdkmanager` failed)
The sandbox reaches the internet only through an authenticated HTTP proxy given in `$HTTPS_PROXY`
(`http://<user>:<pass>@host:port`, user contains `:` and is URL-encoded). Java's built-in proxy auth for
HTTPS CONNECT tunnels does not work with it, so `sdkmanager` failed with "IO exception while downloading manifest".
Fix: a tiny local forwarding proxy that injects the `Proxy-Authorization` header:

```bash
cd /workspace/tools/proxy && nohup setsid python3 fwd.py > fwd.log 2>&1 < /dev/null &   # listens on 127.0.0.1:3128
```
(`/workspace/tools/proxy/fwd.py` — reads `$HTTPS_PROXY`, chains CONNECT/plain requests to it.)
Gradle uses it via `systemProp.http(s).proxyHost=127.0.0.1 / proxyPort=3128` in `gradle.properties`.
`/workspace/tools/build.sh` restarts it automatically if it is not running.

## 3. Android SDK packages
```bash
yes | /workspace/tools/android-sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=/workspace/tools/android-sdk \
  --proxy=http --proxy_host=127.0.0.1 --proxy_port=3128 \
  "platforms;android-34" "build-tools;34.0.0" "platform-tools"
```
`local.properties`: `sdk.dir=/workspace/tools/android-sdk`

## 4. arm64 aapt2 (Google ships x86_64 only)
- Downloaded `android-sdk-tools-static-aarch64.zip` from
  https://github.com/lzhiyong/android-sdk-tools/releases/download/35.0.2/ → unzipped to `/workspace/tools/arm-sdk-tools`.
- `gradle.properties`: `android.aapt2FromMavenOverride=/workspace/tools/arm-sdk-tools/build-tools/aapt2`
- Also replaced the x86_64 `aapt`, `aapt2`, `aidl`, `zipalign` inside `build-tools/34.0.0/` with the arm64 ones
  (originals kept in `build-tools/34.0.0/x86_orig/`). `apksigner` is a jar and works as-is.

## 5. Gradle / plugins
- Gradle 8.7 (wrapper; distribution also unpacked at `/workspace/tools/gradle-8.7`)
- AGP 8.5.2 · Kotlin 1.9.24 · Compose compiler 1.5.14 · KSP 1.9.24-1.0.20 · kotlinx-serialization plugin 1.9.24
- `org.gradle.jvmargs=-Xmx3g`, `org.gradle.workers.max=2`, daemon off.
- Release: `isMinifyEnabled = false` (R8 not used — JGit would need many keep rules), core library desugaring on,
  `resourceConfigurations = fa, en`.
- Key libraries: Room 2.6.1, security-crypto 1.1.0-alpha06, OkHttp 4.12.0, kotlinx-serialization-json 1.6.3,
  JGit 5.13.3.202401111512-r (+ slf4j-nop), java-diff-utils 4.12, navigation-compose 2.7.7, appcompat 1.7.0.

## 6. Build commands
Builds take 1–3 min, longer than the sandbox's 120 s command limit, so they run detached:
```bash
nohup setsid /workspace/tools/build.sh assembleRelease testReleaseUnitTest >/dev/null 2>&1 </dev/null &
cat /tmp/gbuild.status   # "running" or "done <exit code>"; log in /tmp/gbuild.log
```

## 7. Signing
Release keystore generated with keytool:
```bash
keytool -genkeypair -keystore keystore/pocketagent-release.jks -storetype JKS -alias pocketagent \
  -keyalg RSA -keysize 2048 -validity 10000 -storepass '<your-password>' -keypass '<your-password>' \
  -dname "CN=Pocket Agent, OU=Dev, O=PocketAgent, L=Tehran, C=IR"
```
- File: `keystore/pocketagent-release.jks`, alias `pocketagent`
- Store password: `<your-password>` · Key password: `<your-password>`
- Read by `app/build.gradle.kts` from `keystore/keystore.properties`.
- Cert SHA-256: `98:06:47:89:5c:d0:f3:bd:b9:fc:c4:36:e9:9e:38:df:35:52:ca:8d:77:2e:bf:93:76:e5:5c:68:e3:bf:92:8a`
Keep this keystore: future updates must be signed with the same key to install over v0.1.
v1.0 (versionCode 2) is signed with the same key; `apksigner verify --print-certs` shows the identical certificate SHA-256 digest `980647895cd0f3bdb9fcc436e99e38df3552ca8d772ebf9376e55c68e3bf928a`.

## 8. Verification
```bash
BT=/workspace/tools/android-sdk/build-tools/34.0.0
$BT/aapt2 dump badging dist/PocketAgent-v1.0.apk | head        # package com.pocketagent.app, versionCode 2, versionName 1.0, minSdk 26, targetSdk 34
java -jar $BT/lib/apksigner.jar verify --verbose --print-certs dist/PocketAgent-v1.0.apk   # Verified using v2 scheme: true; cert digest as above
```

## 9. Android-specific JGit notes
- `user.home` is set to `filesDir` at startup (JGit reads `~/.gitconfig`).
- A `~/.gitconfig` with `gc.auto = 0`, `gc.autopacklimit = 0` is written on first start because JGit's GC pid-lock
  calls `java.lang.management.ManagementFactory` (absent on Android). JMX stats registration is off by default in 5.13.

## 10. v1.0 notes
- No new third-party libraries were added (Markdown renderer, MCP client, BM25/embedding index and diff side-by-side use existing deps:
  OkHttp, kotlinx-serialization, java-diff-utils `DiffRowGenerator`).
- Room schema v2 (`app/schemas/.../2.json`) with `AppDatabase.MIGRATION_1_2` (ALTER TABLE ×5 + `terminal` table). The SQL was checked against
  the exported schema with a sqlite3 script (migrated v1 DB == fresh v2 DB). `fallbackToDestructiveMigrationOnDowngrade()` only.
- Kotlin gotcha hit during the build: KDoc/comments containing `rules/*.mdc` open a *nested* block comment in Kotlin → avoid `/*` inside comments.
- Commands used: `nohup setsid /workspace/tools/build.sh testReleaseUnitTest assembleRelease &` → `cp app/build/outputs/apk/release/app-release.apk dist/PocketAgent-v1.0.apk`.
- R8 left OFF (`isMinifyEnabled = false`) — a minified APK could not be smoke-tested on a device in this sandbox (JGit/Tink reflection).
- Manifest additions: FOREGROUND_SERVICE(+_DATA_SYNC), POST_NOTIFICATIONS, com.termux.permission.RUN_COMMAND, MANAGE_EXTERNAL_STORAGE,
  READ/WRITE_EXTERNAL_STORAGE (maxSdk 32/29), `<queries>` for com.termux, `AgentService` (foregroundServiceType=dataSync),
  `TermuxResultReceiver` (not exported), MainActivity `launchMode=singleTop` (notification → chat), FileProvider `files-path` for crash-log sharing.

## 11. v1.1 notes
- versionCode 3 / versionName 1.1, same keystore (`keystore/pocketagent-release.jks`); cert SHA-256 unchanged (`980647895cd0…928a`).
- New dependency: `androidx.biometric:biometric:1.1.0` (app lock). Fonts in `res/font` (Inter 4.0 static TTFs from github.com/rsms/inter release zip `extras/ttf`; Vazirmatn v33.003 from github.com/rastikerdar/vazirmatn release zip `fonts/ttf`).
- **proot bundling** (built-in Linux):
  ```bash
  # Termux repo indexes: https://packages.termux.dev/apt/termux-main/dists/stable/main/binary-{aarch64,arm,x86_64}/Packages
  # downloaded proot_5.1.107.104, libtalloc_2.5.0, libandroid-shmem_0.7 .debs per arch, unpacked with dpkg-deb -x
  pip install --user patchelf      # → ~/.local/bin/patchelf 0.19.3
  cp usr/bin/proot jniLibs/<abi>/libproot.so ; cp usr/libexec/proot/loader jniLibs/<abi>/libproot-loader.so ; (loader32 → libproot-loader32.so)
  cp usr/lib/libtalloc.so.2.5.0 jniLibs/<abi>/libtalloc.so ; cp usr/lib/libandroid-shmem.so jniLibs/<abi>/
  patchelf --replace-needed libtalloc.so.2 libtalloc.so --remove-rpath jniLibs/<abi>/libproot.so
  patchelf --set-soname libtalloc.so jniLibs/<abi>/libtalloc.so
  ```
  ABI map: aarch64→arm64-v8a, arm→armeabi-v7a, x86_64→x86_64. Working copies in `/workspace/tools/proot/`.
  `app/build.gradle.kts`: `packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/*.so" } }` → manifest `extractNativeLibs=true` (binaries must exist on disk in `nativeLibraryDir`). At run time: `LD_LIBRARY_PATH=nativeLibraryDir`, `PROOT_LOADER`, `PROOT_LOADER_32`, `PROOT_TMP_DIR=cacheDir/proot-tmp`.
- Test fixtures: `app/src/test/resources/exec/` (Alpine `latest-releases-*.yaml` snapshots, small GNU/PAX tar.gz made with Python `tarfile`). `ExecTest.realAlpineMinirootfs` extracts `/workspace/tools/alpine/mini-aarch64.tar.gz` when present (skipped otherwise).
- Vector drawables (brand marks, adaptive icon) were previewed with a small converter `/workspace/tools/vd2svg.py` (VectorDrawable → SVG → PNG via cairosvg); previews: `work/pocketagent-v1.1-icon-preview.png`, `work/pocketagent-v1.1-brand-marks.png`.
- Kotlin gotcha hit: `a ?: b == "x"` parses as `(a ?: b) == "x"` (elvis binds tighter than ==) — caught by the keep_running unit test.
- Commands: `nohup setsid /workspace/tools/build.sh testReleaseUnitTest assembleRelease &` → `cp app/build/outputs/apk/release/app-release.apk dist/PocketAgent-v1.1.apk`.

## 12. v1.2 part 1 notes (UI polish)
- Room schema v3 (`app/schemas/.../3.json`): `chats.pinned INTEGER NOT NULL DEFAULT 0`, `AppDatabase.MIGRATION_2_3` (SQL in `MIGRATION_2_3_SQL`).
  `MigrationTest` (testImplementation `org.xerial:sqlite-jdbc:3.45.3.0`) builds a v2 DB from `2.json`, runs the migration SQL and compares
  tables/columns/defaults/FKs/indices with a fresh DB from `3.json` — no manual sqlite3 check needed any more.
- Line icons: `tools/gen_icons.py` writes `res/drawable/ic_line_*.xml` (Lucide-style geometry, ISC; stroke 1.8, tinted at use site).
- Strings still come from `tools/gen_strings.py` (Persian default + `values-en`).
- Sandbox toolchain was rebuilt from scratch for this part (no /workspace/tools): Temurin 17 aarch64, cmdline-tools + platform 34 + build-tools 34.0.0,
  arm64 aapt2 override, local proxy forwarder; the TLS-intercepting gateway CA had to be imported into the JDK `cacerts` for Gradle downloads.
  Local builds were signed with a throwaway key (not the release key).

## 13. v1.2 part 2 notes (connections & GitHub)
- Room schema v4 (`app/schemas/.../4.json`): new table `project_settings(projectName PK, githubAccount)`; `AppDatabase.MIGRATION_3_4`
  (SQL in `MIGRATION_3_4_SQL`), checked by `MigrationTest` (3→4 and the 2→4 chain).
- GitHub accounts live in `SecureStore` (`github_accounts` JSON list + `github_default`), encrypted; a v1.1 single token is migrated to
  the first account on first start. `SecureStore.githubToken` still emits the default account's token.
- OAuth Device Flow (`git/DeviceFlow.kt`) uses the public OAuth App client id `Ov23liwiKbY2JcHHYg9d` (no client secret), scope
  `repo read:user user:email workflow`. Unit-tested with MockWebServer and a fake clock (no real waiting).
- No new dependencies.

## 14. v1.2 part 3 notes (attachments, camera & voice)
- No Room schema change (still v4): attachment metadata stays in `messages.attachmentsJson`; `Attachment` gained optional
  `size`, `width`, `height` (defaults 0, so v1.0/v1.1 rows decode unchanged — covered by `AttachmentsTest`).
- New permissions: `CAMERA` and `RECORD_AUDIO` (both requested at runtime, only when the user taps Camera / mic);
  `uses-feature` camera, camera.any, microphone all `required=false`. `<queries>` adds `android.speech.RecognitionService`
  (needed for `SpeechRecognizer.isRecognitionAvailable` on Android 11+) and `IMAGE_CAPTURE`.
- Camera uses `ActivityResultContracts.TakePicture` into `cacheDir/camera/` through the existing FileProvider (`cache-path`).
- Images are EXIF-rotated and downscaled to ≤1568 px JPEG q85 on import (pure math in `util/Attachments.kt`, unit-tested).
- Voice input: platform `SpeechRecognizer` (no new library); language from Settings → App → Voice input language (auto/fa-IR/en-US).
- New line icons (camera, file_text, file_code, file_archive, file_media, stop) via `tools/gen_icons.py`. No new dependencies.

## 11. v1.2 part 4 notes
- New dependency: `androidx.work:work-runtime-ktx:2.9.1` (ResumeWorker — backup restart of interrupted agent tasks).
- No Room schema change (still v4). Resume state lives in `filesDir/active_tasks.json`, dev-tools install state in `filesDir/tool_install.json`.
- New permission `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (asked with an explanation in Settings → Background work).
- Plurals live in `res/values*/plurals.xml` (hand-written; `tools/gen_strings.py` only generates strings.xml).

## v1.3.3 notes (2026-12-11)
- versionCode 8 / 1.3.3, built from /workspace/work/pa-v12 branch v1.3/effort, tag v1.3.3 pre-release (draft PR #5 updated, not merged). 213 unit tests, lint 0 errors. Same keystore; cert SHA-256 980647895cd0…928a.
- Build: `/workspace/tools/build-v12.sh testReleaseUnitTest lintRelease assembleRelease` (detached; /tmp/gbuild.status). Kill a stale fwd.py by PID (`ps aux | grep [f]wd.py`), not `pkill -f fwd.py` (that kills the calling shell).
- Strings: add rows to /workspace/work/scratch/p56_strings.txt and run apply_strings.py (never gen_strings.py).
- Kotlin raw-string gotcha: `"""\$HOME"""` is a template in a raw string (`\` is not an escape there) → write `${'$'}HOME`.
- GitHub connection path: request_connection(github) → GithubRequests.preCheck (GithubAuthCheck: GET /user + X-OAuth-Scopes, refresh, fine-grained → GET /repos permissions.push) → card only with a reason (app_status). Any successful connect → AgentManager.onGithubConnected() completes waiting requests. Device flow polls in AgentManager.deviceFlows (app scope). Push/PR auth failures → GithubPushErrors.
- Push: `git push origin v1.3/effort` from pa-v12 with the shell's github credentials provider (no token in the URL).

## v1.3.4 notes (2026-12-11)
- versionCode 9 / 1.3.4, **compileSdk/targetSdk 35** (minSdk 26), AGP 8.5.2 with `android.suppressUnsupportedCompileSdk=35` (project gradle.properties). Built from /workspace/work/pa-v12 branch v1.3/effort; tag v1.3.4 pre-release (draft PR #5 updated, not merged). 248 unit tests, lint 0 errors (lint now `abortOnError = true`, `checkReleaseBuilds = true`). Same keystore; cert SHA-256 980647895cd0…928a. R8 still off.
- SDK: `platforms;android-35` installed with sdkmanager through the local proxy (same command as §3); build-tools stay 34.0.0 (arm64 aapt2 35.0.2 override).
- **Sandbox-only Gradle settings moved out of the repo** (BUILD-01/02): `/workspace/tools/gradle-home/gradle.properties` (GRADLE_USER_HOME used by build-v12.sh) now holds the aapt2 override, the 127.0.0.1:3128 proxy, workers/daemon settings and `pa.testProxy=127.0.0.1:3128` (unit-test proxy; `app/build.gradle.kts` sets test proxy properties only when it is present). The committed `gradle.properties` has no machine paths.
- Signing: `keystore/keystore.properties` (gitignored; template `keystore/keystore.properties.example` is committed via `keystore/*` + `!keystore/keystore.properties.example`), or env `PA_KEYSTORE_FILE/PA_KEYSTORE_PASSWORD/PA_KEY_ALIAS/PA_KEY_PASSWORD`. `storeFile` may be relative to app/ or the repo root. Without either, release builds are unsigned (CI).
- CI: `.github/workflows/ci.yml` (temurin 17, setup-android, `testReleaseUnitTest lintRelease assembleDebug assembleRelease`, no secrets). Instrumented tests in `app/src/androidTest` (compile with `compileDebugAndroidTestKotlin`; run with `connectedDebugAndroidTest` on a device — not possible here).
- Built-in Linux pinned to Alpine **3.25.0** (`AlpineReleases.PINNED`, per-arch SHA-256 from dl-cdn v3.25 .sha256 files, fail-closed). Fixture for the hash/extract test: `/workspace/tools/alpine/mini-aarch64-3.25.0.tar.gz`. To move to a newer Alpine: update version/branch/hashes/sizes in ExecCore.kt and the fixture.
- Native libs: `tools/patch-proot.sh` documents/reproduces the jniLibs; `tools/native-libs.sha256` pins them. `ndk.abiFilters` = arm64-v8a, armeabi-v7a, x86_64.
- Strings: English is now the **default** resource set (`res/values`), Persian is `res/values-fa` (I18N-01). `/workspace/work/scratch/apply_strings.py` was updated accordingly (fa column → values-fa, en column → values); `tools/gen_strings.py` header/map updated too (still never run). `HardeningTest.stringResourcesInSync` checks both files have the same keys.
- New code: `util/Hardening.kt` (SecretEncodings, Untrusted, TokenPolicy, NetGuard, RegexGuard, SafeWalk, PathSafety, AtomicFiles, ContentHash, SecretFiles, ApprovalTimeout, McpNames, ProcTree, TokenEstimate); tests in `HardeningTest.kt`.
- Gotchas hit: Java 17's regex engine memoizes simple catastrophic patterns (`(a+)+b` is fast) — the time-limit test uses a backreference (`^(a+)+\1$`). Android unit tests compile against android.jar, so `ProcessHandle` is unavailable (kill test children with `kill -9`). A `var` captured in a `runCatching` lambda can't be smart-cast (pidOf loop).
- Commands: kill stale fwd.py by PID; `nohup setsid /workspace/tools/build-v12.sh testReleaseUnitTest lintRelease assembleRelease &` (≈11 min with SDK 35; add `compileDebugAndroidTestKotlin` to compile androidTest) → `cp app/build/outputs/apk/release/app-release.apk …/dist/PocketAgent-v1.3.4.apk`.
- Still owner actions: back up `keystore/pocketagent-release.jks` + password outside the sandbox; choose a LICENSE.

## v1.3.5 notes (2026-12-12)
- versionCode 10 / 1.3.5, built from /workspace/work/pa-v12 branch v1.3/effort; tag v1.3.5 pre-release (draft PR #5 updated, not merged). Same keystore; cert SHA-256 980647895cd0…928a.
- GitHub sign-in: `GithubAuthCheck.Result.NeedsCard` carries `problem` (NO_ACCOUNT / REJECTED / EXPIRED / MISSING_SCOPE / NO_PUSH) and the account; `requestConnection` stores `app_problem`, `app_login`, `app_via` in the card's tool args (`ConnectionRequest.signInDead`). Wording depends on `GitHubAccount.via` ("device" = browser sign-in: never say "token").
- `GitHubApi(token: String?, base, anonymousFallback)`: GET 401 → retried once without Authorization (`anonymous`, `tokenRejected`); POST never. `GitService.readWithFallback` does the same for clone/fetch/pull (`isAuthFailure`).
- GitHub OAuth App limits to remember: max 10 tokens per user/app/scope (oldest revoked), OAuth App tokens never expire and have no refresh token (refresh only applies to GitHub Apps with expiring tokens).
- Kotlin/JUnit gotcha: a `@Test fun x() = runBlocking { … }` whose last expression is not Unit is rejected by JUnit ("should be void") → use `runBlocking<Unit>`.

## v1.4.0 batch 1 notes (2026-12-12)
- versionCode 11 / 1.4.0, branch `v1.4/batch1` in /workspace/work/PocketAgent (local commit only). No Room schema change; to-do lists in `filesDir/todos/<chatId>.json`.
- Sandbox setup this time: `~/.gradle/gradle.properties` (not in the repo) holds `android.aapt2FromMavenOverride=/workspace/tools/arm-sdk-tools/build-tools/aapt2`, the 127.0.0.1:3128 proxy (`systemProp.http(s).proxyHost/Port`), `org.gradle.workers.max=2`, `org.gradle.daemon=false`, `pa.testProxy=127.0.0.1:3128`. `platforms;android-35` installed with sdkmanager through the local proxy (build-tools stay 34.0.0 + arm64 aapt2). Gradle cache was cold (~5 min first build).
- Build: `nohup setsid /workspace/tools/build.sh testReleaseUnitTest lintRelease assembleRelease &` (status in /tmp/gbuild.status). APK signed with the throwaway key in `keystore/` (not the release key).
- Strings: `python3 tools/add_strings.py rows.tsv` (key<TAB>fa<TAB>en) writes both `values-fa/strings.xml` and `values/strings.xml`.
- New code: `agent/Todos.kt` (TodoItem, Todos, TodoStore), `agent/AskUser.kt` (AskUser, QuestionBroker), `agent/SteerQueue.kt`, `util/IgnoreRules.kt` (own gitignore matcher; JGit's IgnoreNode not used), `ui/components/AgentCards.kt` (TodoProgressCard, AskUserCard, AskedLine, QueuedBubble, FlowRowCompat). Tests: `V14Batch1Test`.

## v1.4.0 batch 2 notes (2026-12-12)
- versionCode 12 / 1.4.0 (unreleased), branch `v1.4/batch2` from `v1.4/batch1` in /workspace/work/PocketAgent (local commit only). Same sandbox setup as batch 1 (`~/.gradle/gradle.properties`, `/workspace/tools/build.sh`, status in /tmp/gbuild.status).
- **Room schema v6** (`app/schemas/.../6.json`): `@Fts4(contentEntity = MessageEntity::class)` entity `MessageFts` → virtual table `messages_fts` + Room's 4 `room_fts_content_sync_messages_fts_*` triggers. `AppDatabase.MIGRATION_5_6_SQL` = the exact createSql + triggers from 6.json + `INSERT INTO messages_fts(messages_fts) VALUES('rebuild')`. `MigrationTest.create()` now also runs an entity's `contentSyncTriggers`, and `describe()` compares triggers (sqlite-jdbc has FTS4 compiled in).
- FTS4 uses the default `simple` tokenizer (ASCII case folding; every non-ASCII byte is a token character, so Persian words incl. ZWNJ and attached Persian punctuation are single tokens — prefix queries `word*` cover the punctuation case). `SessionSearch.ftsQuery` strips all FTS syntax.
- New code: `agent/Plans.kt` (Plans, PlanStore), `agent/SlashCommands.kt`, `agent/ContextSources.kt` (ContextSources, NestedAgents), `agent/SkillWrites.kt`, `agent/SessionSearch.kt`; `GitService.branchDiff`; UI `PlanCard`, `SlashPopup` (AgentCards.kt), `SnippetText` (ProjectScreen.kt). Tests: `V14Batch2Test`, `MigrationTest` (5→6, 1→6, FTS queries).
- Gotcha hit: `RegexSafetyTest` flags an unescaped `]` after a character class (`\[[ xX]]`) → write `\[[ xX]\]`. FTS4 snippets highlight the whole token (`«proxyHost»`), not just the prefix.
- Skill writes: `Settings.askBeforeSkills` (prefs key `askBeforeSkills`, default false) → `ExtraTools(askBeforeSkills=…)` skips the card when off; `PermPolicy.askingKindFor(title, …, askBeforeSkills)` makes `skill_create` / `skill_patch` ask in every mode (also Full auto, ignoring chat/project allowances) when on. Successful steps read «مهارت «X» ذخیره شد» (`StepLabels.tool(…, done = true)`).

## v1.4.0 batch 3 notes (2026-12-12)
- versionCode 13 / 1.4.0 (unreleased), branch `v1.4/batch3` from `v1.4/batch2` in /workspace/work/PocketAgent (local commit only, not pushed). Same sandbox setup (`~/.gradle/gradle.properties`, `/workspace/tools/build.sh`, status in /tmp/gbuild.status). APK signed with the throwaway key in `keystore/` (not the release key).
- **No Room schema change** (still v6), no new dependencies (WorkManager 2.9.1 was already there). New on-disk state: `filesDir/reviews/<chatId>.json` (last 5 review sessions per chat), `filesDir/schedules.json`, `filesDir/pr_resolve.json` (all written with `AtomicFiles`).
- New code: `agent/Review.kt` (Review, ReviewStore), `agent/CustomAgents.kt`, `agent/Schedules.kt` (ScheduledTask, Schedules, ScheduleStore), `git/PullRequests.kt` (GhPull/GhCheck/GhComment, GhParse, GhErrors/GhProblem, PrComments, PrResolveStore), `service/ScheduleWorker.kt` (ScheduleWork + ScheduleWorker), `llm/LlmErrors.kt`; `GitService.workingDiff` (HEAD tree vs `FileTreeIterator` with `NotIgnoredFilter(1)`, secret files skipped) and `GitService.rangeDiff`; `GitHubApi.pulls/pull/checks/pullReviewComments/pullConversation/merge (PUT)/openPull`; UI `ui/components/ReviewCards.kt` (ReviewFindingsCard, PrPushCard, ReviewScopeDialog), `ui/screens/PullRequestScreens.kt`, `ui/screens/ScheduleScreens.kt`; routes `schedules`, `prs/{project}`, `pr/{project}/{number}`. Tests: `V14Batch3Test`.
- Review runs: `ReviewStore.active(chatId)` (unfinished, < 2 h) makes `runMain` run the chat as a review (Ask mode tools = `ToolSpecs.forReview()`, `Review.SYSTEM` appended), so a review resumed after the process died stays a review; the findings card note (`🔎review:<id>`) is inserted in a `finally`. A normal `send` closes open sessions.
- Scheduled tasks use one-time unique work per task (REPLACE) instead of PeriodicWork so daily/weekly times stay on the wall clock across DST; `AgentManager.resyncSchedules()` runs at app start. WorkRequest building is unit-tested on the JVM (`workSpec.initialDelay`, `constraints`, `input`, `tags`).
- Model-call retry: `NetRetry.run(hooks, NetRetry.MODEL_BUDGET_MS = 60 s)` in `callModel`; on budget exhaustion an `LlmException` is rethrown unchanged (network failures still become `Exhausted`). Status `retrying:<attempt>` (RunView/NotifText/ChatScreen strip the suffix). Streamed error chunks → `LlmErrors.fromStreamError` (status from `code`/`status`/error `type`).
- Strings: 126 new rows via `python3 tools/add_strings.py` (TSV kept out of the repo) + 2 hand-written plurals in `values*/plurals.xml`. Icons: `ic_line_git_pr`, `ic_line_clock` added to `tools/gen_icons.py` (re-running it leaves the other icons byte-identical).
- Gotcha hit: a `var` captured by a `repeat {}` lambda in a test can't be smart-cast from a nullable destructured value → declare its type.
