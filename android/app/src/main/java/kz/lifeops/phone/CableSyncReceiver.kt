package kz.lifeops.phone

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.concurrent.thread

/**
 * Commands from the computer over the USB cable, sent by
 * scripts/dev/phone-sync.ps1 with `adb shell am broadcast`:
 *
 *   INSPECT             -> "device=<id>;frozen=0|1;operations=N;notifications=N"
 *   IDENTIFY            -> replies with this phone's deviceId and pins it
 *   PAIR  --es key K [--es device_id D] -> stores the device key issued by
 *                          lifeops-admin; with D, a phone holding no data
 *                          takes over that registered device's id (restore)
 *   CABLE_SYNC --ei port N -> syncs through `adb reverse` to the computer
 *   SECRETS [--es bot_token T] [--es chat_id C] [--es ai_key K]
 *                       -> stores the bot's secrets (stage 4) sealed with
 *                          Android Keystore; answers with names only
 *
 * The receiver is guarded by android.permission.DUMP, which the adb shell has
 * and ordinary apps cannot get, so nothing else on the phone can send these.
 *
 * A sync broadcast carries no secret: the phone authenticates with the device
 * key it keeps encrypted with Android Keystore (ADR-0006). The key arrives once,
 * in PAIR, and is never logged or echoed back. The loopback address is used
 * only for an explicit run, so an app listening on the phone's own port cannot
 * catch a background sync.
 *
 * `am broadcast` waits for the result, so the script prints the summary.
 */
class CableSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val settings = Settings(context)
        when (intent.action) {
            ACTION_INSPECT -> inspect(context, settings)
            ACTION_IDENTIFY -> setResult(Activity.RESULT_OK, settings.freezeDeviceId(), null)
            ACTION_PAIR -> pair(context, settings, intent.getStringExtra("key").orEmpty(), intent.getStringExtra("device_id"))
            ACTION_SYNC -> sync(context, settings, intent.getIntExtra("port", DEFAULT_PORT))
            ACTION_SECRETS -> secrets(context, settings, intent)
        }
    }

    /**
     * The bot token, the owner's chat id and the AI key, from .env on the
     * computer. Each is checked for shape and stored encrypted; the reply names
     * what was stored and never echoes a value. A running bot restarts to pick
     * up a new token.
     */
    private fun secrets(context: Context, settings: Settings, intent: Intent) {
        val extras = mapOf(SecretName.BOT_TOKEN to "bot_token", SecretName.CHAT_ID to "chat_id", SecretName.AI_KEY to "ai_key")
        val stored = mutableListOf<String>()
        val refused = mutableListOf<String>()
        extras.forEach { (name, extra) ->
            val value = intent.getStringExtra(extra)?.trim().orEmpty()
            if (value.isEmpty()) return@forEach
            if (!SecretFormat.isValid(name, value)) {
                refused += name.label
                return@forEach
            }
            try {
                settings.saveSecret(name, value)
                if (settings.secret(name) == value) stored += name.label else refused += name.label
            } catch (error: Exception) {
                refused += name.label
            }
        }
        val message = buildString {
            append(if (stored.isEmpty()) "ничего не сохранено" else "сохранено (Android Keystore): " + stored.joinToString(", "))
            if (refused.isNotEmpty()) append("; не подошло: " + refused.joinToString(", "))
        }
        if (stored.isNotEmpty() && settings.botOnPhone) {
            BotService.stop(context)
            BotService.start(context)
        }
        setResult(if (refused.isEmpty() && stored.isNotEmpty()) Activity.RESULT_OK else Activity.RESULT_CANCELED, message, null)
    }

    /** Counts only, no content: lets phone-sync.ps1 tell a new install (restore) from a paired phone. */
    private fun inspect(context: Context, settings: Settings) {
        val store = Store.get(context)
        val frozen = if (settings.isDeviceIdFrozen) 1 else 0
        setResult(
            Activity.RESULT_OK,
            "device=${settings.deviceId};frozen=$frozen;operations=${store.transactionCount()};notifications=${store.notificationCount()}",
            null,
        )
    }

    private fun pair(context: Context, settings: Settings, key: String, restoreId: String?) {
        if (!DeviceKeyFormat.isValid(key)) {
            setResult(Activity.RESULT_CANCELED, "ключ не похож на ключ устройства", null)
            return
        }
        if (restoreId != null && restoreId != settings.deviceId) {
            // Notification keys hash the id: changing it under existing data
            // would split one phone's history in two.
            if (!DEVICE_ID.matches(restoreId)) {
                setResult(Activity.RESULT_CANCELED, "идентификатор устройства не подходит", null)
                return
            }
            if (!Store.get(context).isEmpty()) {
                setResult(Activity.RESULT_CANCELED, "на телефоне уже есть данные: восстановление чужого идентификатора запрещено", null)
                return
            }
            settings.adoptDeviceId(restoreId)
        }
        val (code, message) = try {
            settings.freezeDeviceId()
            settings.saveDeviceKey(key)
            if (settings.deviceKey == key) {
                Activity.RESULT_OK to "ключ устройства сохранён (зашифрован Android Keystore)"
            } else {
                Activity.RESULT_CANCELED to "ключ не удалось прочитать обратно из хранилища"
            }
        } catch (error: Exception) {
            // Never include the key, only the kind of failure.
            Activity.RESULT_CANCELED to "не удалось сохранить ключ: ${error.javaClass.simpleName}"
        }
        setResult(code, message, null)
    }

    private fun sync(context: Context, settings: Settings, port: Int) {
        val key = settings.deviceKey
        if (key == null) {
            setResult(RESULT_NOT_PAIRED, ServerStatus.notPaired.message, null)
            return
        }
        val pending = goAsync()
        thread {
            val (code, message) = try {
                val client = ServerClient("http://127.0.0.1:$port", key, settings.deviceId, pushContext = Syncer.pushContext(context))
                Activity.RESULT_OK to Syncer(context, client).run("кабель")
            } catch (error: ServerException) {
                (if (error.needsPairing) RESULT_NOT_PAIRED else Activity.RESULT_CANCELED) to (error.message ?: "ошибка")
            } catch (error: Exception) {
                Activity.RESULT_CANCELED to "ошибка: ${error.javaClass.simpleName}"
            }
            pending.setResult(code, message, null)
            pending.finish()
        }
    }

    companion object {
        const val DEFAULT_PORT = 18080
        const val ACTION_SYNC = "kz.lifeops.phone.CABLE_SYNC"
        const val ACTION_IDENTIFY = "kz.lifeops.phone.IDENTIFY"
        const val ACTION_PAIR = "kz.lifeops.phone.PAIR"
        const val ACTION_INSPECT = "kz.lifeops.phone.INSPECT"
        const val ACTION_SECRETS = "kz.lifeops.phone.SECRETS"

        /** The same rule as the full node's ValidateDeviceID. */
        private val DEVICE_ID = Regex("^[a-z0-9._-]{1,128}$")

        /** Result code the script reads as "run -Pair". */
        const val RESULT_NOT_PAIRED = 2
    }
}
