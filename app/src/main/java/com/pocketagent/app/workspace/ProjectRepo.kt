package com.pocketagent.app.workspace

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.pocketagent.app.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Projects are plain directories. Default: app-specific external storage (no permission, NOT reachable by Termux).
 * Optional: shared storage /sdcard/PocketAgent/projects (Pocket Agent needs "All files access" to write it), reachable by Termux after
 * `termux-setup-storage`, so commands can run inside the project.
 */
class ProjectRepo(private val context: Context, private val settings: SettingsStore) {
    val internalRoot: File = (context.getExternalFilesDir("projects") ?: File(context.filesDir, "projects")).apply { mkdirs() }
    @Suppress("DEPRECATION")
    val sharedRoot: File get() = File(Environment.getExternalStorageDirectory(), "PocketAgent/projects")

    fun sharedAccessGranted(): Boolean = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    val usingShared: Boolean get() = settings.state.value.sharedStorage && sharedAccessGranted()

    val root: File get() = if (usingShared) sharedRoot.apply { mkdirs() } else internalRoot

    /**
     * v1.3.4 (PROJ-03): projects are set to live on shared storage but "All files access" was taken away: [root] falls back to
     * app storage, so those projects (and their chats) seem to vanish. The UI shows a banner while this is true.
     */
    val storageAccessLost: Boolean get() = settings.state.value.sharedStorage && !sharedAccessGranted()

    private val _projects = MutableStateFlow(scan())
    val projects: StateFlow<List<String>> = _projects

    private fun scan() = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedByDescending { it.lastModified() }?.map { it.name } ?: emptyList()
    fun refresh() { _projects.value = scan() }

    fun dir(name: String) = File(root, name)

    /** v1.3.4 (PROJ-01): a project folder for destructive operations: valid name, directly inside the projects root. */
    private fun safeDir(name: String): File {
        require(isValidName(name)) { "invalid project name: $name" }
        val d = dir(name)
        require(d.canonicalFile.parentFile == root.canonicalFile && !com.pocketagent.app.util.SafeWalk.isLink(d)) { "project folder outside the projects root: $name" }
        return d
    }

    fun isValidName(name: String) = name.isNotBlank() && name.matches(Regex("[A-Za-z0-9._\\-]+")) && name != "." && name != ".."

    fun create(name: String): File {
        val d = dir(name)
        require(isValidName(name)) { "invalid name" }
        require(!d.exists()) { "already exists" }
        d.mkdirs()
        refresh()
        return d
    }

    suspend fun delete(name: String) { withContext(Dispatchers.IO) { safeDir(name).deleteRecursively() }; refresh() }

    /** Number of projects in the storage that is not active (offered for one-tap migration). */
    fun countIn(shared: Boolean): Int = (if (shared) sharedRoot else internalRoot).listFiles()?.count { it.isDirectory && !it.name.startsWith(".") } ?: 0

    /** Path the project has in Termux (~/storage/shared/…), or null when Termux can't reach it. */
    fun termuxPath(name: String): String? = com.pocketagent.app.exec.PathMapper.toTermuxDisplay(dir(name).absolutePath)

    /** Moves all projects between internal and shared storage. Returns the number moved. */
    suspend fun moveAll(toShared: Boolean): Int = withContext(Dispatchers.IO) {
        val from = if (toShared) internalRoot else sharedRoot
        val to = if (toShared) sharedRoot else internalRoot
        to.mkdirs()
        var n = 0
        from.listFiles()?.filter { it.isDirectory }?.forEach { d ->
            val dest = File(to, d.name)
            if (!dest.exists()) {
                // copyRecursively throws before anything is deleted; v1.3.4 (PROJ-02): also check the copy is complete
                if (!d.renameTo(dest)) {
                    d.copyRecursively(dest, overwrite = false)
                    val srcCount = d.walkTopDown().count { it.isFile }; val dstCount = dest.walkTopDown().count { it.isFile }
                    check(dstCount >= srcCount) { "copy of ${d.name} is incomplete ($dstCount of $srcCount files); the original was kept" }
                    d.deleteRecursively()
                }
                n++
            }
        }
        refresh()
        n
    }

    /** Zips the project (including .git; v1.4: without files ignored by .gitignore / .cursorignore / .pocketagentignore) into the cache dir. */
    suspend fun exportZip(name: String): File = withContext(Dispatchers.IO) {
        val src = safeDir(name)
        val out = File(context.cacheDir, "export").apply { mkdirs() }.let { File(it, "$name.zip") }
        ZipOutputStream(out.outputStream().buffered()).use { zos ->
            // v1.3.4 (GIT-05): symlinks are not followed (a cloned repo could point at app-private files)
            com.pocketagent.app.util.IgnoreRules(src).files(src).forEach { f ->
                val rel = name + "/" + f.relativeTo(src).invariantSeparatorsPath
                zos.putNextEntry(ZipEntry(rel))
                f.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        out
    }

    /** Lists project files (relative paths) for quick-open / mentions. */
    fun listFiles(name: String, max: Int = 5000): List<String> {
        val r = dir(name)
        val skip = setOf(".git", "build", ".gradle", "node_modules", ".idea", "__pycache__", ".venv", "venv", "target")
        return com.pocketagent.app.util.IgnoreRules(r).files(r, skip).take(max)
            .map { it.relativeTo(r).invariantSeparatorsPath }.toList()
    }

    fun listDirs(name: String, max: Int = 2000): List<String> {
        val r = dir(name)
        val skip = setOf(".git", "build", ".gradle", "node_modules", ".idea", "__pycache__", ".venv", "venv", "target")
        return com.pocketagent.app.util.IgnoreRules(r).walk(r, skip, withFiles = false).filter { it.isDirectory }.take(max)
            .map { it.relativeTo(r).invariantSeparatorsPath }.toList()
    }
}
