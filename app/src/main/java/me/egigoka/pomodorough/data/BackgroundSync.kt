package me.egigoka.pomodorough.data

import android.content.Context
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
import kotlinx.coroutines.CancellationException
import me.egigoka.pomodorough.PomodoroughApplication
import me.egigoka.pomodorough.crash.CrashReporter

internal const val PERIODIC_SYNC_WORK_NAME = "pomodorough_sync_periodic"
internal const val IMMEDIATE_SYNC_WORK_NAME = "pomodorough_sync_wake"

class BackgroundSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? PomodoroughApplication ?: return Result.success()
        return try {
            if (app.timerRepository.performBackgroundSync()) Result.success() else Result.retry()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            CrashReporter.report(error)
            Result.retry()
        }
    }
}

object BackgroundSyncScheduler {
    private fun connectedConstraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    fun schedulePeriodic(context: Context) {
        val manager = workManagerOrNull(context) ?: return
        // Initial delay avoids launching a background worker immediately on cold start or during test teardown.
        val request = PeriodicWorkRequestBuilder<BackgroundSyncWorker>(15, TimeUnit.MINUTES)
            .setInitialDelay(15, TimeUnit.MINUTES)
            .setConstraints(connectedConstraints())
            .build()
        manager.enqueueUniquePeriodicWork(
            PERIODIC_SYNC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun enqueueImmediateWake(context: Context) {
        val manager = workManagerOrNull(context) ?: return
        // Standard OneTimeWorkRequest runs promptly on API 26-36 without requiring ForegroundInfo on API 26-30.
        val request = OneTimeWorkRequestBuilder<BackgroundSyncWorker>()
            .setConstraints(connectedConstraints())
            .build()
        manager.enqueueUniqueWork(
            IMMEDIATE_SYNC_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun handleSilentPushPayload(context: Context, payload: Map<String, String>): Boolean {
        if (payload["type"] != "sync_v2_head") return false
        enqueueImmediateWake(context)
        return true
    }

    private fun workManagerOrNull(context: Context): WorkManager? = try {
        WorkManager.getInstance(context)
    } catch (_: IllegalStateException) {
        // expected-silent: WorkManager is uninitialized in JVM/Robolectric test hosts.
        null
    }
}
