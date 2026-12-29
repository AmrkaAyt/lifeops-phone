package kz.lifeops.phone

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.provider.Settings as AndroidSettings
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Reads usage events into app sessions, screen-on periods and unlocks
 * (ticket 06) and stores them as collected records. Runs from [UsageWorker]
 * every few hours, so nothing is lost while the app is not opened (Android
 * keeps the events for days), and before each sync. Needs usage access,
 * which the owner grants in system settings; without it, does nothing.
 *
 * Reads only event types, packages and times ([ScreenTime.kindOf]); never
 * activity names, notifications or anything on the screen.
 */
object UsageCollector {
    private const val PREFS = "lifeops_usage"
    private const val CURSOR = "cursor"
    private const val LAST_COUNT = "last_count"
    private const val LAST_AT = "last_at"

    /** Usage access («Доступ к истории использования») granted to this app. */
    fun hasAccess(context: Context): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return if (mode == AppOpsManager.MODE_DEFAULT) {
            context.checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }

    /** The system page where the owner grants usage access. */
    fun accessSettingsIntent(): Intent = Intent(AndroidSettings.ACTION_USAGE_ACCESS_SETTINGS)

    /**
     * Reads the events since the last read and stores what ended. Returns the
     * number of new records; 0 without access. Records first, then the
     * cursor: a read cut off between them is repeated with the same ids,
     * which the store keeps once.
     */
    @Synchronized
    fun collect(context: Context, nowMillis: Long = System.currentTimeMillis()): Int {
        if (!hasAccess(context)) return 0
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cursor = UsageCursor.fromJson(prefs.getString(CURSOR, null))
        val from = ScreenTime.readFrom(cursor, nowMillis)
        val start = cursor?.takeIf { it.readUntilMillis == from } ?: UsageCursor(readUntilMillis = from)
        val events = readEvents(context, from, nowMillis)
        val read = SessionBuilder.build(events, start, nowMillis)
        val store = Store.get(context)
        val stored = ScreenTime.records(read).count { store.collect(it) }
        prefs.edit()
            .putString(CURSOR, read.cursor.toJson())
            .putInt(LAST_COUNT, stored)
            .putLong(LAST_AT, nowMillis)
            .apply()
        return stored
    }

    /** Collects, never throws: a failed read is retried at the next run. */
    fun collectQuietly(context: Context): Int = try {
        collect(context)
    } catch (error: Exception) {
        Log.w("LifeOps", "usage read failed: ${error.javaClass.simpleName}")
        0
    }

    /** When the last read ran and how many records it added; null before the first. */
    fun lastRead(context: Context): Pair<Long, Int>? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(LAST_AT)) return null
        return prefs.getLong(LAST_AT, 0) to prefs.getInt(LAST_COUNT, 0)
    }

    private fun readEvents(context: Context, from: Long, until: Long): List<UsageEvent> {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val events = manager.queryEvents(from, until) ?: return emptyList()
        val out = mutableListOf<UsageEvent>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val kind = ScreenTime.kindOf(event.eventType) ?: continue
            val pkg = if (kind == UsageKind.APP_RESUMED || kind == UsageKind.APP_PAUSED) event.packageName else null
            out += UsageEvent(event.timeStamp, kind, pkg)
        }
        return out
    }
}

/** Reads usage events every few hours, with the app closed too. */
class UsageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        UsageCollector.collectQuietly(applicationContext)
        Result.success()
    }

    companion object {
        private const val PERIODIC = "lifeops-usage-periodic"

        /** Every 3 hours, well within the days Android keeps events. Idempotent. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<UsageWorker>(3, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
