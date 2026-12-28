package dev.droiddive.android.overlay

import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.RequestedAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private fun approval(action: RequestedAction?, target: String? = "Send", app: String? = "Messages", text: String? = null) =
        TaskCard.of(PendingRequest("r", RequestKind.CONFIRMATION, "This may send something.", app, target, text, action))

    @Test
    fun theButtonRepeatsTheRealActionAndTheNameOnTheScreen() {
        val card = approval(RequestedAction.TAP, text = "I’m late")
        assertEquals("Tap Send in Messages?", card.title)
        assertEquals("Yes, tap Send", card.label(CardAction.APPROVE))
        assertEquals("No, don’t", card.label(CardAction.REJECT))
        assertEquals(listOf("App" to "Messages", "Button" to "Send", "Text" to "I’m late"), card.facts)
        assertEquals("This may send something. App, button and text are copied from your screen.", card.explanation)
        assertEquals("No answer means no.", card.silence)
        assertEquals("Yes, hold Send", approval(RequestedAction.LONG_PRESS).yes)
    }

    @Test
    fun anUnknownOrLongNameIsNotPutIntoTheButton() {
        assertEquals("Yes, do it", approval(null).yes)
        assertEquals("Do this step in Messages?", approval(null).title)
        for (name in listOf(null, " ", PendingRequest.NO_LABEL, "x".repeat(25), "Send\u202Egnihton")) {
            val card = approval(RequestedAction.TAP, name)
            assertEquals("Yes, do it", card.yes)
            assertEquals("Tap this in Messages?", card.title)
        }
        assertTrue("Button" to "x".repeat(25) in approval(RequestedAction.TAP, "x".repeat(25)).facts)
        assertTrue("Button" to "It has no name" in approval(RequestedAction.TAP, PendingRequest.NO_LABEL).facts)
        assertFalse("copied" in approval(RequestedAction.TAP, PendingRequest.NO_LABEL, text = "x").explanation)
    }

    @Test
    fun aNameFromTheModelIsMarkedAsSuch() {
        val card = approval(RequestedAction.OPEN_APP, "Bank", app = null)
        assertEquals("Open this app?", card.title)
        assertEquals("Yes, do it", card.yes)
        assertEquals(listOf("The AI’s name for it" to "Bank"), card.facts)

        val question = TaskCard.of(PendingRequest("r", RequestKind.QUESTION, "Which Maria?"))
        assertEquals("The AI asks:", question.source)
        assertEquals("Which Maria?", question.title)
        assertNull(approval(RequestedAction.TAP).source)
    }

    @Test
    fun secondsAreShownOnlyWhileTheRealTimeRuns() {
        assertEquals("No answer means no.", timeText(null, "No answer means no."))
        assertEquals("Without an answer, the task stops.", timeText(null, "Then the task stops."))
        assertEquals("42 seconds left. No answer means no.", timeText(42, "No answer means no."))
        assertEquals("1 second left. Then the task stops.", timeText(1, "Then the task stops."))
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
    fun aCardThatIsSeenLateMakesPressesWaitFromThen() {
        var now = 1_000L
        val guard = CardPressGuard { now }
        guard.onShown("a")
        now += 10_000
        guard.onVisible()
        assertFalse(guard.accepts("a"))
        now += CardPressGuard.ARM_DELAY_MS - 1
        assertFalse(guard.accepts("a"))
        now += 1
        assertTrue(guard.accepts("a"))
        guard.onShown(null)
        guard.onVisible()
        now += 10_000
        assertFalse(guard.accepts("a"))
    }

    @Test
    fun touchesMadeByAnAccessibilityServiceAreRecognized() {
        assertTrue(CardPressGuard.isInjected(0x800, deviceId = -1))
        assertTrue(CardPressGuard.isInjected(0x801, deviceId = 0))
        assertFalse(CardPressGuard.isInjected(0x3, deviceId = -1))
    }

    /** Android marks these too while an accessibility service that can make gestures is on. */
    @Test
    fun aRealFingerCountsAlsoWhenAndroidMarksIt() {
        assertFalse(CardPressGuard.isInjected(0x800, deviceId = 4))
        assertFalse(CardPressGuard.isInjected(0, deviceId = 4))
    }
}
