package dev.hawl.routewidget.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/** One widget's fetch, off the receiver that decided it was due. */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val appWidgetId = inputData.getInt(KEY_ID, -1)
        if (appWidgetId == -1) return Result.success()
        val id = runCatching { WidgetRepo.glanceId(applicationContext, appWidgetId) }.getOrNull()
            ?: return Result.success()
        Refresher.refresh(applicationContext, id, inputData.getBoolean(KEY_USER, false))
        return Result.success()
    }

    companion object {
        private const val KEY_ID = "appWidgetId"
        private const val KEY_USER = "user"

        fun enqueue(context: Context, appWidgetId: Int, userInitiated: Boolean) {
            val request = OneTimeWorkRequestBuilder<RefreshWorker>()
                .setInputData(workDataOf(KEY_ID to appWidgetId, KEY_USER to userInitiated))
                .apply { if (userInitiated) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "refresh-$appWidgetId",
                if (userInitiated) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }

    override suspend fun getForegroundInfo() = Notifications.foregroundInfo(applicationContext)
}

/**
 * A 15-minute backstop: keeps route widgets reasonably fresh while the screen
 * is off (one local request to HA), and re-arms the minute ticker in case the
 * system dropped it. Ad-hoc plans are not fetched while the screen is off.
 */
class BackstopWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (WidgetRepo.ids(applicationContext).isEmpty()) {
            Ticker.cancel(applicationContext)
            return Result.success()
        }
        Refresher.onTick(applicationContext, woke = false)
        Ticker.schedule(applicationContext)
        return Result.success()
    }

    companion object {
        private const val NAME = "backstop"

        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<BackstopWorker>(15, TimeUnit.MINUTES).build(),
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
