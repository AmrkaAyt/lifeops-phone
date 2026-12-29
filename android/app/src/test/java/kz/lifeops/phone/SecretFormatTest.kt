package kz.lifeops.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretFormatTest {
    // Made-up values of the right shape; no real secret is in the repository.
    private val token = "1234567890:" + "A".repeat(35)
    private val key = "sk-ant-api03-" + "x".repeat(40)

    @Test
    fun acceptsWellFormedValues() {
        assertTrue(SecretFormat.isValid(SecretName.BOT_TOKEN, token))
        assertTrue(SecretFormat.isValid(SecretName.CHAT_ID, "123456789"))
        assertTrue(SecretFormat.isValid(SecretName.CHAT_ID, "-1001234567890"))
        assertTrue(SecretFormat.isValid(SecretName.AI_KEY, key))
    }

    @Test
    fun refusesSwappedOrBrokenValues() {
        assertFalse(SecretFormat.isValid(SecretName.BOT_TOKEN, key))
        assertFalse(SecretFormat.isValid(SecretName.AI_KEY, token))
        assertFalse(SecretFormat.isValid(SecretName.CHAT_ID, "abc"))
        assertFalse(SecretFormat.isValid(SecretName.BOT_TOKEN, "$token; rm -rf /"))
        assertFalse(SecretFormat.isValid(SecretName.AI_KEY, ""))
    }
}
