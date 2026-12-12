package com.pocketagent.app.service

import android.content.Context
import androidx.work.*
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.agent.ScheduleLog
import com.pocketagent.app.agent.ScheduledTask
import com.pocketagent.app.agent.Schedules
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * v1.4 batch 3: WorkManager side of scheduled tasks. Each enabled task has one unique one-time work request
 * ("pa-schedule-<id>") with the delay until its next run and the task's constraints (battery not low, a network — Wi-Fi
 * only when asked — and charging when asked). When it fires, [ScheduleWorker] puts the prompt into the background-run
 * queue (the finished-task notification opens the chat), logs the outcome and enqueues the next run. One-time requests
 * (not periodic work) so a daily time stays on the wall clock across DST changes.
 */
object ScheduleWork {
    const val TAG = "pa-schedule"
    const val KEY_ID = "scheduleId"

    fun uniqueName(id: String) = "pa-schedule-$id"

    fun constraints(t: ScheduledTask): Constraints = Constraints.Builder()
        .setRequiredNetworkType(if (t.unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresBatteryNotLow(true)
        .setRequiresCharging(t.requiresCharging)
        .build()

    /** The request for [t]'s next run after [now], or null when it has none (disabled, past one-off). */
    fun request(t: ScheduledTask, now: Long): OneTimeWorkRequest? {
        val next = Schedules.next(t, now) ?: return null
        return OneTimeWorkRequestBuilder<ScheduleWorker>()
            .setInitialDelay((next - now).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setConstraints(constraints(t))
            .setInputData(workDataOf(KEY_ID to t.id))
            .addTag(TAG).addTag("$TAG:${t.id}")
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
            .build()
    }

    /** (Re)schedules [t] (REPLACE), or cancels its work when it has no next run. Returns the next run time or null. */
    fun sync(c: Context, t: ScheduledTask, now: Long = System.currentTimeMillis()): Long? {
        val wm = WorkManager.getInstance(c)
        val req = request(t, now)
        if (req == null) { wm.cancelUniqueWork(uniqueName(t.id)); return null }
        wm.enqueueUniqueWork(uniqueName(t.id), ExistingWorkPolicy.REPLACE, req)
        return Schedules.next(t, now)
    }

    fun cancel(c: Context, id: String) { WorkManager.getInstance(c).cancelUniqueWork(uniqueName(id)) }
}

class ScheduleWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = PocketAgentApp.instance
        val store = app.agent.schedules
        val id = inputData.getString(ScheduleWork.KEY_ID) ?: return Result.success()
        val t = store.get(id) ?: return Result.success()
        if (!t.enabled) return Result.success()
        val now = System.currentTimeMillis()
        val entry = try {
            if (!app.projects.dir(t.project).isDirectory) ScheduleLog(now, false, "project “${t.project}” not found")
            else {
                val chatId = app.agent.enqueueBackground(t.project, t.prompt, t.mode, scheduleId = t.id)
                ScheduleLog(now, true, "queued", chatId)
            }
        } catch (e: Exception) {
            com.pocketagent.app.util.AppErrors.log("scheduled task ${t.id}", e)
            ScheduleLog(now, false, (e.message ?: e.javaClass.simpleName).take(300))
        }
        val updated = store.update(id) { Schedules.afterRun(it, now, entry) } ?: return Result.success()
        ScheduleWork.sync(applicationContext, updated, now + 1000)
        // keep the process alive while the queued run works (best effort, under WorkManager's 10-minute limit)
        entry.chatId?.let { cid ->
            val until = System.currentTimeMillis() + 9 * 60_000L
            while (System.currentTimeMillis() < until && app.agent.isQueuedOrRunning(cid)) delay(5_000)
        }
        return Result.success()
    }
}
