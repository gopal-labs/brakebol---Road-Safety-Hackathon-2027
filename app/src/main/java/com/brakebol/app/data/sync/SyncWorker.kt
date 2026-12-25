package com.brakebol.app.data.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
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
import com.brakebol.app.data.repository.SyncRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Uploads pending passes / votes / jolts / reports and refreshes server spots. Retries with back-off when offline. */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted ctx: Context,
    @Assisted params: WorkerParameters,
    private val sync: SyncRepository,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = when (val o = sync.syncNow()) {
        SyncRepository.Outcome.NoServer -> Result.success()
        is SyncRepository.Outcome.Done -> Result.success()
        is SyncRepository.Outcome.Failed -> if (o.retryable && runAttemptCount < 6) Result.retry() else Result.failure()
    }
}

@Singleton
class SyncScheduler @Inject constructor(@ApplicationContext private val ctx: Context) {
    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Every 6 hours while connected (no-op when no server is set). */
    fun schedulePeriodic() {
        val req = PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("brakebol-sync-periodic", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** After a ride, a vote or a report: sync as soon as there is a network. */
    fun syncSoon() {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("brakebol-sync-now", ExistingWorkPolicy.REPLACE, req)
    }
}
