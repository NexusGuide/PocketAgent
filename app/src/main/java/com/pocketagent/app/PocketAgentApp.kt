package com.pocketagent.app

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import com.pocketagent.app.agent.AgentManager
import com.pocketagent.app.agent.Checkpoints
import com.pocketagent.app.agent.MemoryStore
import com.pocketagent.app.agent.SkillRepo
import com.pocketagent.app.data.AppDatabase
import com.pocketagent.app.data.SecureStore
import com.pocketagent.app.data.SettingsStore
import com.pocketagent.app.index.IndexManager
import com.pocketagent.app.mcp.McpManager
import com.pocketagent.app.service.AgentService
import com.pocketagent.app.termux.TermuxRunner
import com.pocketagent.app.workspace.ProjectRepo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PocketAgentApp : Application() {
    lateinit var settings: SettingsStore; private set
    lateinit var secure: SecureStore; private set
    lateinit var db: AppDatabase; private set
    lateinit var projects: ProjectRepo; private set
    lateinit var agent: AgentManager; private set
    lateinit var mcp: McpManager; private set
    lateinit var termux: TermuxRunner; private set
    lateinit var exec: com.pocketagent.app.exec.ExecManager; private set
    lateinit var indexes: IndexManager; private set

    val crashDir: File get() = File(filesDir, "crash").apply { mkdirs() }

    override fun onCreate() {
        super.onCreate()
        installCrashHandler()
        // JGit reads ~/.gitconfig; give it a writable home on Android.
        System.setProperty("user.home", filesDir.absolutePath)
        // Disable JGit auto-gc: GC's pid lock uses java.lang.management, which does not exist on Android.
        File(filesDir, ".gitconfig").let { f ->
            if (!f.exists()) runCatching { f.writeText("[gc]\n\tauto = 0\n\tautopacklimit = 0\n[core]\n\tautocrlf = false\n") }
        }
        instance = this
        settings = SettingsStore(this)
        com.pocketagent.app.util.Connectivity.init(this)
        settings.state.value.let { com.pocketagent.app.llm.Http.configure(it.netConnectTimeout, it.netReadTimeout) }
        secure = SecureStore(this)
        db = AppDatabase.build(this)
        projects = ProjectRepo(this, settings)
        mcp = McpManager(secure)
        termux = TermuxRunner(this)
        exec = com.pocketagent.app.exec.ExecManager(this, settings, projects, termux)
        indexes = IndexManager(this, settings, secure)
        agent = AgentManager(this, db.chatDao(), settings, secure, projects, termux, exec, mcp,
            SkillRepo(File(filesDir, "skills")), MemoryStore(File(filesDir, "memory.md")),
            Checkpoints(File(filesDir, "checkpoints")), indexes)
        AgentService.ensureChannels(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            var started = 0
            override fun onActivityStarted(a: Activity) { started++; agent.appInForeground = true }
            override fun onActivityStopped(a: Activity) { started--; agent.appInForeground = started > 0 }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        agent.pump() // resume queued background tasks; mark interrupted ones
        // v1.4 batch 3: scheduled tasks keep their WorkManager requests (REPLACE with the same next run time)
        runCatching { agent.resyncSchedules() }
    }

    /** Saves uncaught exceptions to filesDir/crash/crash-*.txt (shown on the next launch and in Settings → About), then lets the app die. */
    private fun installCrashHandler() {
        com.pocketagent.app.util.AppErrors.dir = crashDir
        com.pocketagent.app.util.AppErrors.header = "Pocket Agent ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · " +
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { com.pocketagent.app.util.AppErrors.log("thread ${t.name}", e, fatal = true) } catch (_: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }

    companion object { lateinit var instance: PocketAgentApp; private set }
}
