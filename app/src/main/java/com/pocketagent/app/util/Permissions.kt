package com.pocketagent.app.util

// v1.3.3: approval policy. The agent does routine work by itself (reading, editing files inside the project, builds, tests,
// git status/diff/commit) and only asks for the important things: installing tools, deleting, pushing to GitHub, sending
// data out, writing outside the project and anything that touches secrets. Pure logic; unit-tested in PermissionsTest.

/** How much the agent may do without asking (Settings → Permissions). */
enum class PermMode(val key: String) {
    /** Routine work runs by itself; the categories not in the auto set ask (default). */
    AUTO("auto"),
    /** The old behavior: every file change, command, install, push… asks. */
    ASK_ALL("ask"),
    /** Never ask (warning shown in Settings). */
    FULL_AUTO("full");
    companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: AUTO }
}

/**
 * What a tool call does, from harmless to serious. [toggle]: the user can switch it to automatic in Settings / on the card.
 * READ never asks (except in "Ask for everything"); SENSITIVE always asks unless Full auto or allowed for the chat.
 */
enum class PermKind(val key: String, val toggle: Boolean) {
    READ("read", false),
    EDIT("edit", true),
    COMMAND("command", true),
    NETWORK("network", true),
    INSTALL("install", true),
    DELETE("delete", true),
    PUSH("push", true),
    SENSITIVE("sensitive", false);
    companion object {
        fun of(k: String?) = entries.firstOrNull { it.key == k }
        val TOGGLES = entries.filter { it.toggle }
    }
}

object PermPolicy {
    /** Auto mode's defaults: file edits inside the project and ordinary commands run by themselves. */
    val DEFAULT_AUTO: Set<PermKind> = setOf(PermKind.EDIT, PermKind.COMMAND)

    fun encode(kinds: Set<PermKind>): Set<String> = kinds.filter { it.toggle }.map { it.key }.toSet()
    fun decode(keys: Set<String>?): Set<PermKind> = keys?.mapNotNull { PermKind.of(it) }?.filter { it.toggle }?.toSet() ?: DEFAULT_AUTO

    /** Does an action of [kind] have to ask the user? [chatAllowed]: kinds allowed for this chat («اجازه برای این چت»). */
    fun needsAsk(mode: PermMode, auto: Set<PermKind>, kind: PermKind, chatAllowed: Set<PermKind> = emptySet()): Boolean = when {
        mode == PermMode.FULL_AUTO -> false
        kind in chatAllowed -> false
        mode == PermMode.ASK_ALL -> true
        kind == PermKind.READ -> false
        kind == PermKind.SENSITIVE -> true
        else -> kind !in auto
    }

    /** A call made of several kinds asks when any of them asks; returns the most serious kind that asks, or null. */
    fun askingKind(mode: PermMode, auto: Set<PermKind>, kinds: Set<PermKind>, chatAllowed: Set<PermKind> = emptySet()): PermKind? =
        kinds.sortedByDescending { it.ordinal }.firstOrNull { needsAsk(mode, auto, it, chatAllowed) }

    /**
     * "Always allow this kind" on an approval card: the kind becomes automatic. From "Ask for everything" the mode switches to
     * Auto with only that kind automatic (everything else keeps asking); a kind that cannot be toggled changes nothing.
     */
    fun alwaysAllow(mode: PermMode, auto: Set<PermKind>, kind: PermKind): Pair<PermMode, Set<PermKind>> = when {
        !kind.toggle || mode == PermMode.FULL_AUTO -> mode to auto
        mode == PermMode.ASK_ALL -> PermMode.AUTO to setOf(kind)
        else -> mode to (auto + kind)
    }

    /**
     * One-time migration of the old switches (v1.0–1.3.2: auto-approve edits / commands / read-only commands): everybody
     * moves to Auto with the defaults; whoever had commands auto-approved before keeps installs automatic too (the old
     * switch covered install_package).
     */
    fun migrate(oldAutoCommands: Boolean): Pair<PermMode, Set<PermKind>> =
        PermMode.AUTO to (DEFAULT_AUTO + if (oldAutoCommands) setOf(PermKind.INSTALL) else emptySet())

    /** Kind of a file-change tool call. */
    fun forChange(kind: String): PermKind = if (kind == "delete") PermKind.DELETE else PermKind.EDIT

    /**
     * v1.4 batch 2: agent-written skills (`skill_create`, `skill_patch`) follow their own switch, Settings → Permissions →
     * «تأیید قبل از ذخیرهٔ مهارت» / "Ask before saving skills" (default off, like Hermes agent), not the permission mode:
     * off = saved without a card in every mode (a quiet "skill saved" step, the «نوشتهٔ ایجنت» chip in Skills);
     * on = the plain-language card in every mode, also Full auto, and «allow for this chat» / «for this project» never skip it.
     */
    val SKILL_WRITE_TITLES: Set<String> = setOf("skill_create", "skill_patch")
    fun isSkillWrite(title: String): Boolean = title in SKILL_WRITE_TITLES

    /** v1.4 batch 3: confirmations that ask in every mode (also Full auto) and that no "allow" choice can skip: scheduling a task. */
    val ALWAYS_ASK_TITLES: Set<String> = setOf("schedule_task")
    /** Cards without «allow for this chat» (skill writes, always-ask confirmations). */
    fun noChatAllow(title: String): Boolean = isSkillWrite(title) || title in ALWAYS_ASK_TITLES

    /**
     * The kind a confirmation with [title] asks for, or null when it runs without asking. [kinds] = its classified kinds.
     * Skill writes depend only on [askBeforeSkills]; everything else follows [askingKind].
     */
    fun askingKindFor(title: String, mode: PermMode, auto: Set<PermKind>, kinds: Set<PermKind>, chatAllowed: Set<PermKind> = emptySet(),
                      askBeforeSkills: Boolean = false): PermKind? =
        if (isSkillWrite(title)) (if (askBeforeSkills) kinds.maxByOrNull { it.ordinal } ?: PermKind.SENSITIVE else null)
        else if (title in ALWAYS_ASK_TITLES) kinds.maxByOrNull { it.ordinal } ?: PermKind.SENSITIVE
        else askingKind(mode, auto, kinds, chatAllowed)

    /** Kinds of a confirmation by its title (non-command confirmations). */
    fun forTitle(title: String): PermKind = when (title) {
        "install_package" -> PermKind.INSTALL
        "git push", "Pull Request" -> PermKind.PUSH
        "http_request" -> PermKind.NETWORK
        // v1.3.4: saved secrets leaving the phone, local-network access and replacing memory always ask (SEC-01, X-3, SEC-05, SEC-04)
        "http_request_secret", "network_private", "memory_write", "skill_create", "skill_patch", "schedule_task" -> PermKind.SENSITIVE
        else -> PermKind.COMMAND
    }

    private val readVerbs = Regex("^(get|list|read|search|fetch|query|find|describe|show|view|lookup|browse|count|check|inspect|retrieve|download|resolve|whoami|ping|status)([_\\-.A-Z].*)?$")

    /** MCP tool names that only read ("list_issues", "getFile", "search"…). */
    fun mcpReadOnly(tool: String): Boolean = readVerbs.matches(tool.substringAfterLast("__").substringAfterLast('/').let { t ->
        if (t.isNotEmpty() && t[0].isUpperCase()) t.replaceFirstChar { it.lowercase() } else t })

    /**
     * Whether an MCP call asks. The server's explicit per-tool choice wins; otherwise in Auto read-like tools run and the
     * rest count as NETWORK (data sent to an outside service).
     */
    fun mcpNeedsAsk(mode: PermMode, auto: Set<PermKind>, tool: String, explicit: Boolean?, serverDefault: Boolean, chatAllowed: Set<PermKind> = emptySet()): Boolean = when {
        mode == PermMode.FULL_AUTO -> false
        explicit != null -> explicit && PermKind.NETWORK !in chatAllowed
        mode == PermMode.ASK_ALL -> serverDefault && PermKind.NETWORK !in chatAllowed
        mcpReadOnly(tool) -> false
        !serverDefault -> false
        else -> needsAsk(mode, auto, PermKind.NETWORK, chatAllowed)
    }
}

/**
 * Classifies a shell command for the approval policy: install tools, deletes / destructive git, pushes / publishing,
 * sending data out, secrets, writing outside the project, ordinary commands and read-only ones. Conservative: anything it
 * does not know is an ordinary COMMAND (inside the project), never READ.
 */
object CommandClassifier {
    private val quoted = Regex("'[^']*'|\"(?:\\\\.|[^\"\\\\])*\"")
    private val wordRe = Regex("""'[^']*'|"(?:\\.|[^"\\])*"|\S+""")
    private fun words(seg: String): List<String> = wordRe.findAll(seg).map { it.value }.toList()
    private fun unq(w: String) = w.trim('\'', '"')

    private val wrappers = setOf("sudo", "doas", "nohup", "time", "command", "exec", "builtin", "nice", "then", "do", "else", "!", "timeout")
    private val installers = setOf("pkg", "apt", "apt-get", "apk", "dnf", "yum", "pacman", "zypper", "brew", "port", "snap", "flatpak", "pipx", "gem", "conda", "mamba", "sdkmanager", "cpan", "cpanm", "luarocks", "opam", "nix-env", "termux-setup-storage", "termux-change-repo")
    private val installVerbs = setOf("install", "add", "i", "in", "upgrade", "update", "reinstall", "remove", "uninstall", "purge", "del", "autoremove", "-S", "-Syu", "-Sy", "-R", "-Rs", "-U", "--install", "--update")
    private val secretFile = Regex("""(^|[/\s'"=])(\.env(\.[\w.-]+)?|\.netrc|\.git-credentials|\.npmrc|\.pypirc|id_rsa|id_ed25519|id_ecdsa|[\w.-]+\.(jks|keystore|pem|p12|pfx|key)|keystore\.properties|credentials(\.json)?|secrets?\.(json|ya?ml|toml|properties))(\s|$|['"/;|&)])""")
    private val secretDir = Regex("""(~|\${'$'}HOME|\${'$'}\{HOME\})/\.(ssh|gnupg|aws|config/gh|docker)|/\.ssh/""")
    private val secretVar = Regex("""\$\{?[A-Za-z_]*(TOKEN|SECRET|PASSWORD|PASSWD|API_KEY|APIKEY|PRIVATE_KEY|ACCESS_KEY|CREDENTIALS?)[A-Za-z_]*\}?""", RegexOption.IGNORE_CASE)

    /**
     * Kinds of every part of [cmd]; [root] = the project folder's absolute path (writes elsewhere are SENSITIVE), [cwd] = the
     * working directory relative to it.
     */
    fun kinds(cmd: String, root: String? = null, cwd: String = "."): Set<PermKind> {
        val out = HashSet<PermKind>()
        if (secretFile.containsMatchIn(" $cmd ") || secretDir.containsMatchIn(cmd) || secretVar.containsMatchIn(cmd)) out += PermKind.SENSITIVE
        if (Regex("""\b(curl|wget)\b[^|;&]*\|\s*(sudo\s+)?(ba|z|da)?sh\b""").containsMatchIn(cmd)) out += PermKind.INSTALL
        val st = State().also { it.depth = relDepth(cwd.trim().removePrefix("/").ifEmpty { "." }, 0) ?: 0 }
        for ((seg, piped) in CommandSummary.segments(cmd)) out += segment(seg, piped, root, st)
        if (out.isEmpty()) out += PermKind.READ
        if (out.size > 1) out -= PermKind.READ
        return out
    }

    /** The most serious kind of [cmd]. */
    fun classify(cmd: String, root: String? = null): PermKind = kinds(cmd, root).maxByOrNull { it.ordinal } ?: PermKind.READ

    fun isInstall(cmd: String) = PermKind.INSTALL in kinds(cmd)
    fun isDelete(cmd: String) = PermKind.DELETE in kinds(cmd)
    fun isPush(cmd: String) = PermKind.PUSH in kinds(cmd)
    /** Everything it does only reads (safe to run without asking even when commands ask). */
    fun isSafe(cmd: String) = kinds(cmd) == setOf(PermKind.READ)

    /** Where the shell is relative to the project root while a command line runs: depth below it, or null = outside. */
    private class State { var depth: Int? = 0 }

    /**
     * A path argument that leaves the project: absolute (except /dev/null, /tmp, /proc/self and paths under [root]), ~, \$HOME,
     * or a relative path whose ../ climbs above the root (from [depth] folders below it; null = already outside).
     */
    fun leavesProject(path: String, root: String?, depth: Int? = 0): Boolean {
        val p = unq(path)
        if (p.isEmpty() || p.startsWith("-")) return false
        if (p.startsWith("~") || p.startsWith("\$HOME") || p.startsWith("\${HOME}") || p.startsWith("\$PREFIX")) return true
        if (p.startsWith("/")) {
            if (p == "/dev/null" || p.startsWith("/dev/std") || p.startsWith("/tmp") || p.startsWith("/proc/self")) return false
            return !(root != null && (p == root.trimEnd('/') || p.startsWith(root.trimEnd('/') + "/")))
        }
        return relDepth(p, depth ?: return true) == null
    }

    /** Depth after following relative path [p] from [from]; null when it climbs above the root. */
    private fun relDepth(p: String, from: Int): Int? {
        var d = from
        for (part in p.split('/')) { when (part) { "", "." -> {}; ".." -> { d--; if (d < 0) return null }; else -> d++ } }
        return d
    }

    private fun cd(st: State, target: String?, root: String?) {
        val t = target?.let(::unq)
        st.depth = when {
            t == null || t == "~" || t.startsWith("~/") || t.startsWith("\$HOME") -> null
            t == "-" -> st.depth
            t.startsWith("/") -> root?.trimEnd('/')?.let { r -> if (t == r) 0 else if (t.startsWith("$r/")) relDepth(t.removePrefix("$r/"), 0) else null }
            else -> st.depth?.let { relDepth(t, it) }
        }
    }

    /** Kinds of one segment of a command line; follows cd in [st]. */
    private fun segment(seg0: String, piped: Boolean, root: String?, st: State): Set<PermKind> {
        val seg = seg0.trim().trimStart('(', '{').trimEnd(')', '}').trim()
        if (seg.isEmpty()) return emptySet()
        var w = words(seg)
        // env assignments and wrappers (sudo, nohup, xargs…)
        while (w.isNotEmpty()) {
            val f = unq(w[0])
            when {
                f.contains('=') && !f.startsWith("-") && !f.startsWith("=") -> w = w.drop(1)
                f in wrappers -> { w = w.drop(1); if (f == "timeout" && w.firstOrNull()?.let { unq(it).firstOrNull()?.isDigit() } == true) w = w.drop(1) }
                f == "xargs" -> w = w.drop(1).dropWhile { it.startsWith("-") || it.toIntOrNull() != null }
                else -> break
            }
        }
        val all = w.map(::unq)
        val c = all.firstOrNull()?.substringAfterLast('/') ?: return emptySet()
        val args = all.drop(1)
        val sub = args.firstOrNull { !it.startsWith("-") }
        val k = HashSet<PermKind>()
        val sudo = words(seg).firstOrNull()?.let(::unq) in setOf("sudo", "doas", "su") || c == "su"
        if (sudo) k += PermKind.SENSITIVE
        // redirect targets
        val redirects = Regex("""(?<![0-9&<>=])(?:[0-9]?>>?|&>>?)\s*([^\s;|&<>]+)""").findAll(seg.replace(quoted, "Q")).map { it.groupValues[1] }.filter { it != "/dev/null" && !it.startsWith("&") }.toList()
        if (redirects.isNotEmpty()) k += PermKind.COMMAND
        if (redirects.any { leavesProject(it, root, st.depth) }) k += PermKind.SENSITIVE
        when (c) {
            "cd", "pushd" -> { cd(st, args.firstOrNull { !it.startsWith("-") }, root); return k }
            "popd" -> { st.depth = 0; return k }
            "rm", "rmdir", "unlink", "shred", "truncate", "srm", "wipe", "dd", "mkfs", "fdisk", "trash", "trash-put" -> k += PermKind.DELETE
            "find" -> k += when {
                args.contains("-delete") || (args.any { it == "-exec" || it == "-execdir" || it == "-ok" } && args.any { it == "rm" || it == "shred" || it == "unlink" }) -> PermKind.DELETE
                args.any { it == "-exec" || it == "-execdir" || it == "-ok" || it == "-fprint" } -> PermKind.COMMAND
                else -> PermKind.READ
            }
            "git" -> k += git(args)
            "gh", "hub", "glab" -> k += when {
                sub == "auth" -> PermKind.SENSITIVE
                args.getOrNull(1) in setOf("list", "view", "status", "diff", "checks", "browse") || sub in setOf("status", "browse", "search", "help", "--version", "version") -> PermKind.READ
                sub == "api" && args.none { it == "-X" || it == "--method" || it == "-f" || it == "-F" || it == "--field" || it == "--raw-field" || it == "--input" } -> PermKind.READ
                args.getOrNull(1) == "clone" || sub == "clone" -> PermKind.COMMAND
                else -> PermKind.PUSH
            }
            in installers -> k += when {
                c == "termux-setup-storage" || c == "termux-change-repo" -> PermKind.INSTALL
                c == "pkg" && sub in setOf("list-installed", "list-all", "search", "show", "files", "help") -> PermKind.READ
                c == "pacman" && args.firstOrNull()?.startsWith("-Q") == true -> PermKind.READ
                args.any { it in installVerbs } || c in setOf("pipx", "gem", "conda", "mamba", "sdkmanager", "cpanm", "luarocks", "opam", "nix-env") && sub != "list" -> PermKind.INSTALL
                else -> PermKind.READ
            }
            "pip", "pip3", "uv", "poetry", "pdm" -> k += pip(c, args)
            "python", "python3", "py" -> k += if (args.getOrNull(0) == "-m" && args.getOrNull(1) in setOf("pip", "ensurepip")) pip("pip", args.drop(2))
                else if (args.isEmpty() || args.all { it == "--version" || it == "-V" } || (args.getOrNull(0) == "-m" && args.getOrNull(1) == "py_compile")) PermKind.READ
                else if (args.getOrNull(0) == "-c" && args.getOrNull(1)?.let { Regex("""\b(shutil\.rmtree|os\.remove|os\.unlink|os\.rmdir)\b""").containsMatchIn(it) } == true) PermKind.DELETE
                else PermKind.COMMAND
            "npm", "pnpm", "yarn", "bun" -> k += js(c, args)
            "npx", "pnpx", "bunx" -> k += PermKind.COMMAND
            "cargo", "go", "dotnet", "rustup", "deno" -> k += when {
                sub == "install" && c != "dotnet" -> PermKind.INSTALL
                c == "rustup" && sub in setOf("install", "toolchain", "target", "component", "update") -> PermKind.INSTALL
                c == "deno" && sub == "install" -> PermKind.INSTALL
                sub == "publish" || (c == "dotnet" && sub == "nuget" && args.contains("push")) -> PermKind.PUSH
                c == "go" && sub == "get" -> PermKind.COMMAND
                sub in setOf("version", "--version", "env", "list") -> PermKind.READ
                else -> PermKind.COMMAND
            }
            "twine", "fastlane" -> k += if (sub == "upload" || c == "fastlane") PermKind.PUSH else PermKind.COMMAND
            "mvn", "gradle", "./gradlew", "gradlew" -> k += if (args.any { it == "deploy" || it.startsWith("publish") }) PermKind.PUSH else PermKind.COMMAND
            "curl", "http", "https", "xh" -> k += curl(args)
            "wget" -> k += when {
                args.any { it.startsWith("--post") || it.startsWith("--method") || it.startsWith("--body") } -> PermKind.NETWORK
                args.any { it == "-O" || it.startsWith("-O") || it == "-P" || it == "-o" || !it.startsWith("-") } -> PermKind.COMMAND
                else -> PermKind.READ
            }
            "scp", "rsync", "sftp", "ftp", "ssh", "nc", "ncat", "netcat", "telnet", "socat", "mosh", "rclone", "aws", "gsutil", "az", "s3cmd" -> {
                k += PermKind.NETWORK
                if (c == "ssh" || c == "scp" || c == "sftp") k += PermKind.SENSITIVE.takeIf { args.any { it == "-i" } } ?: PermKind.NETWORK
                if (c == "rsync" && args.contains("--delete")) k += PermKind.DELETE
                if (c == "rsync" && args.none { it.contains(':') }) { k -= PermKind.NETWORK; k += PermKind.COMMAND }
            }
            "env" -> {
                val rest = w.drop(1).dropWhile { unq(it).startsWith("-") || (unq(it).contains('=') && !unq(it).startsWith("=")) }
                if (rest.isEmpty()) k += PermKind.SENSITIVE else k += segment(rest.joinToString(" "), piped, root, st)
            }
            "printenv", "set", "export", "declare", "compgen" -> {
                // bare `env` / `printenv` / `export -p` dump every variable (API keys)
                if (args.isEmpty() || c == "printenv" || args.contains("-p") || (c == "set" && args.isEmpty())) k += PermKind.SENSITIVE
            }
            "chmod", "chown", "chgrp", "ln", "cp", "mv", "install", "mkdir", "touch", "tee", "sed", "perl", "patch", "tar", "unzip", "zip", "gzip", "gunzip", "7z", "xz", "bzip2" -> {
                k += if (c == "sed" && args.none { it.startsWith("-i") || it == "--in-place" }) PermKind.READ
                    else if (c == "tar" && args.firstOrNull()?.let { it.contains('t') && !it.contains('c') && !it.contains('x') } == true) PermKind.READ
                    else if (c == "unzip" && args.any { it == "-l" || it == "-t" }) PermKind.READ
                    else PermKind.COMMAND
                if (c == "mv" && args.lastOrNull() == "/dev/null") k += PermKind.DELETE
                val targets = args.filter { !it.startsWith("-") }
                val written = when (c) {
                    "cp", "mv", "ln", "install" -> listOfNotNull(targets.lastOrNull()) + (if (c == "mv") targets.dropLast(1) else emptyList())
                    "tar" -> args.indexOfFirst { it == "-C" || it == "--directory" }.let { i -> if (i >= 0) listOfNotNull(args.getOrNull(i + 1)) else emptyList() } +
                        (if (args.firstOrNull()?.contains('c') == true) listOfNotNull(args.firstOrNull { !it.startsWith("-") && it != args.first() }) else emptyList())
                    "unzip" -> args.indexOf("-d").let { i -> if (i >= 0) listOfNotNull(args.getOrNull(i + 1)) else emptyList() }
                    else -> targets
                }
                if (written.any { leavesProject(it, root, st.depth) }) k += PermKind.SENSITIVE
            }
            "kill", "pkill", "killall" -> k += PermKind.COMMAND
            "reboot", "shutdown", "poweroff", "halt", "init", "systemctl", "service", "am", "pm", "settings", "setprop", "termux-reload-settings" -> k += PermKind.SENSITIVE
            "bash", "sh", "zsh", "dash", "ash", "fish", "busybox" -> {
                val i = args.indexOf("-c")
                if (i >= 0 && args.getOrNull(i + 1) != null) {
                    val inner = kinds(args[i + 1], root)
                    k += inner
                } else if (args.isEmpty() && piped) k += PermKind.INSTALL   // curl … | sh
                else if (args.all { it == "--version" }) k += PermKind.READ
                else k += PermKind.COMMAND
            }
            "eval", "source", "." -> k += PermKind.COMMAND
            else -> {
                val p = CommandSummary.part(seg, piped, false)
                when {
                    p == null -> {}
                    p.risk == setOf(Risk.READ_ONLY) -> k += PermKind.READ
                    Risk.DELETES in p.risk -> k += PermKind.DELETE
                    Risk.PUSHES in p.risk -> k += PermKind.PUSH
                    else -> k += PermKind.COMMAND
                }
            }
        }
        // any write while the shell sits outside the project (cd /sdcard && touch x)
        if (st.depth == null && k.any { it == PermKind.COMMAND || it == PermKind.DELETE || it == PermKind.EDIT }) k += PermKind.SENSITIVE
        // deleting outside the project is also leaving it
        if (PermKind.DELETE in k && args.filter { !it.startsWith("-") }.any { leavesProject(it, root, st.depth) }) k += PermKind.SENSITIVE
        if (k.isEmpty() && redirects.isEmpty()) k += PermKind.READ
        return k
    }

    private fun git(args: List<String>): Set<PermKind> {
        // skip global options: git -C dir …, git -c k=v …, --no-pager
        var a = args
        while (a.isNotEmpty() && a[0].startsWith("-")) a = if (a[0] == "-C" || a[0] == "-c") a.drop(2) else a.drop(1)
        val sub = a.firstOrNull() ?: return setOf(PermKind.READ)
        val rest = a.drop(1)
        val force = rest.any { it == "-f" || it == "--force" || it.startsWith("--force-with-lease") || it == "--mirror" || it == "--delete" || it == "-d" || (it.startsWith("+") && it.length > 1) || it.startsWith(":") }
        return when (sub) {
            "push" -> if (force) setOf(PermKind.PUSH, PermKind.DELETE) else setOf(PermKind.PUSH)
            "status", "diff", "log", "show", "blame", "shortlog", "describe", "rev-parse", "ls-files", "ls-tree", "grep", "reflog", "whatchanged", "cat-file", "count-objects", "help", "version", "--version" -> setOf(PermKind.READ)
            "branch" -> when {
                rest.any { it == "-D" || it == "-d" || it == "--delete" } -> setOf(PermKind.DELETE)
                rest.any { it == "-m" || it == "-M" || it == "-c" || it == "-C" || it == "-u" || it.startsWith("--set-upstream") } || rest.any { !it.startsWith("-") } -> setOf(PermKind.COMMAND)
                else -> setOf(PermKind.READ)
            }
            "tag" -> if (rest.any { it == "-d" || it == "--delete" }) setOf(PermKind.DELETE) else if (rest.none { !it.startsWith("-") } || rest.contains("-l") || rest.contains("--list")) setOf(PermKind.READ) else setOf(PermKind.COMMAND)
            "remote" -> if (rest.isEmpty() || rest.all { it == "-v" || it == "--verbose" } || rest.firstOrNull() in setOf("show", "get-url")) setOf(PermKind.READ) else setOf(PermKind.COMMAND)
            "config" -> if (rest.any { it.contains("credential") || it.contains("token") || it.contains("password") }) setOf(PermKind.SENSITIVE)
                else if (rest.any { it == "--get" || it == "-l" || it == "--list" || it == "--get-all" } || rest.size <= 1) setOf(PermKind.READ) else setOf(PermKind.COMMAND)
            "credential", "credential-store", "credential-cache" -> setOf(PermKind.SENSITIVE)
            "reset" -> if (rest.any { it == "--hard" || it == "--merge" || it == "--keep" }) setOf(PermKind.DELETE) else setOf(PermKind.COMMAND)
            "clean", "rm", "filter-branch", "filter-repo", "prune", "gc" -> if (sub == "gc") setOf(PermKind.COMMAND) else setOf(PermKind.DELETE)
            "restore" -> if (rest.any { it == "--staged" || it == "-S" } && rest.none { it == "--worktree" || it == "-W" }) setOf(PermKind.COMMAND) else setOf(PermKind.DELETE)
            "checkout" -> if (rest.any { it == "--" || it == "." || it == "-f" || it == "--force" || it == "--worktree" || it == "-W" } && !rest.any { it == "-b" || it == "-B" }) setOf(PermKind.DELETE) else setOf(PermKind.COMMAND)
            "stash" -> if (rest.firstOrNull() in setOf("drop", "clear")) setOf(PermKind.DELETE) else if (rest.firstOrNull() in setOf("list", "show")) setOf(PermKind.READ) else setOf(PermKind.COMMAND)
            "worktree" -> if (rest.firstOrNull() == "remove" || rest.firstOrNull() == "prune") setOf(PermKind.DELETE) else setOf(PermKind.COMMAND)
            "send-email", "request-pull" -> setOf(PermKind.NETWORK)
            else -> setOf(PermKind.COMMAND)   // add, commit, switch, merge, rebase, fetch, pull, clone, init, cherry-pick, revert…
        }
    }

    private fun pip(c: String, args: List<String>): PermKind {
        val sub = args.firstOrNull { !it.startsWith("-") }
        return when {
            c == "uv" && sub == "pip" -> pip("pip", args.drop(args.indexOf("pip") + 1))
            c == "uv" && sub in setOf("tool", "python") -> PermKind.INSTALL
            c in setOf("uv", "poetry", "pdm") && sub == "publish" -> PermKind.PUSH
            c in setOf("uv", "poetry", "pdm") && sub in setOf("add", "remove", "install", "sync", "lock", "update", "run", "build", "init", "venv") -> PermKind.COMMAND
            sub in setOf("install", "uninstall", "download") -> PermKind.INSTALL
            sub in setOf("list", "show", "freeze", "check", "search", "--version", "help", "debug", "inspect") || args.all { it == "--version" || it == "-V" } -> PermKind.READ
            else -> PermKind.COMMAND
        }
    }

    private fun js(c: String, args: List<String>): PermKind {
        val global = args.any { it == "-g" || it == "--global" || it == "--location=global" } || (c == "yarn" && args.firstOrNull() == "global") || (c == "pnpm" && args.any { it == "-g" })
        val sub = args.firstOrNull { !it.startsWith("-") }
        return when {
            sub == "publish" || sub == "unpublish" || sub == "deprecate" || (sub == "dist-tag" && args.any { it == "add" || it == "rm" }) -> PermKind.PUSH
            sub == "login" || sub == "adduser" || sub == "token" || (sub == "config" && args.any { it.contains("token") || it.contains("_auth") }) -> PermKind.SENSITIVE
            global && sub in setOf("install", "i", "add", "uninstall", "remove", "rm", "un", "update", "up", "upgrade", "link", "global") -> PermKind.INSTALL
            sub in setOf("ls", "list", "view", "info", "outdated", "why", "explain", "--version", "-v", "help", "audit", "search", "root", "prefix", "bin") || args.all { it == "--version" || it == "-v" } -> PermKind.READ
            else -> PermKind.COMMAND   // npm install / ci / test / run build inside the project
        }
    }

    private fun curl(args: List<String>): PermKind {
        val sends = args.any { a ->
            a == "-d" || a.startsWith("--data") || a.startsWith("-d") && a.length > 2 && !a.startsWith("--") || a == "-F" || a.startsWith("--form") || a == "-T" || a.startsWith("--upload") ||
                a == "--json" || a.startsWith("--json")
        } || args.zipWithNext().any { (a, b) -> (a == "-X" || a == "--request") && b.uppercase() in setOf("POST", "PUT", "PATCH", "DELETE") } ||
            args.any { it.startsWith("-X") && it.length > 2 && it.substring(2).uppercase() in setOf("POST", "PUT", "PATCH", "DELETE") } ||
            args.any { it.uppercase() in setOf("POST", "PUT", "PATCH", "DELETE") && args.firstOrNull() == it }
        if (sends) return PermKind.NETWORK
        if (args.any { it == "-o" || it == "-O" || it == "--output" || it == "--remote-name" || it.startsWith("-o") && it.length > 2 && !it.startsWith("--") }) return PermKind.COMMAND
        return PermKind.READ
    }
}
