package kz.lifeops.phone

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Reads Health Connect into collected records (ADR-0012): every hour in the
 * background, and once when the app opens. No foreground service; the
 * records go to the full node at the next sync. Does nothing until the owner
 * allows reading in Settings → «Здоровье».
 */
class HealthWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val settings = Settings(applicationContext)
        if (HealthConnect.availability(applicationContext) != HealthConnect.Availability.AVAILABLE) return@withContext Result.success()
        val store = Store.get(applicationContext)
        val sync = HealthSync(HealthConnectSource(applicationContext), store, store, WeightIntake(store))
        if (inputData.getBoolean(KEY_RESTART, false)) sync.restart()
        val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        try {
            val run = sync.run()
            settings.healthStatus = when {
                run.types.isEmpty() -> "$stamp: нет разрешений"
                else -> buildString {
                    append(stamp)
                    append(if (run.full) ": прочитана вся история" else ": прочитаны изменения")
                    append("; записей ${run.records}, часов шагов ${run.stepHours}, удалений ${run.deletions}")
                }
            }
            if (run.records + run.stepHours + run.deletions > 0) SyncWorker.kickIfConfigured(applicationContext)
            Result.success()
        } catch (error: SecurityException) {
            // A permission withdrawn, or reading in the background not allowed.
            settings.healthStatus = "$stamp: Health Connect не дал прочитать (${error.javaClass.simpleName})"
            Result.success()
        } catch (error: Exception) {
            settings.healthStatus = "$stamp: ошибка чтения (${error.javaClass.simpleName})"
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC = "lifeops-health-periodic"
        private const val ONE_SHOT = "lifeops-health-now"
        private const val KEY_RESTART = "restart"

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<HealthWorker>(1, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** Reads now; [restart] forgets the token first, so all history is read again. */
        fun runNow(context: Context, restart: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<HealthWorker>()
                .setInputData(androidx.work.workDataOf(KEY_RESTART to restart))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT, if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
        }
    }
}
