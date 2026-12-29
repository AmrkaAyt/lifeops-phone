package kz.lifeops.phone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The device key (ADR-0006): issued by the full node when the phone is paired
 * over the cable, sent as a Bearer token on every sync, revocable there.
 *
 * On the phone it is stored only as AES-256-GCM ciphertext. The AES key lives
 * in Android Keystore under [DeviceKeyVault.ALIAS] and cannot be exported, so
 * the preferences file alone does not reveal the device key.
 */
object DeviceKeyFormat {
    private const val PREFIX = "lod_"
    private val body = Regex("^[A-Za-z0-9_-]{43}$")

    /** Same rule as the server: "lod_" and 32 bytes in unpadded base64url. */
    fun isValid(key: String): Boolean {
        if (!key.startsWith(PREFIX)) return false
        val rest = key.removePrefix(PREFIX)
        if (!body.matches(rest)) return false
        return runCatching { Base64.getUrlDecoder().decode(rest).size == 32 }.getOrDefault(false)
    }
}

/** IV and ciphertext packed into one preferences string: "v1.<iv>.<ciphertext>". */
object KeyEnvelope {
    class Parts(val iv: ByteArray, val cipherText: ByteArray)

    private const val VERSION = "v1"
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun encode(iv: ByteArray, cipherText: ByteArray): String =
        "$VERSION.${encoder.encodeToString(iv)}.${encoder.encodeToString(cipherText)}"

    fun decode(value: String): Parts? {
        val parts = value.split('.')
        if (parts.size != 3 || parts[0] != VERSION) return null
        return runCatching {
            val iv = decoder.decode(parts[1])
            val cipherText = decoder.decode(parts[2])
            if (iv.isEmpty() || cipherText.isEmpty()) null else Parts(iv, cipherText)
        }.getOrNull()
    }
}

/** What a failed request means for the user and for retrying. */
data class ServerStatus(val message: String, val retryable: Boolean, val needsPairing: Boolean = false) {
    companion object {
        const val PAIR_HINT = "подключите по кабелю: phone-sync.ps1 -Pair"

        fun forHttp(code: Int, body: String): ServerStatus = when {
            code == 401 -> ServerStatus("ключ устройства не принят, $PAIR_HINT", retryable = false, needsPairing = true)
            code == 403 && "device_revoked" in body -> ServerStatus("устройство отозвано, $PAIR_HINT", retryable = false, needsPairing = true)
            code == 403 -> ServerStatus("сервер не узнал это устройство (403), $PAIR_HINT", retryable = false, needsPairing = true)
            code == 409 && "app_too_old" in body -> ServerStatus("компьютер просит обновить приложение до ${ServerClient.APP_VERSION} или новее", retryable = false)
            code in 400..499 -> ServerStatus("сервер вернул $code: ${body.take(200)}", retryable = false)
            else -> ServerStatus("сервер вернул $code", retryable = true)
        }

        val notPaired = ServerStatus("телефон не подключён к компьютеру, $PAIR_HINT", retryable = false, needsPairing = true)
    }
}

/** Stores the device key encrypted with a non-exportable Android Keystore key. */
class DeviceKeyVault(context: Context) {
    private val prefs = context.getSharedPreferences("lifeops", Context.MODE_PRIVATE)

    val isPaired: Boolean get() = load() != null

    fun store(key: String) {
        require(DeviceKeyFormat.isValid(key)) { "not a device key" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val sealed = cipher.doFinal(key.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(PREF, KeyEnvelope.encode(cipher.iv, sealed)).commit()
    }

    /** The device key, or null when not paired or the Keystore key is gone (then pair again). */
    fun load(): String? {
        val parts = prefs.getString(PREF, null)?.let(KeyEnvelope::decode) ?: return null
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, existingKey() ?: return null, GCMParameterSpec(TAG_BITS, parts.iv))
            String(cipher.doFinal(parts.cipherText), Charsets.UTF_8).takeIf(DeviceKeyFormat::isValid)
        }.getOrNull()
    }

    fun clear() {
        prefs.edit().remove(PREF).commit()
    }

    private fun existingKey(): SecretKey? =
        KeyStore.getInstance(KEYSTORE).apply { load(null) }.getKey(ALIAS, null) as? SecretKey

    private fun secretKey(): SecretKey = existingKey() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        generateKey()
    }

    companion object {
        const val ALIAS = "lifeops-device-key"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val PREF = "device_key_sealed"
    }
}
