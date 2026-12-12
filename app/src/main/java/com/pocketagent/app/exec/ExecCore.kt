package com.pocketagent.app.exec

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.GZIPInputStream

// Pure-JVM building blocks of the execution engines (unit-tested in CoreTest / ExecTest).

/** POSIX shell quoting. */
object ShellQuote {
    /** Wraps [s] in single quotes, escaping embedded single quotes as '\''. Safe for any byte sequence. */
    fun single(s: String): String = "'" + s.replace("'", "'\\''") + "'"
    fun join(args: List<String>): String = args.joinToString(" ") { if (it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c in "-_./=:@%+," }) it else single(it) }
}

/**
 * Builds the bash script that Termux runs for a streamed command:
 *  - job control on (`set -m`) so the user command gets its own process group (Cancel kills the whole tree),
 *  - the user command runs as `bash -c <cmd>` with stdout+stderr appended to `log`,
 *  - its process-group id goes to `pid`, its exit status to `exit` (written atomically via mv).
 */
object CommandWrapper {
    /** v1.3.4 (EXEC-20): the shell is put into the script unquoted, so only plain names / paths are accepted. */
    fun checkShell(shell: String): String { require(shell.matches(Regex("[A-Za-z0-9_./-]+"))) { "bad shell $shell" }; return shell }

    fun wrap(cmd: String, runDir: String, cwd: String, env: Map<String, String> = emptyMap(), shell: String = "bash"): String {
        checkShell(shell)
        val d = runDir.trimEnd('/')
        val cancel = ShellQuote.single("$d/cancel")
        val log = ShellQuote.single("$d/log"); val pid = ShellQuote.single("$d/pid")
        val exitTmp = ShellQuote.single("$d/exit.tmp"); val exit = ShellQuote.single("$d/exit")
        val exports = env.entries.joinToString("") { (k, v) -> require(k.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) { "bad env name $k" }; "export $k=${ShellQuote.single(v)}\n" }
        return buildString {
            append("set -m\n")
            append(exports)
            append("cd ").append(ShellQuote.single(cwd)).append(" 2>>").append(log).append(" || { echo 1 > ").append(exitTmp).append("; mv -f ").append(exitTmp).append(' ').append(exit).append("; exit 1; }\n")
            // v1.3.4 (EXEC-20): Stop before the command started leaves a cancel marker: never start, or kill right after start
            append("[ -f ").append(cancel).append(" ] && { echo 130 > ").append(exitTmp).append("; mv -f ").append(exitTmp).append(' ').append(exit).append("; exit 130; }\n")
            append(shell).append(" -c ").append(ShellQuote.single(cmd)).append(" >> ").append(log).append(" 2>&1 < /dev/null &\n")
            append("echo \$! > ").append(pid).append('\n')
            append("[ -f ").append(cancel).append(" ] && kill -TERM -- -\$! 2>/dev/null\n")
            append("wait \$!\n")
            append("echo \$? > ").append(exitTmp).append(" && mv -f ").append(exitTmp).append(' ').append(exit).append('\n')
        }
    }

    const val KILL_MARK = "__PA_KILL__"

    /**
     * Kills the process group recorded in the pid file (TERM, then KILL after a grace period) and reports what happened on
     * stdout: `__PA_KILL__ dead` (gone), `alive` (still running after KILL), `nopid` (not started yet: a cancel marker makes
     * the wrapper stop it as soon as it starts). v1.3.4 (EXEC-01/EXEC-20): the result is checked instead of assumed.
     */
    fun killScript(runDir: String): String {
        val d = runDir.trimEnd('/')
        val pid = ShellQuote.single("$d/pid"); val cancel = ShellQuote.single("$d/cancel")
        return "touch $cancel 2>/dev/null; p=\$(cat $pid 2>/dev/null); if [ -z \"\$p\" ]; then echo '$KILL_MARK nopid'; exit 0; fi; " +
            "kill -TERM -- -\$p 2>/dev/null || kill -TERM \$p 2>/dev/null; " +
            "i=0; while [ \$i -lt 20 ] && kill -0 \$p 2>/dev/null; do sleep 0.1; i=\$((i+1)); done; " +
            "kill -KILL -- -\$p 2>/dev/null; kill -KILL \$p 2>/dev/null; sleep 0.3; " +
            "if kill -0 \$p 2>/dev/null || kill -0 -- -\$p 2>/dev/null; then echo '$KILL_MARK alive'; else echo '$KILL_MARK dead'; fi; exit 0"
    }

    enum class KillState { DEAD, ALIVE, NOPID }

    /** Parses [killScript]'s answer; null when Termux did not run it (no marker). */
    fun parseKill(stdout: String?): KillState? {
        val l = stdout?.lines()?.firstOrNull { it.trim().startsWith(KILL_MARK) } ?: return null
        return when (l.trim().removePrefix(KILL_MARK).trim()) { "dead" -> KillState.DEAD; "alive" -> KillState.ALIVE; "nopid" -> KillState.NOPID; else -> null }
    }

    /** Parses the content of an exit file ("0\n") → exit code, or null while it is incomplete. */
    fun parseExit(s: String?): Int? = s?.trim()?.toIntOrNull()
}

/**
 * v1.3.1 device fix (Android 11+ scoped storage): Termux cannot write into a folder our app created on shared storage
 * unless Termux has its storage permission (termux-setup-storage; HyperOS: Permissions → Files permission), so the shared-folder log (above) fails with "Operation not permitted".
 * The primary channel is now RUN_COMMAND's result PendingIntent, which needs no storage at all:
 *  - the command's log lives in Termux's own home ([HOME_RUN]/<id>/log), always writable by Termux,
 *  - live output is fetched by small RUN_COMMAND polls ([pollScript]: `tail -c +N | head -c | base64`),
 *  - when the command ends the wrapper prints `__PA_SIZE__ <bytes> <exit>` and the base64 of the log's last
 *    [TAIL_BYTES] bytes to its stdout (Termux caps the result stdout at ~100 KB), so the final result needs no poll.
 */
object TermuxHomeRun {
    const val HOME_RUN = "/data/data/com.termux/files/home/.pocketagent/run"
    const val TAIL_BYTES = 48 * 1024
    const val POLL_BYTES = 48 * 1024
    const val SIZE_MARK = "__PA_SIZE__"

    fun runDir(id: String): String { require(id.matches(Regex("[A-Za-z0-9_-]+"))) { "bad run id $id" }; return "$HOME_RUN/$id" }

    fun wrap(cmd: String, runDir: String, cwd: String, env: Map<String, String> = emptyMap(), shell: String = "bash", tailBytes: Int = TAIL_BYTES): String {
        CommandWrapper.checkShell(shell)
        val d = runDir.trimEnd('/')
        val dq = ShellQuote.single(d); val log = ShellQuote.single("$d/log"); val pid = ShellQuote.single("$d/pid"); val exit = ShellQuote.single("$d/exit")
        val cancel = ShellQuote.single("$d/cancel")
        val parent = ShellQuote.single(d.substringBeforeLast('/'))
        val exports = env.entries.joinToString("") { (k, v) -> require(k.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) { "bad env name $k" }; "export $k=${ShellQuote.single(v)}\n" }
        return buildString {
            append("mkdir -p ").append(dq).append(" || exit 97\n")
            // leftovers of runs whose wrapper was killed (older than a day)
            append("find ").append(parent).append(" -mindepth 1 -maxdepth 1 -mmin +1440 -exec rm -rf {} + 2>/dev/null\n")
            append(": > ").append(log).append('\n')
            append("set -m\n")
            append(exports)
            append("ec=1\n")
            append("if [ -f ").append(cancel).append(" ]; then\n")
            append("  ec=130\n")
            append("elif cd ").append(ShellQuote.single(cwd)).append(" 2>>").append(log).append("; then\n")
            append("  ").append(shell).append(" -c ").append(ShellQuote.single(cmd)).append(" >> ").append(log).append(" 2>&1 < /dev/null &\n")
            append("  echo \$! > ").append(pid).append('\n')
            append("  [ -f ").append(cancel).append(" ] && kill -TERM -- -\$! 2>/dev/null\n")
            append("  wait \$!\n")
            append("  ec=\$?\n")
            append("fi\n")
            append("echo \$ec > ").append(exit).append('\n')
            append("sz=\$(wc -c < ").append(log).append(" 2>/dev/null | tr -d ' ')\n")
            append("echo \"").append(SIZE_MARK).append(" \${sz:-0} \$ec\"\n")
            append("tail -c ").append(tailBytes).append(' ').append(log).append(" 2>/dev/null | base64 | tr -d '\\n'\n")
            append("echo\n")
            append("rm -rf ").append(dq).append('\n')
            append("exit \$ec\n")
        }
    }

    /** One live-output poll: first line R (running: pid file exists) or N, second line base64 of the bytes after [offset]. */
    fun pollScript(runDir: String, offset: Long, maxBytes: Int = POLL_BYTES): String {
        val d = runDir.trimEnd('/')
        val log = ShellQuote.single("$d/log"); val pid = ShellQuote.single("$d/pid")
        return "if [ -f $pid ]; then echo R; else echo N; fi; tail -c +${offset + 1} $log 2>/dev/null | head -c $maxBytes | base64 | tr -d '\\n'; echo"
    }

    data class Poll(val running: Boolean, val bytes: ByteArray)
    data class Final(val size: Long, val exitCode: Int, val tail: ByteArray)

    private fun b64(s: String): ByteArray? = try { java.util.Base64.getMimeDecoder().decode(s.trim()) } catch (_: IllegalArgumentException) { null }

    fun parsePoll(stdout: String): Poll? {
        val lines = stdout.split('\n')
        val head = lines.firstOrNull()?.trim() ?: return null
        if (head != "R" && head != "N") return null
        return Poll(head == "R", b64(lines.drop(1).joinToString("")) ?: return null)
    }

    fun parseFinal(stdout: String): Final? {
        val lines = stdout.split('\n')
        val i = lines.indexOfFirst { it.trim().startsWith(SIZE_MARK) }
        if (i < 0) return null
        val p = lines[i].trim().split(Regex("\\s+"))
        val size = p.getOrNull(1)?.toLongOrNull() ?: return null
        val ec = p.getOrNull(2)?.toIntOrNull() ?: return null
        return Final(size, ec, b64(lines.getOrNull(i + 1).orEmpty()) ?: ByteArray(0))
    }

    /**
     * The part of the final log tail not yet shown: [shown] bytes were already streamed, the log has [f].size bytes and
     * [f].tail is its last bytes. Returns (number of bytes skipped in between, bytes to show).
     */
    fun rest(shown: Long, f: Final): Pair<Long, ByteArray> {
        if (shown >= f.size) return 0L to ByteArray(0)
        val tailStart = f.size - f.tail.size
        return if (shown >= tailStart) 0L to f.tail.copyOfRange((shown - tailStart).toInt(), f.tail.size)
        else (tailStart - shown) to f.tail
    }
}

/** UTF-8 decoding of a byte stream that arrives in chunks (keeps an incomplete trailing sequence for the next chunk). */
class Utf8Chunks {
    private var carry = ByteArray(0)
    fun feed(b: ByteArray): String {
        if (b.isEmpty()) return ""
        val all = if (carry.isEmpty()) b else carry + b
        val cut = LogTailer.completeUtf8Prefix(all)
        carry = all.copyOfRange(cut, all.size)
        return String(all, 0, cut, StandardCharsets.UTF_8)
    }
    fun flush(): String = if (carry.isEmpty()) "" else String(carry, StandardCharsets.UTF_8).also { carry = ByteArray(0) }
    fun reset() { carry = ByteArray(0) }
}

/**
 * Incremental reader of a growing log file. Each [poll] returns text appended since the last call.
 * Keeps an incomplete trailing UTF-8 sequence for the next poll; restarts from 0 if the file was truncated.
 */
class LogTailer(private val file: File, private val maxChunk: Int = 256 * 1024) {
    var offset: Long = 0; private set
    private var carry = ByteArray(0)

    fun poll(): String {
        if (!file.exists()) return ""
        val len = file.length()
        if (len < offset) { offset = 0; carry = ByteArray(0) }
        if (len == offset) return ""
        val n = minOf(len - offset, maxChunk.toLong()).toInt()
        val buf = ByteArray(n)
        // v1.3.4 (EXEC-19): the file can shrink between length() and the read → read what is there, restart on truncation
        val got = try { RandomAccessFile(file, "r").use { raf -> raf.seek(offset); var k = 0; while (k < n) { val r = raf.read(buf, k, n - k); if (r < 0) break; k += r }; k } }
            catch (e: java.io.IOException) { 0 }
        if (got <= 0) { if (file.length() < offset) { offset = 0; carry = ByteArray(0) }; return "" }
        offset += got
        if (got < n) return decode(buf.copyOf(got))
        return decode(buf)
    }

    private fun decode(buf: ByteArray): String {
        val all = if (carry.isEmpty()) buf else carry + buf
        val cut = completeUtf8Prefix(all)
        carry = all.copyOfRange(cut, all.size)
        return String(all, 0, cut, StandardCharsets.UTF_8)
    }

    /** Reads everything left (including a dangling partial sequence). */
    fun drain(): String {
        val sb = StringBuilder()
        while (true) { val s = poll(); if (s.isEmpty()) break; sb.append(s) }
        if (carry.isNotEmpty()) { sb.append(String(carry, StandardCharsets.UTF_8)); carry = ByteArray(0) }
        return sb.toString()
    }

    companion object {
        /** Length of the longest prefix of [b] that does not end inside a multi-byte UTF-8 sequence. */
        fun completeUtf8Prefix(b: ByteArray): Int {
            var i = b.size - 1
            var back = 0
            while (i >= 0 && back < 4) {
                val c = b[i].toInt() and 0xFF
                if (c and 0xC0 != 0x80) {
                    val need = when { c < 0x80 -> 1; c shr 5 == 0x6 -> 2; c shr 4 == 0xE -> 3; c shr 3 == 0x1E -> 4; else -> 1 }
                    return if (b.size - i >= need) b.size else i
                }
                i--; back++
            }
            return b.size
        }
    }
}

/** Bounded text buffer for live output (keeps the tail). */
class OutputBuffer(private val max: Int = 200_000) {
    private val sb = StringBuilder()
    @Synchronized fun append(s: String) { sb.append(s); if (sb.length > max) sb.delete(0, sb.length - max) }
    @Synchronized override fun toString() = sb.toString()
    @Synchronized fun clear() = sb.setLength(0)
}

/**
 * Maps Android paths to what an engine sees.
 * Termux sees shared storage at /storage/emulated/0 (also ~/storage/shared after termux-setup-storage).
 * The built-in engine (proot) sees host dirs through binds (host → guest).
 */
object PathMapper {
    const val TERMUX_HOME = "/data/data/com.termux/files/home"
    private val sdcardAliases = listOf("/sdcard", "/storage/self/primary", "/mnt/sdcard", "/storage/emulated/0")

    fun normalize(path: String): String {
        val parts = ArrayList<String>()
        for (p in path.replace('\\', '/').split('/')) when (p) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1); else -> parts += p }
        return "/" + parts.joinToString("/")
    }

    /** Canonical shared-storage path (/storage/emulated/0/…) for any alias, or null if not on shared storage. */
    fun canonicalShared(path: String): String? {
        val n = normalize(path)
        for (a in sdcardAliases) if (n == a || n.startsWith("$a/")) return "/storage/emulated/0" + n.removePrefix(a)
        return null
    }

    /** Path Termux uses for [androidPath] (works with storage permission); null if Termux can't reach it. */
    fun toTermux(androidPath: String): String? = canonicalShared(androidPath)?.takeUnless { it.startsWith("/storage/emulated/0/Android/data/") }

    /** Friendly Termux path (~/storage/shared/…). */
    fun toTermuxDisplay(androidPath: String): String? = toTermux(androidPath)?.let { "~/storage/shared" + it.removePrefix("/storage/emulated/0") }

    /** Maps a Termux path back to Android (handles ~/storage/shared and $HOME/storage/shared). */
    fun fromTermux(termuxPath: String): String? {
        // v1.3.4 (EXEC-21): only `~` and `~/…` are Termux's home (`~user` is another user's home → not mapped)
        if (termuxPath.startsWith("~") && termuxPath.length > 1 && termuxPath[1] != '/') return null
        val p = termuxPath.replaceFirst(Regex("^~"), TERMUX_HOME)
        val n = normalize(p)
        val shared = "$TERMUX_HOME/storage/shared"
        if (n == shared || n.startsWith("$shared/")) return "/storage/emulated/0" + n.removePrefix(shared)
        return canonicalShared(n)
    }

    /** Guest path for a host path given proot binds (host → guest). Longest matching host prefix wins. */
    fun toGuest(hostPath: String, binds: List<Pair<String, String>>): String? {
        val n = normalize(hostPath)
        val b = binds.map { normalize(it.first) to normalize(it.second) }.filter { n == it.first || n.startsWith(it.first.trimEnd('/') + "/") }
            .maxByOrNull { it.first.length } ?: return null
        val rest = n.removePrefix(b.first).trimStart('/')
        return if (rest.isEmpty()) b.second else b.second.trimEnd('/') + "/" + rest
    }

    fun toHost(guestPath: String, binds: List<Pair<String, String>>): String? = toGuest(guestPath, binds.map { it.second to it.first })
}

/** latest-releases.yaml of Alpine (one list of flat maps). */
object AlpineReleases {
    data class Release(val flavor: String, val version: String, val file: String, val arch: String, val sha256: String?, val size: Long?)

    fun parse(yaml: String): List<Map<String, String>> {
        val out = ArrayList<Map<String, String>>()
        var cur: MutableMap<String, String>? = null
        var blockKey: String? = null
        for (raw in yaml.lines()) {
            if (raw.trim() == "---" || raw.isBlank()) continue
            if (raw.startsWith("-")) {
                cur?.let { out += it }; cur = LinkedHashMap(); blockKey = null
                val rest = raw.removePrefix("-").trim()
                if (rest.isNotEmpty()) kv(rest)?.let { cur!![it.first] = it.second }
                continue
            }
            val c = cur ?: continue
            val indent = raw.length - raw.trimStart().length
            if (blockKey != null && indent > 2) { c[blockKey!!] = (c[blockKey!!].orEmpty() + (if (c[blockKey!!].isNullOrEmpty()) "" else "\n") + raw.trim()); continue }
            blockKey = null
            val p = kv(raw.trim()) ?: continue
            if (p.second == "|" || p.second == ">") { blockKey = p.first; c[p.first] = "" } else c[p.first] = p.second
        }
        cur?.let { out += it }
        return out
    }

    private fun kv(s: String): Pair<String, String>? {
        val i = s.indexOf(':'); if (i <= 0) return null
        return s.substring(0, i).trim() to s.substring(i + 1).trim().removeSurrounding("\"").removeSurrounding("'")
    }

    fun minirootfs(yaml: String): Release? = parse(yaml).firstOrNull { it["flavor"] == "alpine-minirootfs" && it["file"]?.endsWith(".tar.gz") == true }?.let {
        Release(it["flavor"]!!, it["version"] ?: "", it["file"]!!, it["arch"] ?: "", it["sha256"], it["size"]?.toLongOrNull())
    }

    /** Android ABI → Alpine arch. */
    fun archFor(abi: String): String? = when (abi) { "arm64-v8a" -> "aarch64"; "armeabi-v7a" -> "armv7"; "x86_64" -> "x86_64"; "x86" -> "x86"; else -> null }

    fun baseUrl(arch: String) = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/$arch/"

    /**
     * v1.3.4 (EXEC-08, EXEC-23): the built-in Linux is a pinned Alpine release with per-arch SHA-256 checked fail-closed, so an
     * upstream change (new latest-stable, a different file, a tampered mirror) cannot change what an installed APK unpacks.
     * Values from dl-cdn.alpinelinux.org/alpine/v3.25/releases/<arch>/latest-releases.yaml and the .sha256 files (2026-12-11).
     */
    const val PINNED_VERSION = "3.25.0"
    private const val PINNED_BRANCH = "v3.25"
    private val PINNED = mapOf(
        "aarch64" to ("d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672" to 4043683L),
        "armv7" to ("0bfc1d72e51e9549422457c6af82d9372bf9eb843da3750a81b74af71b05cc8f" to 3195619L),
        "x86_64" to ("2ca566adec81d9e0002c2a50366c3a139236bfc9b5763165fd02809613bab568" to 3715252L),
        "x86" to ("61ac1cc5ade20a8ffdfd7d021924448b9967498e00e1912eed1106ed8aeaa030" to 3562574L),
    )

    fun pinnedBaseUrl(arch: String) = "https://dl-cdn.alpinelinux.org/alpine/$PINNED_BRANCH/releases/$arch/"

    /** The pinned minirootfs for [arch] (always with its SHA-256), or null for an unknown arch. */
    fun pinned(arch: String): Release? = PINNED[arch]?.let { (sha, size) ->
        Release("alpine-minirootfs", PINNED_VERSION, "alpine-minirootfs-$PINNED_VERSION-$arch.tar.gz", arch, sha, size)
    }

    /** Fail-closed check of a download: a release without a hash is never accepted. */
    fun verify(rel: Release, actualSha256: String): Boolean = rel.sha256 != null && rel.sha256.equals(actualSha256, ignoreCase = true)
}

/** Minimal tar(.gz) extractor: regular files, dirs, symlinks, hardlinks, GNU long names, PAX path/linkpath. */
object TarExtractor {
    class Stats { var files = 0; var dirs = 0; var symlinks = 0; var hardlinks = 0; var bytes = 0L }

    fun extractTarGz(input: InputStream, dest: File, onProgress: (Stats) -> Unit = {}): Stats = GZIPInputStream(input.buffered(), 65536).use { extract(it, dest, onProgress) }

    fun extract(input: InputStream, dest: File, onProgress: (Stats) -> Unit = {}): Stats {
        val st = Stats()
        dest.mkdirs()
        val root = dest.canonicalFile
        val hdr = ByteArray(512)
        var longName: String? = null; var longLink: String? = null
        var paxPath: String? = null; var paxLink: String? = null
        val links = ArrayList<Triple<File, String, Int>>() // deferred hardlinks
        while (true) {
            if (!readFully(input, hdr)) break
            if (hdr.all { it.toInt() == 0 }) break
            val nameField = str(hdr, 0, 100); val prefix = str(hdr, 345, 155)
            val mode = oct(hdr, 100, 8).toInt()
            val size = parseSize(hdr, 124, 12)
            val type = hdr[156].toInt().toChar()
            val linkField = str(hdr, 157, 100)
            val name = paxPath ?: longName ?: (if (prefix.isNotEmpty() && String(hdr, 257, 5, Charsets.US_ASCII) == "ustar") "$prefix/$nameField" else nameField)
            val link = paxLink ?: longLink ?: linkField
            when (type) {
                'L', 'K' -> { val s = String(readData(input, size), Charsets.UTF_8).trimEnd('\u0000'); if (type == 'L') longName = s else longLink = s; continue }
                'x' -> { val m = parsePax(readData(input, size)); paxPath = m["path"]; paxLink = m["linkpath"]; continue }
                'g' -> { skip(input, size); continue }
            }
            longName = null; longLink = null; paxPath = null; paxLink = null
            val rel = relPath(name)
            if (rel.isEmpty()) { skip(input, size); continue }
            val out = File(root, rel)
            val canon = out.toPath().normalize().toFile()
            require(canon.path == root.path || canon.path.startsWith(root.path + File.separator)) { "tar entry escapes destination: $name" }
            // v1.3.4 (SEC-11): never write through a symlink an earlier entry created (`a -> /data/…` then `a/evil`)
            requireNoLinkInPath(root, canon, name)
            when (type) {
                '5' -> { out.mkdirs(); applyMode(out, mode); st.dirs++; skip(input, size) }
                '2' -> {
                    out.parentFile?.mkdirs(); deleteIfExists(out)
                    Files.createSymbolicLink(out.toPath(), Paths.get(link)); st.symlinks++; skip(input, size)
                }
                '1' -> { links += Triple(out, relPath(link), mode); skip(input, size) }
                '0', '\u0000', '7' -> {
                    out.parentFile?.mkdirs(); deleteIfExists(out)
                    out.outputStream().buffered(65536).use { os -> copyN(input, os, size) }
                    skipPadding(input, size)
                    applyMode(out, mode); st.files++; st.bytes += size
                    if (st.files % 50 == 0) onProgress(st)
                }
                else -> skip(input, size) // devices, fifos: ignored
            }
        }
        for ((f, target, mode) in links) {
            // v1.3.4 (SEC-11): a hardlink target must be a regular file inside the destination, reached without symlinks
            val src = File(root, target).toPath().normalize().toFile()
            require(target.isNotEmpty() && (src.path.startsWith(root.path + File.separator))) { "tar hardlink escapes destination: $target" }
            requireNoLinkInPath(root, src, target)
            if (Files.isSymbolicLink(src.toPath())) {
                // a hardlink to a symlink = the same symlink
                f.parentFile?.mkdirs(); deleteIfExists(f); Files.createSymbolicLink(f.toPath(), Files.readSymbolicLink(src.toPath())); st.hardlinks++; continue
            }
            f.parentFile?.mkdirs(); deleteIfExists(f)
            try { Files.createLink(f.toPath(), src.toPath()) } catch (e: Exception) { if (src.isFile) src.copyTo(f, true) }
            applyMode(f, mode); st.hardlinks++
        }
        onProgress(st)
        return st
    }

    /** Every existing component between [root] and [target] (inclusive of its parents) must be a real directory, not a symlink. */
    fun requireNoLinkInPath(root: File, target: File, name: String) {
        var p = target.parentFile
        val chain = ArrayList<File>()
        while (p != null && p.path.length > root.path.length) { chain += p; p = p.parentFile }
        for (d in chain.asReversed()) {
            if (Files.isSymbolicLink(d.toPath())) throw IllegalArgumentException("tar entry goes through a symlink: $name")
            if (!d.exists()) break
        }
    }

    fun relPath(name: String): String { var r = name; while (r.startsWith("./")) r = r.substring(2); r = r.trimStart('/').trimEnd('/'); return if (r == ".") "" else r }

    private fun deleteIfExists(f: File) { try { Files.deleteIfExists(f.toPath()) } catch (_: Exception) { f.deleteRecursively() } }

    private fun applyMode(f: File, mode: Int) {
        if (Files.isSymbolicLink(f.toPath())) return
        val exec = mode and 0b001001001 != 0
        f.setReadable(true, mode and 0b000100100 == 0)
        f.setWritable(true, true)
        if (exec || f.isDirectory) f.setExecutable(true, mode and 0b000001001 == 0)
    }

    private fun parsePax(b: ByteArray): Map<String, String> {
        val m = HashMap<String, String>(); var i = 0
        while (i < b.size) {
            var sp = i; while (sp < b.size && b[sp] != ' '.code.toByte()) sp++
            val len = String(b, i, sp - i, Charsets.US_ASCII).trim().toIntOrNull() ?: break
            val rec = String(b, sp + 1, len - (sp - i) - 1, Charsets.UTF_8).trimEnd('\n')
            val eq = rec.indexOf('='); if (eq > 0) m[rec.substring(0, eq)] = rec.substring(eq + 1)
            i += len
        }
        return m
    }

    private fun str(b: ByteArray, off: Int, len: Int): String { var e = off; while (e < off + len && b[e].toInt() != 0) e++; return String(b, off, e - off, Charsets.UTF_8) }
    private fun oct(b: ByteArray, off: Int, len: Int): Long { val s = str(b, off, len).trim().trim('\u0000'); return if (s.isEmpty()) 0 else s.toLong(8) }
    private fun parseSize(b: ByteArray, off: Int, len: Int): Long {
        if (b[off].toInt() and 0x80 != 0) { var v = 0L; for (i in off + 1 until off + len) v = (v shl 8) or (b[i].toLong() and 0xFF); return v }
        return oct(b, off, len)
    }
    private fun readFully(i: InputStream, b: ByteArray): Boolean { var n = 0; while (n < b.size) { val r = i.read(b, n, b.size - n); if (r < 0) return false; n += r }; return true }
    private fun readData(i: InputStream, size: Long): ByteArray { val b = ByteArray(size.toInt()); if (!readFully(i, b) && size > 0) error("truncated tar"); skipPadding(i, size); return b }
    private fun copyN(i: InputStream, o: java.io.OutputStream, size: Long) {
        val buf = ByteArray(65536); var left = size
        while (left > 0) { val r = i.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (r < 0) error("truncated tar"); o.write(buf, 0, r); left -= r }
    }
    private fun skip(i: InputStream, size: Long) { copyN(i, NullOut, size); skipPadding(i, size) }
    private fun skipPadding(i: InputStream, size: Long) { val pad = ((512 - size % 512) % 512).toInt(); if (pad > 0) copyN(i, NullOut, pad.toLong()) }
}

private object NullOut : java.io.OutputStream() { override fun write(b: Int) {}; override fun write(b: ByteArray, off: Int, len: Int) {} }

/** Termux install classification (F-Droid/GitHub = supported; Google Play legacy / old = outdated). */
object TermuxCheck {
    enum class Kind { MISSING, OK, OUTDATED, PLAY_STORE }
    /** v0.118.0 is the first release with the current RUN_COMMAND API + result PendingIntent fixes. */
    const val MIN_VERSION_CODE = 118
    const val FDROID_URL = "https://f-droid.org/packages/com.termux/"
    const val GITHUB_URL = "https://github.com/termux/termux-app/releases"

    fun classify(installed: Boolean, versionCode: Long, versionName: String?, installer: String?): Kind = when {
        !installed -> Kind.MISSING
        installer == "com.android.vending" || versionName?.contains("googleplay", true) == true -> Kind.PLAY_STORE
        versionCode < MIN_VERSION_CODE -> Kind.OUTDATED
        else -> Kind.OK
    }

    fun sourceLabel(installer: String?): String = when (installer) {
        "org.fdroid.fdroid", "org.fdroid.basic", "com.looker.droidify", "com.machiav3lli.fdroid", "in.sunilpaulmathew.izzyondroid" -> "F-Droid"
        "com.android.vending" -> "Google Play"
        null, "", "com.google.android.packageinstaller", "com.android.packageinstaller" -> "GitHub / APK"
        else -> installer
    }
}

/** Package install command per engine. */
object PackageCommands {
    private val valid = Regex("[A-Za-z0-9][A-Za-z0-9+._\\-]*")
    fun validate(names: List<String>): List<String> = names.map { it.trim() }.filter { it.isNotEmpty() }.onEach { require(it.matches(valid)) { "invalid package name: $it" } }
    fun termux(names: List<String>, update: Boolean = false): String {
        val n = validate(names).joinToString(" ")
        val opts = "-o Dpkg::Options::=--force-confnew"
        return "export DEBIAN_FRONTEND=noninteractive; " + (if (update) "pkg update -y $opts && " else "") + "pkg install -y $opts $n"
    }
    fun alpine(names: List<String>, update: Boolean = false): String = (if (update) "apk update && " else "") + "apk add --no-progress " + validate(names).joinToString(" ")
    /** Termux package names → Alpine (apk) names. */
    fun toAlpine(names: List<String>): List<String> = names.flatMap { when (it) {
        "python" -> listOf("python3", "py3-pip"); "nodejs-lts", "nodejs" -> listOf("nodejs", "npm"); "openjdk-17" -> listOf("openjdk17-jdk")
        "openjdk-21" -> listOf("openjdk21-jdk"); "rust" -> listOf("rust", "cargo"); "golang" -> listOf("go"); "clang" -> listOf("clang", "build-base")
        else -> listOf(it) } }.distinct()
    val DEV_TOOLS = listOf("git", "python", "nodejs-lts", "openjdk-17", "clang", "make", "cmake", "rust", "golang")
}

/**
 * ANSI SGR parser → styled spans for terminal rendering: 16 colors, 256-color and true-color (fg/bg), bold, dim,
 * italic, underline, inverse. Other CSI sequences (cursor moves, erase), OSC titles/hyperlinks and charset selections
 * are dropped; a bare \r (progress redraw) keeps only the text after it.
 */
object Ansi {
    data class Span(
        val text: String, val fg: Int? = null, val bold: Boolean = false,
        /** 0xRRGGBB for 256-color (16–255) and true-color foregrounds; [fg] stays the 0–15 palette index */
        val fgRgb: Int? = null, val bg: Int? = null, val bgRgb: Int? = null,
        val dim: Boolean = false, val italic: Boolean = false, val underline: Boolean = false,
    )
    private val esc = Regex("\u001B\\[([0-9;:?<=>]*)([ -/]*[@-~])|\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|\u001B[()][0-9A-Za-z]|\u001B[=>78NOM]")

    /** xterm 256-color index → 0xRRGGBB (indices < 16 are returned as palette indexes by the parser instead). */
    fun xterm256(i: Int): Int = when {
        i < 16 -> 0
        i < 232 -> { val n = i - 16; val lv = intArrayOf(0, 95, 135, 175, 215, 255); (lv[n / 36] shl 16) or (lv[(n / 6) % 6] shl 8) or lv[n % 6] }
        else -> { val v = 8 + (i - 232) * 10; (v shl 16) or (v shl 8) or v }
    }

    private class St { var fg: Int? = null; var fgRgb: Int? = null; var bg: Int? = null; var bgRgb: Int? = null
        var bold = false; var dim = false; var italic = false; var underline = false; var inverse = false
        fun reset() { fg = null; fgRgb = null; bg = null; bgRgb = null; bold = false; dim = false; italic = false; underline = false; inverse = false }
        fun span(t: String) = if (!inverse) Span(t, fg, bold, fgRgb, bg, bgRgb, dim, italic, underline)
            else Span(t, bg ?: (if (bgRgb == null) 0 else null), bold, bgRgb, fg ?: (if (fgRgb == null) 7 else null), fgRgb, dim, italic, underline)
    }

    fun parse(s: String): List<Span> {
        val out = ArrayList<Span>()
        val st = St(); var last = 0
        for (m in esc.findAll(s)) {
            if (m.range.first > last) out += st.span(s.substring(last, m.range.first))
            last = m.range.last + 1
            if (!m.value.startsWith("\u001B[") || m.groupValues[2] != "m") continue
            val codes = m.groupValues[1].split(';', ':').map { it.toIntOrNull() ?: 0 }
            var i = 0
            while (i < codes.size) {
                val c = codes[i]
                when {
                    c == 0 -> st.reset()
                    c == 1 -> st.bold = true
                    c == 2 -> st.dim = true
                    c == 3 -> st.italic = true
                    c == 4 -> st.underline = true
                    c == 7 -> st.inverse = true
                    c == 22 -> { st.bold = false; st.dim = false }
                    c == 23 -> st.italic = false
                    c == 24 -> st.underline = false
                    c == 27 -> st.inverse = false
                    c == 39 -> { st.fg = null; st.fgRgb = null }
                    c == 49 -> { st.bg = null; st.bgRgb = null }
                    c in 30..37 -> { st.fg = c - 30; st.fgRgb = null }
                    c in 90..97 -> { st.fg = c - 90 + 8; st.fgRgb = null }
                    c in 40..47 -> { st.bg = c - 40; st.bgRgb = null }
                    c in 100..107 -> { st.bg = c - 100 + 8; st.bgRgb = null }
                    (c == 38 || c == 48) && codes.getOrNull(i + 1) == 5 -> {
                        val n = codes.getOrNull(i + 2) ?: 0
                        if (c == 38) { if (n < 16) { st.fg = n; st.fgRgb = null } else { st.fg = null; st.fgRgb = xterm256(n) } }
                        else { if (n < 16) { st.bg = n; st.bgRgb = null } else { st.bg = null; st.bgRgb = xterm256(n) } }
                        i += 2
                    }
                    (c == 38 || c == 48) && codes.getOrNull(i + 1) == 2 -> {
                        val rgb = ((codes.getOrNull(i + 2) ?: 0).coerceIn(0, 255) shl 16) or ((codes.getOrNull(i + 3) ?: 0).coerceIn(0, 255) shl 8) or (codes.getOrNull(i + 4) ?: 0).coerceIn(0, 255)
                        if (c == 38) { st.fg = null; st.fgRgb = rgb } else { st.bg = null; st.bgRgb = rgb }
                        i += 4
                    }
                }
                i++
            }
        }
        if (last < s.length) out += st.span(s.substring(last))
        return carriageReturns(out).filter { it.text.isNotEmpty() }
    }

    /** "50%\r100%\rdone" → "done": a bare \r drops what came before it on the same line (across spans too). */
    private fun carriageReturns(spans: List<Span>): List<Span> {
        val out = ArrayList<Span>()
        fun clearLine() {   // drop the current line's text already emitted
            while (out.isNotEmpty()) {
                val prev = out.last(); val pn = prev.text.lastIndexOf('\n')
                if (pn >= 0) { out[out.size - 1] = prev.copy(text = prev.text.substring(0, pn + 1)); break }
                out.removeAt(out.size - 1)
            }
        }
        var pendingCr = false   // a \r ended the previous span: it is a redraw unless a \n follows
        for (sp0 in spans) {
            var t = sp0.text.replace("\r\n", "\n")
            if (pendingCr) { pendingCr = false; if (!t.startsWith("\n")) clearLine() }
            while (true) {
                val r = t.indexOf('\r'); if (r < 0) break
                if (r == t.length - 1) { t = t.substring(0, r); pendingCr = true; break }
                val nl = t.lastIndexOf('\n', r)
                t = if (nl >= 0) t.substring(0, nl + 1) + t.substring(r + 1) else { clearLine(); t.substring(r + 1) }
            }
            out += sp0.copy(text = t)
        }
        return out
    }

    fun strip(s: String) = parse(s).joinToString("") { it.text }
}
