package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationKeyTest {
    // Same vector as TestNotificationKeyIsStable on the server. If this fails,
    // the phone and server disagree on keys and retries would create duplicates.
    @Test
    fun matchesServerVector() {
        val key = NotificationKey.of("galaxy", "kz.kaspi.mobile", 1764063000000L, "Kaspi Gold", "Покупка 2 500 ₸ MAGNUM")
        assertEquals("notif-5525a3716efd0e60c5314fd3aec42ec9", key)
    }
}
