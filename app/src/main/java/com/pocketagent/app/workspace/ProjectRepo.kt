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

    private val _projects = MutableStateFlow(scan())
    val projects: StateFlow<List<String>> = _projects

    private fun scan() = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedByDescending { it.lastModified() }?.map { it.name } ?: emptyList()
    fun refresh() { _projects.value = scan() }

    fun dir(name: String) = File(root, name)

    fun isValidName(name: String) = name.isNotBlank() && name.matches(Regex("[A-Za-z0-9._\\-]+")) && name != "." && name != ".."

    fun create(name: String): File {
        val d = dir(name)
        require(isValidName(name)) { "invalid name" }
        require(!d.exists()) { "already exists" }
        d.mkdirs()
        refresh()
        return d
    }

    suspend fun delete(name: String) { withContext(Dispatchers.IO) { dir(name).deleteRecursively() }; refresh() }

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
                if (!d.renameTo(dest)) { d.copyRecursively(dest, overwrite = false); d.deleteRecursively() }
                n++
            }
        }
        refresh()
        n
    }

    /** Zips the project (including .git) into the cache dir and returns the zip file. */
    suspend fun exportZip(name: String): File = withContext(Dispatchers.IO) {
        val src = dir(name)
        val out = File(context.cacheDir, "export").apply { mkdirs() }.let { File(it, "$name.zip") }
        ZipOutputStream(out.outputStream().buffered()).use { zos ->
            src.walkTopDown().filter { it.isFile }.forEach { f ->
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
        return r.walkTopDown().onEnter { it == r || it.name !in skip }.filter { it.isFile }.take(max)
            .map { it.relativeTo(r).invariantSeparatorsPath }.toList()
    }

    fun listDirs(name: String, max: Int = 2000): List<String> {
        val r = dir(name)
        val skip = setOf(".git", "build", ".gradle", "node_modules", ".idea", "__pycache__", ".venv", "venv", "target")
        return r.walkTopDown().onEnter { it == r || it.name !in skip }.filter { it.isDirectory && it != r }.take(max)
            .map { it.relativeTo(r).invariantSeparatorsPath }.toList()
    }
}
