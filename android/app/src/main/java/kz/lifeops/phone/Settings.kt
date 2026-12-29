package kz.lifeops.phone

import android.content.Context
import android.os.Build

/** Phone-side configuration, kept in SharedPreferences. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("lifeops", Context.MODE_PRIVATE)
    private val vault = DeviceKeyVault(context)

    init {
        // Before 0.5.0 network sync kept the shared token here in plain text.
        // Device keys replace it (ADR-0006); the old value must not linger.
        if (prefs.contains("token")) prefs.edit().remove("token").apply()
    }

    var serverUrl: String
        get() = prefs.getString("server_url", "") ?: ""
        set(value) = prefs.edit().putString("server_url", value.trim().trimEnd('/')).apply()

    /**
     * The phone's id. Notification keys hash it and the full node registers the
     * device under it, so it never changes once used; [freezeDeviceId] pins the
     * computed default when the phone is paired.
     */
    val deviceId: String
        get() = prefs.getString("device_id", null) ?: defaultDeviceId()

    fun freezeDeviceId(): String {
        val id = deviceId
        prefs.edit().putString("device_id", id).commit()
        return id
    }

    /** True once the id has been pinned by pairing (or adopted for a restore). */
    val isDeviceIdFrozen: Boolean get() = prefs.contains("device_id")

    /**
     * Takes over the id of a registered device for a restore (stage 3, D2).
     * Notification keys hash the id, so the restored ones stay valid. Only
     * the caller's check that the phone holds no data makes this safe.
     */
    fun adoptDeviceId(id: String) {
        prefs.edit().putString("device_id", id).commit()
    }

    /** The device key, decrypted from Keystore-sealed storage; null when not paired. */
    val deviceKey: String? get() = vault.load()

    fun saveDeviceKey(key: String) = vault.store(key)

    /** Package names whose notifications are captured. Everything else is ignored. */
    var packages: Set<String>
        get() = prefs.getStringSet("packages", null)?.toSet() ?: DEFAULT_PACKAGES
        set(value) = prefs.edit().putStringSet("packages", value.toSet()).apply()

    var lastSyncStatus: String
        get() = prefs.getString("last_sync_status", "ещё не отправляли") ?: ""
        set(value) = prefs.edit().putString("last_sync_status", value).apply()

    /** Parser version the stored operations were last read with. */
    var parserVersion: String
        get() = prefs.getString("parser_version", "") ?: ""
        set(value) = prefs.edit().putString("parser_version", value).apply()

    /** Ask "на что потрачено?" after each purchase from an unknown merchant. */
    var askEnabled: Boolean
        get() = prefs.getBoolean("ask_enabled", true)
        set(value) = prefs.edit().putBoolean("ask_enabled", value).apply()

    // --- Health Connect (stage 6) ----------------------------------------------

    /** The last Health Connect read, as shown in Settings → «Здоровье». */
    var healthStatus: String
        get() = prefs.getString("health_status", "ещё не читали") ?: ""
        set(value) = prefs.edit().putString("health_status", value).apply()

    /** Source priority per kind (ADR-0009 amended); the default until the owner changes it. */
    val healthPriority: Map<String, List<String>>
        get() = HealthPriority.parse(prefs.getString("health_priority", null))

    /**
     * The priority with the time it was set, for last write wins against the
     * full node's; null when it was never set here or pulled (the default).
     */
    val healthPriorityVersion: HealthPriorityVersion?
        get() {
            val at = prefs.getLong("health_priority_updated_at", -1L)
            if (at < 0 || !prefs.contains("health_priority")) return null
            return HealthPriorityVersion(healthPriority, at)
        }

    /**
     * Saves a new source priority and returns it as a version to send: the
     * full node keeps every version and believes the newest (ADR-0002).
     */
    fun changeHealthPriority(priority: Map<String, List<String>>, nowMillis: Long = System.currentTimeMillis()): CollectedRecord {
        save(HealthPriorityVersion(priority, nowMillis))
        return HealthWire.priority(priority, nowMillis)
    }

    /** A priority pulled from the full node; [SyncSession] already decided it is newer. */
    fun putPulledHealthPriority(version: HealthPriorityVersion) = save(version)

    private fun save(version: HealthPriorityVersion) {
        prefs.edit()
            .putString("health_priority", HealthPriority.toJson(version.priority).toString())
            .putLong("health_priority_updated_at", version.updatedAtMillis)
            .apply()
    }

    // --- the bot (stage 4) ----------------------------------------------------

    private val secrets = SecretVault(context)

    fun secret(name: SecretName): String? = secrets.load(name)
    fun hasSecret(name: SecretName): Boolean = secrets.has(name)
    fun saveSecret(name: SecretName, value: String) = secrets.store(name, value)

    /**
     * Where the Telegram bot runs (ADR-0007): a setting, never automatic.
     * Defaults to the computer, so installing this build does not take over
     * polling until the owner switches it.
     */
    var botHost: String
        get() = prefs.getString("bot_host", HOST_FULL) ?: HOST_FULL
        set(value) = prefs.edit().putString("bot_host", if (value == HOST_PHONE) HOST_PHONE else HOST_FULL).apply()

    val botOnPhone: Boolean get() = botHost == HOST_PHONE

    /** What the bot service last reported: running, no network, stopped on 409... */
    var botStatus: String
        get() = prefs.getString("bot_status", "не запущен") ?: ""
        set(value) = prefs.edit().putString("bot_status", value).apply()

    var morningAt: String
        get() = prefs.getString("morning_at", "09:00") ?: "09:00"
        set(value) = prefs.edit().putString("morning_at", value).apply()

    var weeklyAt: String
        get() = prefs.getString("weekly_at", "20:00") ?: "20:00"
        set(value) = prefs.edit().putString("weekly_at", value).apply()

    val reportTimes: ReportTimes
        get() = ReportTimes(
            morning = ReportTimes.parseTime(morningAt) ?: ReportTimes().morning,
            weekly = ReportTimes.parseTime(weeklyAt) ?: ReportTimes().weekly,
        )

    /** Check-in windows (ADR-0013), as "10:00-12:00, 15:00-17:00, 20:00-22:00". A change applies from the next day's plan. */
    var checkInWindows: String
        get() = prefs.getString("check_in_windows", CheckInTimes.DEFAULT_TEXT) ?: CheckInTimes.DEFAULT_TEXT
        set(value) = prefs.edit().putString("check_in_windows", value).apply()

    val checkInTimes: CheckInTimes
        get() = CheckInTimes.parse(checkInWindows) ?: CheckInTimes()

    /** The training goals, the spec's defaults until the owner changes them; saved values are brought within sense. */
    var trainingGoals: TrainingGoals
        get() {
            val base = TrainingGoals()
            return TrainingGoals(
                stepsLower = prefs.getInt("training_steps_lower", base.stepsLower),
                stepsMiddle = prefs.getInt("training_steps_middle", base.stepsMiddle),
                stepsUpper = prefs.getInt("training_steps_upper", base.stepsUpper),
                strengthPerWeek = prefs.getInt("training_strength_week", base.strengthPerWeek),
                lightPerWeek = prefs.getInt("training_light_week", base.lightPerWeek),
                routinesPerWeek = prefs.getInt("training_routines_week", base.routinesPerWeek),
                stretchesPerWeek = prefs.getInt("training_stretches_week", base.stretchesPerWeek),
                stepDaysPerWeek = prefs.getInt("training_step_days_week", base.stepDaysPerWeek),
            ).sane()
        }
        set(value) = value.sane().let { goals ->
            prefs.edit()
                .putInt("training_steps_lower", goals.stepsLower)
                .putInt("training_steps_middle", goals.stepsMiddle)
                .putInt("training_steps_upper", goals.stepsUpper)
                .putInt("training_strength_week", goals.strengthPerWeek)
                .putInt("training_light_week", goals.lightPerWeek)
                .putInt("training_routines_week", goals.routinesPerWeek)
                .putInt("training_stretches_week", goals.stretchesPerWeek)
                .putInt("training_step_days_week", goals.stepDaysPerWeek)
                .apply()
        }

    /** The glass, the goal and where water is shown; saved values are brought within sense. */
    var water: WaterSettings
        get() {
            val base = WaterSettings()
            return WaterSettings(
                glassMl = prefs.getInt("water_glass_ml", base.glassMl),
                glassesPerDay = prefs.getInt("water_glasses_day", base.glassesPerDay),
                longAgoHours = prefs.getInt("water_long_ago_hours", base.longAgoHours),
                inNotification = prefs.getBoolean("water_in_notification", base.inNotification),
            ).sane()
        }
        set(value) = value.sane().let { water ->
            prefs.edit()
                .putInt("water_glass_ml", water.glassMl)
                .putInt("water_glasses_day", water.glassesPerDay)
                .putInt("water_long_ago_hours", water.longAgoHours)
                .putBoolean("water_in_notification", water.inNotification)
                .apply()
        }

    /** The loudness an exhale rises above, from the calibration; null until it was done. A number, no sound. */
    var breathThreshold: Float?
        get() = if (prefs.contains("breath_threshold")) prefs.getFloat("breath_threshold", 0f) else null
        set(value) = prefs.edit().apply { if (value == null) remove("breath_threshold") else putFloat("breath_threshold", value) }.apply()

    /** D5: model requests a day. */
    var aiDailyCap: Int
        get() = prefs.getInt("ai_daily_cap", 50)
        set(value) = prefs.edit().putInt("ai_daily_cap", value.coerceIn(0, 1000)).apply()

    /** Network sync over the home network is optional and needs a paired device; cable sync needs only pairing. */
    val isConfigured: Boolean get() = serverUrl.isNotEmpty() && vault.isPaired

    private fun defaultDeviceId(): String =
        (Build.MANUFACTURER + "-" + Build.MODEL).lowercase().replace(Regex("[^a-z0-9]+"), "-")

    companion object {
        const val HOST_PHONE = "phone"
        const val HOST_FULL = "full"

        // Banking apps known by package name. Others are ticked in the app from
        // the list of packages that have posted notifications.
        val DEFAULT_PACKAGES = setOf(
            "kz.kaspi.mobile",
            "kz.halyk.onlinebank",
        )
    }
}
