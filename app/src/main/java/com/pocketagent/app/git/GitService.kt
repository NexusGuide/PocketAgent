package com.pocketagent.app.git

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.ListBranchCommand
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.ByteArrayOutputStream
import java.io.File

data class GitStatusInfo(
    val branch: String,
    val added: Set<String>, val changed: Set<String>, val modified: Set<String>,
    val removed: Set<String>, val missing: Set<String>, val untracked: Set<String>, val conflicting: Set<String>,
) {
    val isClean get() = listOf(added, changed, modified, removed, missing, untracked, conflicting).all { it.isEmpty() }
    fun render(): String = buildString {
        appendLine("On branch $branch")
        if (isClean) { append("nothing to commit, working tree clean"); return@buildString }
        fun sec(t: String, s: Set<String>) { if (s.isNotEmpty()) { appendLine("$t:"); s.sorted().forEach { appendLine("  $it") } } }
        sec("staged new", added); sec("staged modified", changed); sec("staged deleted", removed)
        sec("modified", modified); sec("deleted", missing); sec("untracked", untracked); sec("conflicting", conflicting)
    }.trim()
}

data class ChangedFile(val path: String, val staged: String?, val unstaged: String?) // A/M/D/U(untracked)/C(conflict)
data class CommitInfo(val id: String, val short: String, val message: String, val author: String, val time: Long)

/** Thin wrapper over JGit 5.13 (works on Android minSdk 26). */
object GitService {
    fun isRepo(dir: File) = File(dir, ".git").exists()

    /** v1.3.4 (SEC-02): the GitHub token is only handed to JGit for https://github.com remotes. */
    fun creds(token: String?, url: String?) = token?.takeIf { com.pocketagent.app.util.TokenPolicy.githubTokenAllowed(url) }?.let { UsernamePasswordCredentialsProvider("x-access-token", it) }

    private fun originOf(g: Git) = g.repository.config.getString("remote", "origin", "url")

    /** v1.3.4 (GIT-01): a branch name that is a valid ref and cannot smuggle a refspec (`a:b`, `+x`). */
    fun validBranch(name: String?): Boolean = !name.isNullOrBlank() && !name.contains(':') && !name.startsWith("+") && !name.startsWith("-") &&
        org.eclipse.jgit.lib.Repository.isValidRefName("refs/heads/$name")

    /** v1.3.4 (GIT-04): a progress monitor that stops JGit when the calling coroutine is cancelled (Stop). */
    private class CancelMonitor(private val job: kotlinx.coroutines.Job?, private val onProgress: (String) -> Unit = {}) : ProgressMonitor {
        var task = ""; var total = 0; var done = 0
        override fun start(totalTasks: Int) {}
        override fun beginTask(title: String, totalWork: Int) { task = title; total = totalWork; done = 0; onProgress(title) }
        override fun update(completed: Int) {
            done += completed
            if (total > 0 && done % 50 == 0) onProgress("$task ${done * 100 / total}%")
        }
        override fun endTask() {}
        override fun isCancelled() = job?.isActive == false
    }

    suspend fun init(dir: File) = withContext(Dispatchers.IO) { Git.init().setDirectory(dir).setInitialBranch("main").call().close() }

    /**
     * v1.3.5: JGit's message when the server refused the credentials (or wants some). A read (clone / fetch / pull) that
     * fails this way with a token is retried once without one, so a public repository stays readable when the saved
     * GitHub sign-in was revoked; a private one still fails with the same error. Push never falls back.
     */
    fun isAuthFailure(e: Throwable): Boolean {
        val m = generateSequence(e) { it.cause }.take(5).mapNotNull { it.message }.joinToString(" ").lowercase()
        return "not authorized" in m || "authentication is required" in m || "401" in m || "authentication not supported" in m || "bad credentials" in m
    }

    /** Runs a read with the token, and once more anonymously when the token was refused ([isAuthFailure]). [reset] runs before the retry. */
    suspend fun <T> readWithFallback(token: String?, url: String?, reset: () -> Unit = {}, block: suspend (CredentialsProvider?) -> T): T {
        val c = creds(token, url)
        return try { block(c) } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            if (c == null || !isAuthFailure(e)) throw e
            reset()
            block(null)
        }
    }

    suspend fun clone(url: String, dir: File, token: String?, onProgress: (String) -> Unit = {}) = withContext(Dispatchers.IO) {
        val monitor = CancelMonitor(coroutineContext[kotlinx.coroutines.Job], onProgress)
        readWithFallback(token, url, reset = { dir.deleteRecursively() }) { c ->
            Git.cloneRepository().setURI(url).setDirectory(dir).setCredentialsProvider(c).setProgressMonitor(monitor).call().close()
        }
    }

    suspend fun status(dir: File): GitStatusInfo = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val s = g.status().call()
            GitStatusInfo(g.repository.branch ?: "?", s.added, s.changed, s.modified, s.removed, s.missing, s.untracked, s.conflicting)
        }
    }

    /** v1.4 batch 2 (@branch): the current branch against its base. [base] null = no main/master to compare with. */
    data class BranchDiff(val branch: String, val base: String?, val commits: Int, val diff: String)

    /**
     * Committed changes of the current branch since it left main/master (merge base → HEAD), like `git diff main...HEAD`.
     * Base candidates: local main, master, then origin/main, origin/master (never the branch itself).
     */
    suspend fun branchDiff(dir: File): BranchDiff = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val repo = g.repository
            val branch = repo.branch ?: "HEAD"
            val head = repo.resolve("HEAD") ?: return@use BranchDiff(branch, null, 0, "")
            val candidates = listOf("main" to "refs/heads/main", "master" to "refs/heads/master", "origin/main" to "refs/remotes/origin/main", "origin/master" to "refs/remotes/origin/master")
            val (baseName, baseId) = candidates.filter { (n, _) -> n != branch }.firstNotNullOfOrNull { (n, ref) ->
                repo.exactRef(ref)?.objectId?.let { n to it }
            } ?: return@use BranchDiff(branch, null, 0, "")
            val mergeBase = org.eclipse.jgit.revwalk.RevWalk(repo).use { rw ->
                rw.revFilter = org.eclipse.jgit.revwalk.filter.RevFilter.MERGE_BASE
                rw.markStart(rw.parseCommit(head)); rw.markStart(rw.parseCommit(baseId))
                rw.next()
            } ?: return@use BranchDiff(branch, baseName, 0, "(no common history with $baseName)")
            val commits = g.log().addRange(mergeBase, head).call().count()
            val out = ByteArrayOutputStream()
            org.eclipse.jgit.revwalk.RevWalk(repo).use { rw ->
                val a = rw.parseCommit(mergeBase).tree; val b = rw.parseCommit(head).tree
                org.eclipse.jgit.diff.DiffFormatter(out).use { df -> df.setRepository(repo); df.format(a, b) }
            }
            BranchDiff(branch, baseName, commits, out.toString(Charsets.UTF_8.name()))
        }
    }

    /**
     * v1.4 batch 3 (Agent Review): the whole uncommitted state against HEAD — staged, unstaged and new (not ignored) files —
     * as one unified diff. Files [skip] matches (secret-looking files) are left out. An unborn HEAD compares with nothing.
     */
    suspend fun workingDiff(dir: File, skip: (String) -> Boolean = { com.pocketagent.app.util.SecretFiles.isSecret(it) }): String = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val repo = g.repository
            val out = ByteArrayOutputStream()
            repo.newObjectReader().use { reader ->
                val headTree = repo.resolve("HEAD^{tree}")
                val oldIt = if (headTree != null) org.eclipse.jgit.treewalk.CanonicalTreeParser().apply { reset(reader, headTree) }
                    else org.eclipse.jgit.treewalk.EmptyTreeIterator()
                val newIt = org.eclipse.jgit.treewalk.FileTreeIterator(repo)
                org.eclipse.jgit.diff.DiffFormatter(out).use { df ->
                    df.setRepository(repo)
                    df.pathFilter = org.eclipse.jgit.treewalk.filter.NotIgnoredFilter(1)
                    val entries = df.scan(oldIt, newIt).filter { e ->
                        val p = if (e.changeType == org.eclipse.jgit.diff.DiffEntry.ChangeType.DELETE) e.oldPath else e.newPath
                        !skip(p)
                    }
                    df.format(entries)
                }
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    /**
     * v1.4 batch 3 (PR comments): the commits of [to] that [from] does not have, and the tree diff from → to (`git diff from to`),
     * e.g. the local PR branch against its remote-tracking branch before pushing. Unknown refs → empty.
     */
    data class RangeDiff(val commits: List<String>, val diff: String)

    suspend fun rangeDiff(dir: File, from: String, to: String = "HEAD"): RangeDiff = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val repo = g.repository
            val toId = repo.resolve(to) ?: return@use RangeDiff(emptyList(), "")
            val fromId = repo.resolve(from) ?: return@use RangeDiff(emptyList(), "")
            val commits = org.eclipse.jgit.revwalk.RevWalk(repo).use { rw ->
                rw.markStart(rw.parseCommit(toId)); rw.markUninteresting(rw.parseCommit(fromId))
                rw.map { it.abbreviate(7).name() + " " + it.shortMessage }
            }
            val out = ByteArrayOutputStream()
            org.eclipse.jgit.revwalk.RevWalk(repo).use { rw ->
                org.eclipse.jgit.diff.DiffFormatter(out).use { df -> df.setRepository(repo); df.format(rw.parseCommit(fromId).tree, rw.parseCommit(toId).tree) }
            }
            RangeDiff(commits, out.toString(Charsets.UTF_8.name()))
        }
    }

    suspend fun diff(dir: File, staged: Boolean = false, path: String? = null): String = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val out = ByteArrayOutputStream()
            val cmd = g.diff().setOutputStream(out).setCached(staged)
            if (!path.isNullOrBlank()) cmd.setPathFilter(org.eclipse.jgit.treewalk.filter.PathFilter.create(path))
            cmd.call()
            out.toString(Charsets.UTF_8.name())
        }
    }

    /**
     * v1.3.4 (SEC-09): the agent's commit. Stages tracked changes and untracked files that .gitignore does not exclude, but
     * never untracked files that look like credentials ([com.pocketagent.app.util.SecretFiles]: .env, keystores, keys…).
     * Returns (commit line, skipped paths).
     */
    suspend fun commitSafe(dir: File, message: String, name: String, email: String): Pair<String, List<String>> = withContext(Dispatchers.IO) {
        val skipped = ArrayList<String>()
        Git.open(dir).use { g ->
            val st = g.status().call()   // untracked already excludes .gitignore'd files
            val add = st.untracked.filter { p -> if (com.pocketagent.app.util.SecretFiles.isSecret(p)) { skipped += p; false } else true }
            if (add.isNotEmpty()) g.add().apply { add.forEach { addFilepattern(it) } }.call()
            g.add().addFilepattern(".").setUpdate(true).call()
            // a secret file that was staged before by someone else stays as it is; only new ones are kept out
        }
        commit(dir, message, name, email, addAll = false) to skipped.sorted()
    }

    suspend fun commit(dir: File, message: String, name: String, email: String, addAll: Boolean = true): String = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            if (addAll) {
                g.add().addFilepattern(".").call()
                g.add().addFilepattern(".").setUpdate(true).call()
            }
            val who = PersonIdent(name.ifBlank { "Pocket Agent" }, email.ifBlank { "pocket-agent@users.noreply.github.com" })
            val c = g.commit().setMessage(message).setAuthor(who).setCommitter(who).call()
            c.id.abbreviate(7).name() + " " + c.shortMessage
        }
    }

    suspend fun currentBranch(dir: File): String = withContext(Dispatchers.IO) { Git.open(dir).use { it.repository.branch ?: "main" } }

    suspend fun branches(dir: File): List<String> = withContext(Dispatchers.IO) {
        Git.open(dir).use { g -> g.branchList().setListMode(ListBranchCommand.ListMode.ALL).call().map { it.name.removePrefix("refs/heads/").removePrefix("refs/remotes/") } }
    }

    suspend fun createBranch(dir: File, name: String, checkout: Boolean = true): String = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val exists = g.branchList().call().any { it.name == "refs/heads/$name" }
            if (checkout) g.checkout().setName(name).setCreateBranch(!exists).call()
            else if (!exists) g.branchCreate().setName(name).call()
            "branch '$name' ${if (exists) "exists" else "created"}${if (checkout) ", checked out" else ""}"
        }
    }

    suspend fun checkout(dir: File, name: String) = withContext(Dispatchers.IO) { Git.open(dir).use { it.checkout().setName(name).call() }; Unit }

    suspend fun push(dir: File, token: String?, branch: String? = null): String = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val b = branch ?: g.repository.branch
            require(validBranch(b)) { "invalid branch name: $b" }
            val res = g.push().setRemote("origin").setCredentialsProvider(creds(token, originOf(g)))
                .setProgressMonitor(CancelMonitor(coroutineContext[kotlinx.coroutines.Job]))
                .setRefSpecs(RefSpec("refs/heads/$b:refs/heads/$b")).call()
            res.joinToString("\n") { r -> r.remoteUpdates.joinToString("\n") { "${it.remoteName}: ${it.status}${it.message?.let { m -> " ($m)" } ?: ""}" } }
        }
    }

    suspend fun pull(dir: File, token: String?): String = withContext(Dispatchers.IO) {
        val job = coroutineContext[kotlinx.coroutines.Job]
        Git.open(dir).use { g -> readWithFallback(token, originOf(g)) { c -> val r = g.pull().setCredentialsProvider(c).setProgressMonitor(CancelMonitor(job)).call(); if (r.isSuccessful) "OK" else r.toString() } }
    }

    suspend fun log(dir: File, max: Int = 20): List<String> = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            try { g.log().setMaxCount(max).call().map { it.id.abbreviate(7).name() + "  " + it.shortMessage } } catch (e: Exception) { emptyList() }
        }
    }

    suspend fun originUrl(dir: File): String? = withContext(Dispatchers.IO) {
        if (!isRepo(dir)) null else Git.open(dir).use { it.repository.config.getString("remote", "origin", "url") }
    }

    /** Repository-local user.name / user.email (null when not set in .git/config). */
    suspend fun repoIdentity(dir: File): Pair<String, String>? = withContext(Dispatchers.IO) {
        if (!isRepo(dir)) null else Git.open(dir).use { g ->
            val c = g.repository.config
            val n = c.getString("user", null, "name")?.ifBlank { null }; val e = c.getString("user", null, "email")?.ifBlank { null }
            if (n != null && e != null) n to e else null
        }
    }

    /** Writes user.name / user.email into the repository's own .git/config. */
    suspend fun setRepoIdentity(dir: File, name: String, email: String) = withContext(Dispatchers.IO) {
        Git.open(dir).use { g -> val c = g.repository.config; c.setString("user", null, "name", name); c.setString("user", null, "email", email); c.save() }
    }

    /** Sets (or replaces) the origin remote URL with the default fetch refspec. */
    suspend fun setOrigin(dir: File, url: String) = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val c = g.repository.config
            c.setString("remote", "origin", "url", url)
            if (c.getStringList("remote", "origin", "fetch").isEmpty()) c.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*")
            c.save()
        }
    }

    /** Parses owner/repo from a GitHub remote URL. */
    fun parseGithub(url: String?): Pair<String, String>? {
        if (url == null) return null
        val m = Regex("github\\.com[:/]([^/]+)/([^/]+?)(\\.git)?/?$").find(url.trim()) ?: return null
        return m.groupValues[1] to m.groupValues[2]
    }

    // ---------------- source control panel

    suspend fun changedFiles(dir: File): List<ChangedFile> = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val s = g.status().call()
            val map = sortedMapOf<String, Pair<String?, String?>>()
            fun st(p: String, v: String) { map[p] = v to map[p]?.second }
            fun un(p: String, v: String) { map[p] = map[p]?.first to v }
            s.added.forEach { st(it, "A") }; s.changed.forEach { st(it, "M") }; s.removed.forEach { st(it, "D") }
            s.modified.forEach { un(it, "M") }; s.missing.forEach { un(it, "D") }; s.untracked.forEach { un(it, "U") }
            s.conflicting.forEach { un(it, "C") }
            map.map { (p, v) -> ChangedFile(p, v.first, v.second) }
        }
    }

    suspend fun stage(dir: File, path: String) = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            if (File(dir, path).exists()) g.add().addFilepattern(path).call()
            else g.rm().addFilepattern(path).setCached(true).call()
        }; Unit
    }

    suspend fun stageAll(dir: File) = withContext(Dispatchers.IO) {
        Git.open(dir).use { g -> g.add().addFilepattern(".").call(); g.add().addFilepattern(".").setUpdate(true).call() }; Unit
    }

    suspend fun unstage(dir: File, path: String?) = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val hasHead = g.repository.resolve("HEAD") != null
            if (hasHead) g.reset().apply { if (path != null) addPath(path) }.call()
            else g.rm().setCached(true).addFilepattern(path ?: ".").call()
        }; Unit
    }

    /** Discards unstaged changes of a file (restores the index version; deletes untracked files). */
    suspend fun discard(dir: File, path: String, untracked: Boolean) = withContext(Dispatchers.IO) {
        // v1.3.4 (GIT-03): only inside the repository, never through a symlink
        val f = File(dir, path)
        require(com.pocketagent.app.util.PathSafety.isInside(f.absoluteFile.parentFile ?: dir, dir) && !path.split('/').contains("..")) { "path outside the repository: $path" }
        if (untracked) { if (com.pocketagent.app.util.SafeWalk.isLink(f) || f.isFile) java.nio.file.Files.deleteIfExists(f.toPath()) }
        else Git.open(dir).use { g -> g.checkout().addPath(path).call() }
        Unit
    }

    /** Content of [path] at HEAD (null if absent). */
    suspend fun headContent(dir: File, path: String): String? = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val repo = g.repository
            val head = repo.resolve("HEAD^{tree}") ?: return@use null
            org.eclipse.jgit.treewalk.TreeWalk.forPath(repo, path, head)?.use { tw -> String(repo.open(tw.getObjectId(0)).bytes) }
        }
    }

    /** Content of [path] in the index (staged version), null if not in index. */
    suspend fun indexContent(dir: File, path: String): String? = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val e = g.repository.readDirCache().getEntry(path) ?: return@use null
            String(g.repository.open(e.objectId).bytes)
        }
    }

    suspend fun commits(dir: File, max: Int = 100): List<CommitInfo> = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            try { g.log().setMaxCount(max).call().map { CommitInfo(it.name, it.id.abbreviate(7).name(), it.fullMessage.trim(), it.authorIdent.name, it.commitTime * 1000L) } }
            catch (e: Exception) { emptyList() }
        }
    }

    /** Unified diff of a commit against its first parent. */
    suspend fun showCommit(dir: File, id: String): String = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val repo = g.repository
            org.eclipse.jgit.revwalk.RevWalk(repo).use { rw ->
                val c = rw.parseCommit(repo.resolve(id))
                val out = ByteArrayOutputStream()
                org.eclipse.jgit.diff.DiffFormatter(out).use { df ->
                    df.setRepository(repo)
                    val parent = if (c.parentCount > 0) rw.parseCommit(c.getParent(0).id).tree else null
                    df.format(parent, c.tree)
                }
                "commit ${c.name}\nAuthor: ${c.authorIdent.name} <${c.authorIdent.emailAddress}>\n\n    ${c.fullMessage.trim()}\n\n" + out.toString(Charsets.UTF_8.name())
            }
        }
    }

    data class Branches(val current: String, val local: List<String>, val remote: List<String>)

    suspend fun branchInfo(dir: File): Branches = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val all = g.branchList().setListMode(ListBranchCommand.ListMode.ALL).call().map { it.name }
            Branches(g.repository.branch ?: "main",
                all.filter { it.startsWith("refs/heads/") }.map { it.removePrefix("refs/heads/") },
                all.filter { it.startsWith("refs/remotes/") && !it.endsWith("/HEAD") }.map { it.removePrefix("refs/remotes/") })
        }
    }

    /** Checks out a local branch, or creates a tracking branch for a remote one ("origin/x"). */
    suspend fun switchBranch(dir: File, name: String) = withContext(Dispatchers.IO) {
        Git.open(dir).use { g ->
            val locals = g.branchList().call().map { it.name.removePrefix("refs/heads/") }
            if (name in locals) g.checkout().setName(name).call()
            else if (name.contains('/')) {
                val local = name.substringAfter('/')
                if (local in locals) g.checkout().setName(local).call()
                else g.checkout().setName(local).setCreateBranch(true).setStartPoint("refs/remotes/$name")
                    .setUpstreamMode(org.eclipse.jgit.api.CreateBranchCommand.SetupUpstreamMode.TRACK).call()
            } else g.checkout().setName(name).call()
        }; Unit
    }

    suspend fun fetch(dir: File, token: String?): String = withContext(Dispatchers.IO) {
        val job = coroutineContext[kotlinx.coroutines.Job]
        Git.open(dir).use { g -> readWithFallback(token, originOf(g)) { c -> g.fetch().setRemote("origin").setCredentialsProvider(c).setProgressMonitor(CancelMonitor(job)).call().messages.ifBlank { "fetched" } } }
    }
}
