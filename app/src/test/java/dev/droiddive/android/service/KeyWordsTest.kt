package dev.droiddive.android.service

import dev.droiddive.android.ui.failLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyWordsTest {
    @Test
    fun aRefusedKeyIsNamedForBothKindsOfKey() {
        for (code in listOf(1007, 1008)) {
            val words = closeWords(code, "API key not valid. Please pass a valid API key.")
            assertTrue("$code: $words", failLook(words).fixInSettings)
            assertTrue(words.contains("API key isn't working"))
        }
        assertFalse(closeWords(1007, "Request contains an invalid argument.").contains("isn't working"))
    }

    @Test
    fun noKindOfKeyReachesANotification() {
        for (start in listOf("AI" + "za", "AQ.")) {
            val key = start + "Ab8_-x".repeat(8)
            assertEquals("Refused [redacted] today", NotificationHelper.sanitizeNotificationText("Refused $key today", 120))
        }
    }
}
