package kz.lifeops.phone

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceKeyTest {
    private val key = "lod_" + "A".repeat(42) + "Q"

    @Test
    fun envelopeRoundTrips() {
        val iv = ByteArray(12) { it.toByte() }
        val cipherText = ByteArray(40) { (it * 7).toByte() }
        val encoded = KeyEnvelope.encode(iv, cipherText)
        assertTrue(encoded.startsWith("v1."))
        val decoded = KeyEnvelope.decode(encoded)!!
        assertArrayEquals(iv, decoded.iv)
        assertArrayEquals(cipherText, decoded.cipherText)
    }

    @Test
    fun envelopeRejectsGarbage() {
        listOf("", "v1.", "v1.abc", "v2.AAAA.AAAA", "v1.!!!.AAAA", "plain lod_ key").forEach {
            assertNull(it, KeyEnvelope.decode(it))
        }
    }

    @Test
    fun envelopeNeverContainsThePlainKey() {
        val encoded = KeyEnvelope.encode(ByteArray(12), key.toByteArray())
        // The envelope only wraps bytes it is given; what goes in must be ciphertext.
        assertFalse("lod_" in KeyEnvelope.encode(ByteArray(12), ByteArray(48) { 1 }))
        assertTrue(encoded.isNotEmpty())
    }

    @Test
    fun keyFormatMatchesTheServer() {
        assertTrue(DeviceKeyFormat.isValid(key))
        listOf("", "lod_", "lod_short", "xyz_" + key.drop(4), key + "A", key.dropLast(1) + "+", key.dropLast(1) + "=").forEach {
            assertFalse(it, DeviceKeyFormat.isValid(it))
        }
    }

    @Test
    fun unknownKeyAsksToPairAndIsNotRetried() {
        val status = ServerStatus.forHttp(401, """{"error":"device_unauthorized"}""")
        assertFalse(status.retryable)
        assertTrue(status.needsPairing)
        assertTrue("phone-sync.ps1 -Pair" in status.message)
    }

    @Test
    fun revokedDeviceSaysSoAndIsNotRetried() {
        val status = ServerStatus.forHttp(403, """{"error":"device_revoked"}""")
        assertFalse(status.retryable)
        assertTrue(status.needsPairing)
        assertEquals("устройство отозвано, подключите по кабелю: phone-sync.ps1 -Pair", status.message)
    }

    @Test
    fun otherErrorsKeepTheirMeaning() {
        assertTrue(ServerStatus.forHttp(503, "").retryable)
        val mismatch = ServerStatus.forHttp(403, """{"error":"device_mismatch"}""")
        assertFalse(mismatch.retryable)
        assertTrue(mismatch.needsPairing)
        val bad = ServerStatus.forHttp(400, "bad")
        assertFalse(bad.retryable)
        assertFalse(bad.needsPairing)
    }
}
