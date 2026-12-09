package com.pocketagent.app.service

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.pocketagent.app.MainActivity
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.data.ChatEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

/**
 * Foreground service (type dataSync) that keeps the process alive while agent runs / background tasks are active.
 * Shows progress and a Stop action; stops itself when nothing is running.
 */
class AgentService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        val n = build(getString(R.string.notif_running), "")
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(ID_PROGRESS, n)
        } catch (e: Exception) { stopSelf(); return }
        val agent = PocketAgentApp.instance.agent
        scope.launch {
            var emptySince = 0L
            combine(agent.running, agent.status, agent.subagents) { r, s, sub -> Triple(r, s, sub) }.collect { (r, s, sub) ->
                if (r.isEmpty()) {
                    emptySince = System.currentTimeMillis()
                    delay(1500)
                    if (agent.running.value.isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                    return@collect
                }
                val dao = PocketAgentApp.instance.db.chatDao()
                val titles = r.mapNotNull { id -> dao.chat(id)?.let { c -> c.title.ifBlank { getString(R.string.new_chat) } + " · " + (s[id] ?: "…") + (sub[id]?.count { it.state == "running" }?.takeIf { it > 0 }?.let { " · 🤖×$it" } ?: "") } }
                val title = getString(R.string.notif_tasks, r.size)
                NotificationManagerCompat.from(this@AgentService).let { nm ->
                    if (canNotify(this@AgentService)) nm.notify(ID_PROGRESS, build(title, titles.joinToString("\n")))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) PocketAgentApp.instance.agent.stopAll()
        return START_NOT_STICKY
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun build(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title).setContentText(text.lineSequence().firstOrNull() ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true).setOnlyAlertOnce(true).setProgress(0, 0, true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop), stop)
            .build()
    }

    companion object {
        const val CH_PROGRESS = "agent_progress"
        const val CH_DONE = "agent_done"
        const val ID_PROGRESS = 42
        const val ACTION_STOP = "com.pocketagent.app.STOP_ALL"

        fun canNotify(c: Context) = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        fun ensureChannels(c: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, c.getString(R.string.notif_channel_progress), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_DONE, c.getString(R.string.notif_channel_done), NotificationManager.IMPORTANCE_DEFAULT))
        }

        fun ensureStarted(c: Context) {
            try { ContextCompat.startForegroundService(c, Intent(c, AgentService::class.java)) } catch (_: Exception) { /* background start restriction: run continues in-process */ }
        }

        fun notifyFinished(c: Context, chat: ChatEntity, outcome: String, summary: String) {
            if (!canNotify(c)) return
            ensureChannels(c)
            val open = PendingIntent.getActivity(c, chat.id.toInt(), Intent(c, MainActivity::class.java).putExtra("chatId", chat.id)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val icon = when (outcome) { "done" -> "✅"; "stopped" -> "⏹"; else -> "⚠" }
            val n = NotificationCompat.Builder(c, CH_DONE).setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("$icon ${chat.title.ifBlank { c.getString(R.string.new_chat) }}")
                .setContentText(summary.ifBlank { c.getString(R.string.notif_done) })
                .setStyle(NotificationCompat.BigTextStyle().bigText(summary.ifBlank { c.getString(R.string.notif_done) }))
                .setAutoCancel(true).setContentIntent(open).build()
            try { NotificationManagerCompat.from(c).notify(1000 + chat.id.toInt(), n) } catch (_: SecurityException) {}
        }

        /** When the app is in the background and the agent waits for approval. */
        fun notifyAttention(c: Context, what: String) {
            if (PocketAgentApp.instance.agent.appInForeground || !canNotify(c)) return
            ensureChannels(c)
            val open = PendingIntent.getActivity(c, 7, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            val n = NotificationCompat.Builder(c, CH_DONE).setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(c.getString(R.string.status_awaiting)).setContentText(what).setAutoCancel(true).setContentIntent(open).build()
            try { NotificationManagerCompat.from(c).notify(99, n) } catch (_: SecurityException) {}
        }
    }
}
