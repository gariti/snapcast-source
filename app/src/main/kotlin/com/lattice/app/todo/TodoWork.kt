package com.lattice.app.todo

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * The refreshes nobody asks for, on WorkManager so Android batches them with
 * everything else (no alarms, no wakelocks of our own, no loop):
 *
 *  - every 15 min (the floor) while a widget is on the home screen, only
 *    with a network;
 *  - once, as soon as a network is up, after a refresh or a send failed
 *    (the queue replays "when home-services answers"). Retries back off
 *    exponentially from 30 s if the network is up but home-services is not.
 */
class TodoSyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        TodoStore.init(applicationContext)
        val periodic = tags.contains(TodoWork.PERIODIC)
        val ok = TodoStore.sync(clearStruck = true)
        return when {
            ok -> Result.success()
            // The periodic one just waits for its next turn; the one-shot retries with backoff.
            periodic -> Result.success()
            runAttemptCount < 8 -> Result.retry()
            else -> Result.success()
        }
    }
}

object TodoWork {
    const val PERIODIC = "todo-periodic"
    private const val ONLINE = "todo-when-online"

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** A widget is placed: refresh every 15 min (kept if already scheduled). */
    fun schedulePeriodic(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<TodoSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(network).addTag(PERIODIC).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** The last widget is gone: no more periodic refreshes. */
    fun cancelPeriodic(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(PERIODIC)
    }

    /** home-services did not answer: try again once a network is up. One at a time (KEEP). */
    fun whenOnline(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<TodoSyncWorker>()
            .setConstraints(network)
            .setInitialDelay(5, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(ONLINE, ExistingWorkPolicy.KEEP, req)
    }
}
