package kz.lifeops.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.BodyWaterMassRecord
import androidx.health.connect.client.records.BoneMassRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.LeanBodyMassRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Instant
import kotlin.reflect.KClass

/**
 * Health Connect on this phone (ADR-0009). Android 14 and later have it built
 * in; Android 13 and earlier need the Health Connect app from the Play Store.
 * The phone only reads.
 */
object HealthConnect {
    /** The Health Connect app on Android 13 and earlier; the default provider for the client. */
    const val PROVIDER = "com.google.android.apps.healthdata"

    /** Reading all history, not only the 30 days before the permission (Health Connect 2024+). */
    const val READ_HISTORY = "android.permission.health.READ_HEALTH_DATA_HISTORY"

    /** Reading while the app is not on screen, for the hourly job. */
    const val READ_IN_BACKGROUND = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND

    enum class Availability { AVAILABLE, NOT_INSTALLED, UPDATE_REQUIRED }

    fun availability(context: Context): Availability = when (HealthConnectClient.getSdkStatus(context, PROVIDER)) {
        HealthConnectClient.SDK_AVAILABLE -> Availability.AVAILABLE
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> Availability.UPDATE_REQUIRED
        else -> Availability.NOT_INSTALLED
    }

    /** The Play Store page of the Health Connect app (Android 13 and earlier). */
    fun installIntent(): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PROVIDER&url=healthconnect%3A%2F%2Fonboarding"))
            .setPackage("com.android.vending")

    fun client(context: Context): HealthConnectClient = HealthConnectClient.getOrCreate(context, PROVIDER)

    val classes: Map<HealthType, KClass<out Record>> = mapOf(
        HealthType.SLEEP to SleepSessionRecord::class,
        HealthType.STEPS to StepsRecord::class,
        HealthType.WEIGHT to WeightRecord::class,
        HealthType.BODY_FAT to BodyFatRecord::class,
        HealthType.LEAN_BODY_MASS to LeanBodyMassRecord::class,
        HealthType.BONE_MASS to BoneMassRecord::class,
        HealthType.BODY_WATER_MASS to BodyWaterMassRecord::class,
        HealthType.HEART_RATE to HeartRateRecord::class,
        HealthType.RESTING_HEART_RATE to RestingHeartRateRecord::class,
        HealthType.EXERCISE to ExerciseSessionRecord::class,
    )

    /** One read permission per type. */
    val readPermissions: Map<HealthType, String> = classes.mapValues { HealthPermission.getReadPermission(it.value) }

    /** Everything asked in Settings → «Здоровье»: the types, the history and the background. */
    val allPermissions: Set<String> get() = readPermissions.values.toSet() + READ_HISTORY + READ_IN_BACKGROUND

    /** Starts the system's permission screen for [allPermissions]; the answer comes to onActivityResult. */
    fun permissionIntent(context: Context): Intent =
        PermissionController.createRequestPermissionResultContract(PROVIDER).createIntent(context, allPermissions)

    suspend fun granted(context: Context): Set<String> = client(context).permissionController.getGrantedPermissions()
}

/** [HealthSource] over the Health Connect client. */
class HealthConnectSource(private val context: Context) : HealthSource {
    private val client by lazy { HealthConnect.client(context) }

    override suspend fun grantedTypes(): Set<HealthType> {
        val granted = client.permissionController.getGrantedPermissions()
        return HealthConnect.readPermissions.filterValues { it in granted }.keys
    }

    override suspend fun changesToken(types: Set<HealthType>): String =
        client.getChangesToken(ChangesTokenRequest(types.mapNotNull { HealthConnect.classes[it] }.toSet()))

    override suspend fun read(type: HealthType, pageToken: String?): HealthPage {
        val recordClass = HealthConnect.classes.getValue(type)
        // From the epoch: Health Connect itself limits it to the 30 days
        // before the permission unless the history permission is granted.
        val response = client.readRecords(ReadRecordsRequest(recordClass, TimeRangeFilter.after(Instant.EPOCH), pageSize = PAGE, pageToken = pageToken))
        return HealthPage(response.records.mapNotNull(::item), response.pageToken?.takeIf { it.isNotEmpty() })
    }

    override suspend fun changes(token: String): HealthChanges {
        val response = client.getChanges(token)
        if (response.changesTokenExpired) return HealthChanges(emptyList(), emptyList(), token, hasMore = false, expired = true)
        val upserts = response.changes.filterIsInstance<UpsertionChange>().mapNotNull { item(it.record) }
        val deleted = response.changes.filterIsInstance<DeletionChange>().map { it.recordId }
        return HealthChanges(upserts, deleted, response.nextChangesToken, response.hasMore)
    }

    override suspend fun steps(writer: String, fromMillis: Long, toMillis: Long): List<HealthItem> {
        val out = mutableListOf<HealthItem>()
        var page: String? = null
        do {
            val response = client.readRecords(
                ReadRecordsRequest(
                    StepsRecord::class,
                    TimeRangeFilter.between(Instant.ofEpochMilli(fromMillis), Instant.ofEpochMilli(toMillis)),
                    dataOriginFilter = setOf(DataOrigin(writer)),
                    pageSize = PAGE,
                    pageToken = page,
                )
            )
            response.records.mapNotNullTo(out, ::item)
            page = response.pageToken?.takeIf { it.isNotEmpty() }
        } while (page != null)
        return out
    }

    companion object {
        private const val PAGE = 1000

        /** A Health Connect record as a [HealthItem]; null for a type not read. Titles and notes are not kept. */
        fun item(record: Record): HealthItem? {
            val meta = record.metadata
            fun base(type: HealthType, start: Instant, end: Instant?, value: Double?) = HealthItem(
                type = type,
                hcId = meta.id,
                writer = meta.dataOrigin.packageName,
                device = deviceType(meta),
                startMillis = start.toEpochMilli(),
                endMillis = end?.toEpochMilli(),
                value = value,
                lastModifiedMillis = meta.lastModifiedTime.toEpochMilli(),
            )
            return when (record) {
                is SleepSessionRecord -> base(HealthType.SLEEP, record.startTime, record.endTime, null).copy(
                    stages = record.stages.map { SleepStage(stageName(it.stage), it.startTime.toEpochMilli(), it.endTime.toEpochMilli()) },
                )
                is StepsRecord -> base(HealthType.STEPS, record.startTime, record.endTime, record.count.toDouble())
                is WeightRecord -> base(HealthType.WEIGHT, record.time, null, record.weight.inKilograms)
                is BodyFatRecord -> base(HealthType.BODY_FAT, record.time, null, record.percentage.value)
                is LeanBodyMassRecord -> base(HealthType.LEAN_BODY_MASS, record.time, null, record.mass.inKilograms)
                is BoneMassRecord -> base(HealthType.BONE_MASS, record.time, null, record.mass.inKilograms)
                is BodyWaterMassRecord -> base(HealthType.BODY_WATER_MASS, record.time, null, record.mass.inKilograms)
                is HeartRateRecord -> base(
                    HealthType.HEART_RATE, record.startTime, record.endTime,
                    record.samples.takeIf { it.isNotEmpty() }?.map { it.beatsPerMinute }?.average(),
                ).copy(samples = record.samples.map { HeartSample(it.time.toEpochMilli(), it.beatsPerMinute) })
                is RestingHeartRateRecord -> base(HealthType.RESTING_HEART_RATE, record.time, null, record.beatsPerMinute.toDouble())
                is ExerciseSessionRecord -> base(HealthType.EXERCISE, record.startTime, record.endTime, null).copy(exerciseType = record.exerciseType)
                else -> null
            }
        }

        private fun deviceType(meta: Metadata): String? = when (meta.device?.type) {
            Device.TYPE_RING -> "ring"
            Device.TYPE_WATCH -> "watch"
            Device.TYPE_FITNESS_BAND -> "fitness_band"
            Device.TYPE_PHONE -> "phone"
            Device.TYPE_SCALE -> "scale"
            Device.TYPE_CHEST_STRAP -> "chest_strap"
            Device.TYPE_HEAD_MOUNTED -> "head_mounted"
            Device.TYPE_SMART_DISPLAY -> "smart_display"
            else -> null
        }

        private fun stageName(stage: Int): String = when (stage) {
            SleepSessionRecord.STAGE_TYPE_AWAKE -> "awake"
            SleepSessionRecord.STAGE_TYPE_SLEEPING -> "sleeping"
            SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> "out_of_bed"
            SleepSessionRecord.STAGE_TYPE_LIGHT -> "light"
            SleepSessionRecord.STAGE_TYPE_DEEP -> "deep"
            SleepSessionRecord.STAGE_TYPE_REM -> "rem"
            SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED -> "awake_in_bed"
            else -> "unknown"
        }
    }
}
