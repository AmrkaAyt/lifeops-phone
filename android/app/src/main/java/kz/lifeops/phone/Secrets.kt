package kz.lifeops.phone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The secrets the bot needs, delivered by cable (phone-sync.ps1 -Pair / -Secrets). */
enum class SecretName(val pref: String, val label: String) {
    BOT_TOKEN("secret_bot_token", "Токен бота"),
    CHAT_ID("secret_chat_id", "Чат владельца"),
    AI_KEY("secret_ai_key", "Ключ ИИ"),
}

/** Shape checks only, so a wrong value is refused at delivery rather than failing later. Pure. */
object SecretFormat {
    private val botToken = Regex("""^\d{5,15}:[A-Za-z0-9_-]{30,64}$""")
    private val chatId = Regex("""^-?\d{1,20}$""")
    private val aiKey = Regex("""^sk-ant-[A-Za-z0-9_-]{20,200}$""")

    fun isValid(name: SecretName, value: String): Boolean = when (name) {
        SecretName.BOT_TOKEN -> botToken.matches(value)
        SecretName.CHAT_ID -> chatId.matches(value) && value.toLongOrNull() != null
        SecretName.AI_KEY -> aiKey.matches(value)
    }
}

/**
 * Stores the bot token, the owner's chat id and the AI key like the device
 * key: AES-256-GCM under a non-exportable Android Keystore key (its own
 * alias), ciphertext in preferences. Values are never logged, shown or synced;
 * the app only tells whether each is present.
 */
class SecretVault(context: Context) {
    private val prefs = context.getSharedPreferences("lifeops", Context.MODE_PRIVATE)

    fun store(name: SecretName, value: String) {
        require(SecretFormat.isValid(name, value)) { "bad format" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val sealed = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(name.pref, KeyEnvelope.encode(cipher.iv, sealed)).commit()
    }

    fun load(name: SecretName): String? {
        val parts = prefs.getString(name.pref, null)?.let(KeyEnvelope::decode) ?: return null
        return runCatching {
            val key = existingKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, parts.iv))
            String(cipher.doFinal(parts.cipherText), Charsets.UTF_8).takeIf { SecretFormat.isValid(name, it) }
        }.getOrNull()
    }

    fun has(name: SecretName): Boolean = load(name) != null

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
        const val ALIAS = "lifeops-secrets"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
    }
}
