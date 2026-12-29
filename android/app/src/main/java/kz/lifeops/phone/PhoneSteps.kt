package kz.lifeops.phone

import android.content.Context
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.ZoneId

/**
 * [StepsSource] over what the phone keeps from Health Connect
 * (`health_step_hours`). Blocks on Health Connect: off the main thread only.
 */
class PhoneSteps(private val context: Context, private val zone: () -> ZoneId = ZoneId::systemDefault) : StepsSource {
    private val store = Store.get(context)

    /**
     * Reads the changes since the last read, as [HealthWorker] does every
     * hour. The first read is all history and goes to the worker. Cut off
     * after [REFRESH_MILLIS]; the next read takes the same changes again.
     */
    override fun refresh() {
        runCatching {
            if (HealthConnect.availability(context) != HealthConnect.Availability.AVAILABLE) return
            if (store.healthToken() == null) return HealthWorker.runNow(context)
            runBlocking { withTimeoutOrNull(REFRESH_MILLIS) { HealthSync(HealthConnectSource(context), store, store, WeightIntake(store)).run() } }
        }
    }

    override fun steps(from: LocalDate, toInclusive: LocalDate): Map<LocalDate, Steps> {
        if (toInclusive.isBefore(from)) return emptyMap()
        val connected = connected()
        return generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(toInclusive) }.associateWith { day ->
            if (!connected) Steps.NotConnected else StepsDay.total(store.stepHours(millis(day), millis(day.plusDays(1))))?.let { Steps.Known(it) } ?: Steps.Unknown
        }
    }

    private fun millis(day: LocalDate) = day.atStartOfDay(zone()).toInstant().toEpochMilli()

    override fun weightAccess(): WeightAccess {
        val granted = granted()
        return when {
            granted.isEmpty() -> WeightAccess.NOT_CONNECTED
            HealthType.WEIGHT !in granted -> WeightAccess.NOT_ALLOWED
            else -> WeightAccess.READY
        }
    }

    private fun connected(): Boolean = HealthType.STEPS in granted()

    /** The types allowed to be read; empty when Health Connect is not there or does not answer. */
    private fun granted(): Set<HealthType> = runCatching {
        if (HealthConnect.availability(context) != HealthConnect.Availability.AVAILABLE) return emptySet()
        runBlocking { withTimeoutOrNull(REFRESH_MILLIS) { HealthConnectSource(context).grantedTypes() } }.orEmpty()
    }.getOrDefault(emptySet())

    companion object {
        private const val REFRESH_MILLIS = 5_000L

        /** Training over the phone's database, Health Connect and Settings: what the bot and the tab use. */
        fun training(context: Context): Training {
            val app = context.applicationContext
            val settings = Settings(app)
            return Training(
                Store.get(app), PhoneSteps(app), { settings.trainingGoals }, { java.time.ZonedDateTime.now() }, StoredProgramme(Store.get(app)), PhoneWater.water(app),
            )
        }

        /** The edits of the programme, for the tab only: the bot is not given them. */
        fun planEditor(context: Context, training: Training): PlanEditor =
            PlanEditor(Store.get(context), training::earlierExercises, System::currentTimeMillis)
    }
}
