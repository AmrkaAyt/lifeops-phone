package kz.lifeops.phone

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Optional network sync over the home network, for when a server address is
 * set in the app and the phone is paired. The cable route (CableSyncReceiver)
 * does not use this.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val settings = Settings(applicationContext)
        if (!settings.isConfigured) return@withContext Result.success()
        val client = ServerClient(settings.serverUrl, settings.deviceKey, settings.deviceId, pushContext = Syncer.pushContext(applicationContext))
        try {
            Syncer(applicationContext, client).run("сеть")
            Result.success()
        } catch (error: ServerException) {
            if (error.retryable) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val ONE_SHOT = "lifeops-sync-now"
        private const val PERIODIC = "lifeops-sync-periodic"

        private val network = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        /** Ask for a send soon, if network sync is set up. Calls while one is pending collapse into it. */
        fun kickIfConfigured(context: Context) {
            if (!Settings(context).isConfigured) return
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(network)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.KEEP, request)
        }

        fun schedulePeriodic(context: Context) {
            val manager = WorkManager.getInstance(context)
            if (!Settings(context).isConfigured) {
                manager.cancelUniqueWork(PERIODIC)
                return
            }
            val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(network)
                .build()
            manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
