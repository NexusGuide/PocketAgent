package com.pocketagent.app.service

import android.Manifest
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.work.*
import com.pocketagent.app.MainActivity
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.agent.Approval
import com.pocketagent.app.data.ChatEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import java.util.concurrent.TimeUnit

/**
 * Foreground service (type dataSync) that keeps the process alive while agent runs are active.
 * Its ongoing notification shows the current step of each run (e.g. "$ npm test", "Editing app.kt") with Stop and Reply.
 * START_STICKY: if the system kills the process, Android restarts the service and the app resumes saved tasks.
 */
class AgentService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + com.pocketagent.app.util.AppErrors.handler)

    override fun onBind(intent: Intent?): IBinder? = null

    @Volatile private var lastStartId = 0
    @Volatile private var foreground = false

    /**
     * v1.2 hotfix: every startForegroundService() must be answered by startForeground() within a few seconds, otherwise
     * Android kills the app (ForegroundServiceDidNotStartInTimeException) — so it is called on every start request, and
     * the service only stops itself for the newest request (stopSelfResult) so a stop never races a new start.
     */
    private fun goForeground(): Boolean = try {
        val n = build(getString(R.string.notif_running), "", null)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID_PROGRESS, n)
        foreground = true; true
    } catch (e: Exception) { com.pocketagent.app.util.AppErrors.log("AgentService.startForeground", e); false }

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        goForeground()
        val agent = PocketAgentApp.instance.agent
        scope.launch {
            // v1.3.4 (EXEC-16): Terminal-tab and keep_running commands (ExecManager runs) keep the service too
            combine(combine(agent.running, agent.status, agent.statusArgs, agent.liveCommand, agent.stepNo) { r, s, a, lc, st -> listOf(r, s, a, lc, st) },
                agent.exec.runs) { a, b -> listOf(a, b) }.collect {
                try { update(agent) } catch (e: CancellationException) { throw e } catch (e: Exception) { com.pocketagent.app.util.AppErrors.log("AgentService.update", e) }
            }
        }
    }

    private suspend fun update(agent: com.pocketagent.app.agent.AgentManager) {
                val r = agent.running.value
                val cmds = agent.exec.running()
                if (r.isEmpty() && cmds.isNotEmpty()) {
                    val text = cmds.joinToString("\n") { it.cmd.lineSequence().first().take(80) }
                    if (canNotify(this@AgentService)) try {
                        NotificationManagerCompat.from(this@AgentService).notify(ID_PROGRESS, build(resources.getQuantityString(R.plurals.notif_commands_running, cmds.size, cmds.size), text, null))
                    } catch (_: SecurityException) {}
                    return
                }
                if (r.isEmpty()) {
                    delay(2500)
                    // saved tasks are being resumed: give them a moment, then stop anyway (never a stuck notification)
                    if (agent.running.value.isEmpty() && agent.hasActiveTasks()) delay(10_000)
                    if (agent.running.value.isEmpty() && agent.exec.running().isEmpty()) {
                        val id = lastStartId
                        if (stopSelfResult(id)) { stopForeground(STOP_FOREGROUND_REMOVE); foreground = false }
                    }
                    return
                }
                val dao = PocketAgentApp.instance.db.chatDao()
                val words = words(this@AgentService)
                val lines = r.mapNotNull { id ->
                    dao.chat(id)?.let { c ->
                        val step = NotifText.step(agent.status.value[id], agent.statusArgs.value[id], words, agent.liveCommand.value[id]?.cmd)
                        val n = agent.stepNo.value[id]?.let { " · " + getString(R.string.notif_step_n, it) } ?: ""
                        Triple(c, step, n)
                    }
                }
                val single = lines.singleOrNull()
                val title = single?.first?.title?.ifBlank { getString(R.string.new_chat) } ?: getString(R.string.notif_tasks, r.size)
                val text = if (single != null) single.second + single.third else lines.joinToString("\n") { (c, s, n) -> c.title.ifBlank { getString(R.string.new_chat) } + " — " + s + n }
                // POST_NOTIFICATIONS can be revoked between the check and the call → SecurityException (lint MissingPermission)
                if (canNotify(this@AgentService)) try { NotificationManagerCompat.from(this@AgentService).notify(ID_PROGRESS, build(title, text, single?.first?.id)) } catch (_: SecurityException) {}
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        goForeground()
        if (intent?.action == ACTION_STOP) PocketAgentApp.instance.agent.stopAll()
        // restarted by the system after the process died: continue saved tasks
        if (intent == null) PocketAgentApp.instance.agent.resumeNow()
        return START_STICKY
    }

    /** Swiped away from recents: the run keeps going in this service; make sure a resume check is scheduled. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (PocketAgentApp.instance.agent.hasActiveTasks()) ResumeWorker.schedule(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    /**
     * v1.3.4 (EXEC-17, targetSdk 35): Android 15 limits dataSync foreground services to ~6 h a day and then calls this; the
     * service must stop within seconds or the app is killed. Running agents keep going until the process is reclaimed and
     * resume from their saved step (ResumeWorker).
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        com.pocketagent.app.util.AppErrors.log("AgentService.onTimeout", IllegalStateException("dataSync time limit reached (type $fgsType)"))
        if (PocketAgentApp.instance.agent.hasActiveTasks()) ResumeWorker.schedule(this)
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        foreground = false
        stopSelf()
    }

    private fun build(title: String, text: String, chatId: Long?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { if (chatId != null) putExtra("chatId", chatId) }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title).setContentText(text.lineSequence().firstOrNull() ?: "")
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true).setOnlyAlertOnce(true).setProgress(0, 0, true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop), stop)
        if (chatId != null) b.addAction(replyAction(this, chatId))
        return b.build()
    }

    companion object {
        const val CH_PROGRESS = "agent_progress"
        const val CH_DONE = "agent_done"
        const val CH_APPROVAL = "agent_approval"
        const val ID_PROGRESS = 42
        const val ACTION_STOP = "com.pocketagent.app.STOP_ALL"
        const val KEY_REPLY = "reply_text"

        fun canNotify(c: Context) = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        fun ensureChannels(c: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, c.getString(R.string.notif_channel_progress), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_DONE, c.getString(R.string.notif_channel_done), NotificationManager.IMPORTANCE_DEFAULT))
            nm.createNotificationChannel(NotificationChannel(CH_APPROVAL, c.getString(R.string.notif_channel_approval), NotificationManager.IMPORTANCE_HIGH))
        }

        fun words(c: Context) = NotifText.Words(
            thinking = c.getString(R.string.status_thinking), running = c.getString(R.string.notif_running_cmd),
            editing = c.getString(R.string.notif_editing), reading = c.getString(R.string.notif_reading), searching = c.getString(R.string.notif_searching),
            awaitingApproval = c.getString(R.string.status_awaiting), awaitingConnection = c.getString(R.string.status_awaiting_connection),
            subagents = c.getString(R.string.status_subagents), compacting = c.getString(R.string.status_compacting),
            waitingNetwork = c.getString(R.string.status_waiting_network), retrying = c.getString(R.string.status_retrying),
        )

        /** Returns false when Android refused to start the service (background-start limits). */
        fun ensureStarted(c: Context): Boolean = try { ContextCompat.startForegroundService(c, Intent(c, AgentService::class.java)); true } catch (e: Throwable) { com.pocketagent.app.util.AppErrors.log("AgentService.ensureStarted", e); false }

        private fun replyAction(c: Context, chatId: Long): NotificationCompat.Action {
            val ri = RemoteInput.Builder(KEY_REPLY).setLabel(c.getString(R.string.notif_reply_hint)).build()
            val pi = PendingIntent.getBroadcast(c, (3000 + chatId).toInt(), Intent(c, NotificationActionReceiver::class.java)
                .setAction(NotificationActionReceiver.ACTION_REPLY).putExtra("chatId", chatId),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
            return NotificationCompat.Action.Builder(0, c.getString(R.string.notif_reply), pi).addRemoteInput(ri).setAllowGeneratedReplies(false).build()
        }

        fun finishId(chatId: Long) = 1000 + chatId.toInt()

        fun notifyFinished(c: Context, chat: ChatEntity, outcome: String, summary: String, changedFiles: Int = 0) {
            if (!canNotify(c)) return
            ensureChannels(c)
            val open = PendingIntent.getActivity(c, chat.id.toInt(), Intent(c, MainActivity::class.java).putExtra("chatId", chat.id)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val icon = when (outcome) { "done" -> "✅"; "stopped" -> "⏹"; else -> "⚠" }
            val body = NotifText.finishBody(summary, changedFiles, { n -> c.resources.getQuantityString(R.plurals.notif_files_changed, n, n) }, c.getString(R.string.notif_done))
            val n = NotificationCompat.Builder(c, CH_DONE).setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("$icon ${chat.title.ifBlank { c.getString(R.string.new_chat) }}")
                .setContentText(body.lineSequence().first())
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .addAction(replyAction(c, chat.id))
                .setAutoCancel(true).setContentIntent(open).build()
            try { NotificationManagerCompat.from(c).notify(finishId(chat.id), n) } catch (_: SecurityException) {}
        }

        private fun approvalId(a: Approval) = when {
            a.messageId != null -> 2000 + a.messageId.toInt()
            a.key.startsWith("confirm:") -> 1000 + ((a.key.substringAfter(':').toLongOrNull() ?: 0L) % 900).toInt()   // v1.3.4: one per pending approval
            else -> 99
        }

        /** An approval request with Approve / Deny buttons (shown only while the app is in the background). */
        fun notifyApproval(c: Context, a: Approval) {
            if (PocketAgentApp.instance.agent.appInForeground || !canNotify(c)) return
            ensureChannels(c)
            val id = approvalId(a)
            fun action(ok: Boolean) = PendingIntent.getBroadcast(c, id * 2 + (if (ok) 1 else 0), Intent(c, NotificationActionReceiver::class.java)
                .setAction(if (ok) NotificationActionReceiver.ACTION_APPROVE else NotificationActionReceiver.ACTION_DENY)
                .putExtra("key", a.key).putExtra("messageId", a.messageId ?: -1L).putExtra("notifId", id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val open = PendingIntent.getActivity(c, 100_000 + id, Intent(c, MainActivity::class.java).apply { a.chatId?.let { putExtra("chatId", it) } }
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val title = if (a.key == "change") c.getString(R.string.notif_approve_change, a.title) else c.getString(R.string.status_awaiting) + " · " + a.title
            val n = NotificationCompat.Builder(c, CH_APPROVAL).setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title).setContentText(a.detail.lineSequence().firstOrNull() ?: "")
                .setStyle(NotificationCompat.BigTextStyle().bigText(a.detail))
                .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_REMINDER)
                .addAction(0, c.getString(R.string.notif_approve), action(true))
                .addAction(0, c.getString(R.string.notif_deny), action(false))
                .setAutoCancel(true).setContentIntent(open).build()
            try { NotificationManagerCompat.from(c).notify(id, n) } catch (_: SecurityException) {}
        }

        /** The agent waits for the user (e.g. a connection card) while the app is in the background. */
        fun notifyAttention(c: Context, what: String) {
            if (PocketAgentApp.instance.agent.appInForeground || !canNotify(c)) return
            ensureChannels(c)
            val open = PendingIntent.getActivity(c, 99_999, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(c, CH_APPROVAL).setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(c.getString(R.string.status_awaiting_connection)).setContentText(what).setAutoCancel(true).setContentIntent(open).build()
            try { NotificationManagerCompat.from(c).notify(98, n) } catch (_: SecurityException) {}
        }

        fun cancelApproval(c: Context, a: Approval) { NotificationManagerCompat.from(c).cancel(approvalId(a)) }

        private fun questionId(messageId: Long) = 5000 + (messageId % 4000).toInt()

        /** v1.4 ask_user: "ایجنت یک سؤال دارد" with the question; tapping opens the chat (answered there with one tap). */
        fun notifyQuestion(c: Context, chatId: Long, messageId: Long, question: String) {
            if (!canNotify(c)) return
            ensureChannels(c)
            val id = questionId(messageId)
            val open = PendingIntent.getActivity(c, 200_000 + id, Intent(c, MainActivity::class.java).putExtra("chatId", chatId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(c, CH_APPROVAL).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(c.getString(R.string.ask_notif_title)).setContentText(question.lineSequence().firstOrNull() ?: "")
                .setStyle(NotificationCompat.BigTextStyle().bigText(question))
                .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true).setContentIntent(open).build()
            try { NotificationManagerCompat.from(c).notify(id, n) } catch (_: SecurityException) {}
        }

        fun cancelQuestion(c: Context, messageId: Long) { runCatching { NotificationManagerCompat.from(c).cancel(questionId(messageId)) } }
    }
}

/** Approve / Deny / Reply buttons of the agent's notifications. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val agent = PocketAgentApp.instance.agent
        when (intent.action) {
            ACTION_APPROVE, ACTION_DENY -> {
                val mid = intent.getLongExtra("messageId", -1L).takeIf { it > 0 }
                agent.answerApproval(intent.getStringExtra("key") ?: "change", mid, intent.action == ACTION_APPROVE)
                NotificationManagerCompat.from(context).cancel(intent.getIntExtra("notifId", 99))
            }
            ACTION_REPLY -> {
                val chatId = intent.getLongExtra("chatId", -1L)
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(AgentService.KEY_REPLY)?.toString()
                if (chatId > 0 && !text.isNullOrBlank()) {
                    agent.replyFromNotification(chatId, text)
                    // confirm in place (otherwise the reply field keeps spinning) and drop the finish notification
                    NotificationManagerCompat.from(context).cancel(AgentService.finishId(chatId))
                    android.widget.Toast.makeText(context, R.string.notif_reply_sent, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    companion object {
        const val ACTION_APPROVE = "com.pocketagent.app.APPROVE"
        const val ACTION_DENY = "com.pocketagent.app.DENY"
        const val ACTION_REPLY = "com.pocketagent.app.REPLY"
    }
}

/**
 * Backup for resuming: a WorkManager job that checks for saved tasks that are not running (process was killed and the
 * service was not restarted, e.g. MIUI) and continues them. Re-schedules itself while tasks remain.
 */
class ResumeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val agent = PocketAgentApp.instance.agent
        if (!agent.hasActiveTasks()) return Result.success()
        agent.resumeNow()
        delay(3000)
        if (agent.hasActiveTasks()) { AgentService.ensureStarted(applicationContext); schedule(applicationContext, replace = true) }
        return Result.success()
    }

    companion object {
        private const val NAME = "pocketagent-resume"
        fun schedule(c: Context, replace: Boolean = false) {
            runCatching {
                WorkManager.getInstance(c).enqueueUniqueWork(NAME, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<ResumeWorker>().setInitialDelay(2, TimeUnit.MINUTES).build())
            }
        }
    }
}
