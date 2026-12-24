package dev.droiddive.android.overlay

import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskCardTest {
    @Test
    fun aConfirmationShowsWhatTheScreenSaysAndHowMuchIsHidden() {
        val card =
            TaskCard.of(
                PendingRequest("r1", RequestKind.CONFIRMATION, "Send this?", "Messages", " Send ", "x".repeat(499) + "…"),
            )
        assertEquals(listOf(CardAction.REJECT, CardAction.APPROVE), card.actions)
        assertEquals("App" to "Messages", card.facts[0])
        assertEquals("Button or field" to "Send", card.facts[1])
        assertTrue(card.facts[2].second.endsWith("x… (only the start is shown)"))
    }

    @Test
    fun onlyAConfirmationCanBeApproved() {
        for (kind in listOf(RequestKind.QUESTION, RequestKind.DO_IT_YOURSELF)) {
            assertFalse(CardAction.APPROVE in TaskCard.of(PendingRequest("r", kind, "?")).actions)
        }
    }

    @Test
    fun aPressCountsOnlyForTheVisibleCardAndNotRightAway() {
        var now = 1_000L
        val guard = CardPressGuard { now }
        guard.onShown("a")
        assertFalse(guard.accepts("a"))
        now += CardPressGuard.ARM_DELAY_MS
        guard.onShown("a")
        assertTrue(guard.accepts("a"))

        guard.onShown("b")
        assertFalse(guard.accepts("a"))
        assertFalse(guard.accepts("b"))
        guard.onShown(null)
        now += 10_000
        assertFalse(guard.accepts("b"))
    }

    @Test
    fun touchesMadeByAnAccessibilityServiceAreRecognized() {
        assertTrue(CardPressGuard.isInjected(0x800))
        assertTrue(CardPressGuard.isInjected(0x801))
        assertFalse(CardPressGuard.isInjected(0x3))
    }
}
