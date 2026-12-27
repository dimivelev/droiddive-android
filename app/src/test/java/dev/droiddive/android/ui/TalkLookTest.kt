package dev.droiddive.android.ui

import dev.droiddive.android.overlay.CardAction
import dev.droiddive.android.overlay.TaskCard
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.runtime.TranscriptEntry
import dev.droiddive.android.runtime.TranscriptRole
import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.RequestedAction
import dev.droiddive.android.task.TaskMode
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.Signal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TalkLookTest {
    private val live = AgentUiState(phase = AgentPhase.LIVE, taskModel = true)
    private val send =
        PendingRequest("r", RequestKind.CONFIRMATION, "This may send something.", "Messages", "Send", "I’m late", RequestedAction.TAP)

    private fun task(phase: TaskPhase, status: String = "", pending: PendingRequest? = null, verified: Boolean = false, mode: TaskMode = TaskMode.ACT) =
        TaskState("t", 1, "Tell Maria", phase, 4, status, pending, verified, mode)

    @Test
    fun everyActiveTaskCanBeStopped() {
        for (phase in TaskPhase.entries.filter { !it.isTerminal }) {
            val pending = if (phase == TaskPhase.WAITING_CONFIRMATION || phase == TaskPhase.WAITING_INPUT) send else null
            val state = live.copy(task = task(phase, pending = pending))
            val turn = turnLook(state)
            if (turn != null) assertTrue("$phase", turn.canStop) else assertEquals("$phase", SlipButton.STOP_TASK, slipLook(state.task)?.button)
        }
    }

    @Test
    fun anApprovalSaysTheSameAsItsCardAndCannotBeGivenHere() {
        val card = TaskCard.of(send)
        val turn = turnLook(live.copy(task = task(TaskPhase.WAITING_CONFIRMATION, pending = send)))!!
        assertEquals(card.title, turn.title)
        assertEquals(card.facts, turn.facts)
        assertNull(turn.question)
        assertEquals("No answer means no.", turn.back?.line)
        assertFalse(card.actions.any { card.label(it) == turn.back?.label && it == CardAction.APPROVE })
    }

    @Test
    fun aRequestWithoutATaskHasNothingToStop() {
        val turn = turnLook(live.copy(directRequest = send))!!
        assertFalse(turn.canStop)
        assertEquals(Ground.YELLOW, pageGround(live.copy(directRequest = send)))
    }

    @Test
    fun onlyAQuestionCanBeAnsweredHereAndItSaysWhoAsks() {
        val ask = PendingRequest("q", RequestKind.QUESTION, "Which Maria?")
        val turn = turnLook(live.copy(task = task(TaskPhase.WAITING_INPUT, pending = ask)))!!
        assertEquals(ask, turn.question)
        assertEquals("The AI asks:", turn.source)
        val yourself = turnLook(live.copy(task = task(TaskPhase.WAITING_INPUT, pending = ask.copy(kind = RequestKind.DO_IT_YOURSELF))))!!
        assertNull(yourself.question)
    }

    @Test
    fun aRunningTaskAlwaysShowsTheWayBack() {
        val slip = slipLook(task(TaskPhase.RUNNING))!!
        assertTrue(slip.back!!.urgent)
        assertTrue(turnLook(live.copy(task = task(TaskPhase.PAUSED)))!!.back!!.continues)
    }

    @Test
    fun aTaskWithoutProofIsNotCalledDone() {
        assertEquals(Signal.UNVERIFIED, slipLook(task(TaskPhase.COMPLETED))!!.signal)
        assertEquals("Done, unchecked", slipLook(task(TaskPhase.COMPLETED))!!.word)
        assertEquals(Signal.DONE, slipLook(task(TaskPhase.COMPLETED, verified = true))!!.signal)
        assertEquals(Signal.LOOKED, slipLook(task(TaskPhase.COMPLETED, mode = TaskMode.LOOK))!!.signal)
    }

    @Test
    fun theLineSaysWhoGetsTheScreen() {
        assertEquals("Gemini hears you", voiceLine(live))
        assertEquals("Gemini hears you and sees your screen", voiceLine(live.copy(taskModel = false)))
        assertEquals("It can’t hear you", voiceLine(live.copy(micMuted = true)))
    }

    /** These are the texts of AgentSession and AgentForegroundService. */
    @Test
    fun failuresNameTheirReason() {
        assertTrue(failLook("Your API key isn't working. Update it in DroidDive.").fixInSettings)
        assertEquals(Signal.OFF, failLook("The session timed out after a quiet spell. Tap Start talking to start again.").signal)
        assertEquals("The connection was lost", failLook("Connection lost. Your session ended. Tap Start talking to start again.").title)
        val other = "The session was closed by Gemini: quota"
        assertEquals(other, failLook(other).line)
        assertEquals("The session stopped", failLook(null).title)
    }

    @Test
    fun thePageHasTheColorOfWhoeverHasTheTurn() {
        val said = listOf(TranscriptEntry(1, TranscriptRole.AGENT, "Yes.", 0))
        assertEquals(Ground.BLUE, pageGround(AgentUiState()))
        assertEquals(Ground.WHITE, pageGround(AgentUiState(transcripts = said)))
        assertEquals(Ground.WHITE, pageGround(live))
        assertEquals(Ground.RED, pageGround(AgentUiState(phase = AgentPhase.ERROR, lastError = "x")))
        assertTrue(isSpokenNow(live.copy(phase = AgentPhase.SPEAKING, transcripts = said), said[0]))
        assertFalse(isSpokenNow(live.copy(transcripts = said), said[0]))
        assertNotNull(slipLook(task(TaskPhase.STOPPED, "Stopped.")))
    }

    @Test
    fun theTimeLeftIsRoundedUpInTens() {
        assertEquals("You have about a minute.", timeLeft(null, 0))
        assertEquals("You have about a minute.", timeLeft(60_000, 0))
        assertEquals("About 50 seconds left.", timeLeft(44_000, 0))
        assertEquals("Less than 10 seconds left.", timeLeft(9_000, 0))
    }
}
