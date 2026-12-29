package kz.lifeops.phone

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Where [HealthSync] reports the weight records it reads, beside the collected log. [WeightIntake] is the real one. */
interface WeightLog {
    /** Records as Health Connect has them now, new or changed; repeats are harmless. */
    fun take(items: List<HealthItem>)

    /** Ids Health Connect reported gone, of any type. */
    fun deleted(hcIds: Collection<String>)

    /** All weight records a full read gave: one the phone holds from the same time on and not among them is gone. */
    fun complete(items: List<HealthItem>)
}

/** How a scale's weight becomes a body measurement, and which weight is a morning's. Pure. */
object ScaleWeights {
    private const val NOON = 12

    /** A new measurement; [moments] settles its moment among its day's others. Null for a record without a number. */
    fun measurement(item: HealthItem, zone: ZoneId, nowMillis: Long): BodyMeasurement? = item.value?.let { value -> BodyMeasurement(
        id = UUID.randomUUID().toString(),
        kind = MeasureKind.WEIGHT,
        value = value,
        moment = MeasureMoment.OTHER,
        measuredAtMillis = item.startMillis,
        localDate = date(item.startMillis, zone),
        workoutId = null,
        updatedAtMillis = nowMillis,
        source = item.writer,
        sourceKey = item.hcId,
        sourceVersion = item.lastModifiedMillis,
    ) }

    fun date(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

    /** The scales' weights with their moments: each day's first, when before noon, is `morning`; any other is `other`. */
    fun moments(weights: List<BodyMeasurement>, zone: ZoneId): List<BodyMeasurement> =
        weights.groupBy { it.localDate }.values.flatMap { day ->
            day.sortedWith(compareBy({ it.measuredAtMillis }, { it.sourceKey })).mapIndexed { index, item ->
                val morning = index == 0 && Instant.ofEpochMilli(item.measuredAtMillis).atZone(zone).hour < NOON
                item.copy(moment = if (morning) MeasureMoment.MORNING else MeasureMoment.OTHER)
            }
        }

    /** The weight a morning shows, of one day's measurements: the scale's when there is one, else the one typed last. */
    fun morning(day: List<BodyMeasurement>): BodyMeasurement? =
        day.filter { it.kind == MeasureKind.WEIGHT && it.moment == MeasureMoment.MORNING }
            .maxWithOrNull(compareBy({ !it.manual }, { it.measuredAtMillis }))

    /** The measurements of the records the phone still holds, given in the order they were collected: the last version of each, without the deleted. */
    fun held(records: List<CollectedRecord>, zone: ZoneId, nowMillis: Long): List<BodyMeasurement> {
        val items = linkedMapOf<String, HealthItem>()
        records.forEach { record ->
            HealthWire.deletedId(record)?.let(items::remove)
            HealthWire.weight(record)?.let { if (it.lastModifiedMillis >= (items[it.hcId]?.lastModifiedMillis ?: 0)) items[it.hcId] = it }
        }
        return moments(items.values.mapNotNull { measurement(it, zone, nowMillis) }, zone)
    }

    /** Gives the scales' weights of [date] their moments again, after one of them came, changed or went. */
    fun settle(store: TrainingStore, date: LocalDate, zone: ZoneId, nowMillis: Long) {
        val before = store.measurements(date, date, MeasureKind.WEIGHT).filter { !it.manual }
        val moments = before.associate { it.id to it.moment }
        moments(before, zone).filter { it.moment != moments[it.id] }.forEach { store.editMeasurement(it, nowMillis) }
    }
}

/**
 * Keeps the body measurements in step with Health Connect's weight records,
 * one for each, known by the record's id. A record is applied when it is newer
 * than the version applied before, so a second read changes nothing and the
 * owner's own correction stands until the record changes. A measurement the
 * owner deleted stays deleted; one deleted because its record went comes back
 * with the record.
 */
class WeightIntake(
    private val store: TrainingStore,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Long = System::currentTimeMillis,
) : WeightLog {

    override fun take(items: List<HealthItem>) = synchronized(Training.LOCK) {
        val zone = zone()
        val now = clock()
        val touched = mutableSetOf<LocalDate>()
        val fresh = mutableListOf<BodyMeasurement>()
        items.filter { it.type == HealthType.WEIGHT }.forEach { item ->
            val read = ScaleWeights.measurement(item, zone, now) ?: return@forEach
            // Also of a known record: a read cut off here may have left the day unsettled.
            touched += read.localDate
            val known = store.measurementFrom(item.hcId)
            when {
                known == null -> fresh += read
                known.sourceVersion != null && (known.deleted || known.sourceVersion >= item.lastModifiedMillis) -> Unit
                else -> {
                    touched += known.localDate
                    store.editMeasurement(read.copy(id = known.id, moment = known.moment, updatedAtMillis = known.updatedAtMillis), now)
                }
            }
        }
        if (fresh.isNotEmpty()) store.saveMeasurements(ScaleWeights.moments(fresh, zone))
        touched.forEach { ScaleWeights.settle(store, it, zone, now) }
    }

    override fun deleted(hcIds: Collection<String>) = synchronized(Training.LOCK) {
        hcIds.mapNotNull(store::measurementFrom).forEach(::remove)
    }

    override fun complete(items: List<HealthItem>) = synchronized(Training.LOCK) {
        // Older ones may only be out of reach: without the history permission a read goes back 30 days.
        val from = items.minOfOrNull { it.startMillis } ?: return@synchronized
        val read = items.mapTo(mutableSetOf()) { it.hcId }
        store.measurements(ScaleWeights.date(from, zone()), ScaleWeights.date(clock(), zone()).plusDays(1), MeasureKind.WEIGHT)
            .filter { !it.manual && it.measuredAtMillis >= from && it.sourceKey !in read }.forEach(::remove)
    }

    private fun remove(item: BodyMeasurement) {
        val now = clock()
        if (!item.deleted || item.sourceVersion != null) store.editMeasurement(item.copy(deleted = true, sourceVersion = null), now)
        ScaleWeights.settle(store, item.localDate, zone(), now)
    }
}
