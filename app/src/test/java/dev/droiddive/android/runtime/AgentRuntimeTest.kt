package dev.droiddive.android.runtime

import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure JVM unit tests for [AgentRuntime].
 *
 * [AgentRuntime] is a process-wide object, so every test resets it in [setUp] and reads the
 * current snapshot through the public `StateFlow.value` accessor.
 */
class AgentRuntimeTest {
    private val state: AgentUiState
        get() = AgentRuntime.state.value

    @Before
    fun setUp() {
        AgentRuntime.resetForTest()
    }

    // ---------------------------------------------------------------- initial state

    @Test
    fun initialStateIsIdleWithSafeDefaults() {
        val s = state
        assertEquals(AgentPhase.IDLE, s.phase)
        assertFalse(s.micMuted)
        assertFalse(s.screenSharing)
        assertEquals("", s.captions)
        assertTrue(s.transcripts.isEmpty())
        assertNull(s.activeTool)
        assertNull(s.lastError)
        assertEquals(0, s.framesSent)
        assertNull(s.sessionStartedAtMs)
    }

    // ---------------------------------------------------------------- session lifecycle

    @Test
    fun beginSessionResetsStateAndStartsConnecting() {
        // Dirty the state first so the reset guarantees are actually exercised.
        AgentRuntime.beginSession()
        AgentRuntime.appendTranscript(TranscriptRole.USER, "old user")
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "old agent")
        AgentRuntime.setMicMuted(true)
        AgentRuntime.setActiveTool("tap")
        AgentRuntime.setError("previous failure")
        AgentRuntime.incrementFrameCount()
        AgentRuntime.incrementFrameCount()
        val before = System.currentTimeMillis()

        AgentRuntime.beginSession()

        val s = state
        assertEquals(AgentPhase.CONNECTING, s.phase)
        assertTrue(s.screenSharing)
        assertEquals("", s.captions)
        assertTrue(s.transcripts.isEmpty())
        assertNull(s.activeTool)
        assertNull(s.lastError)
        assertEquals(0, s.framesSent)
        assertFalse(s.micMuted)
        val started = s.sessionStartedAtMs
        assertNotNull(started)
        assertTrue(started!! >= before)
        assertTrue(started <= System.currentTimeMillis())
    }

    @Test
    fun beginSessionResetsTranscriptEntryIds() {
        AgentRuntime.appendTranscript(TranscriptRole.USER, "first session")
        AgentRuntime.beginSession()
        AgentRuntime.appendTranscript(TranscriptRole.USER, "second session")
        assertEquals(1L, state.transcripts.single().id)
    }

    @Test
    fun endSessionWithNullErrorReturnsToIdleAndClearsEphemeralUi() {
        AgentRuntime.beginSession()
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "hello")
        AgentRuntime.setActiveTool("type_text")
        AgentRuntime.setError("boom")

        AgentRuntime.endSession(null)

        val s = state
        assertEquals(AgentPhase.IDLE, s.phase)
        assertNull(s.lastError)
        assertFalse(s.screenSharing)
        assertEquals("", s.captions)
        assertNull(s.activeTool)
    }

    @Test
    fun endSessionWithErrorSetsErrorPhaseAndKeepsCaptions() {
        AgentRuntime.beginSession()
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "partial answer")
        AgentRuntime.setActiveTool("swipe")

        AgentRuntime.endSession("network lost")

        val s = state
        assertEquals(AgentPhase.ERROR, s.phase)
        assertEquals("network lost", s.lastError)
        assertFalse(s.screenSharing)
        assertNull(s.activeTool)
        assertEquals("partial answer", s.captions)
    }

    @Test
    fun endSessionPreservesTranscriptsButSealsOpenEntry() {
        AgentRuntime.beginSession()
        AgentRuntime.appendTranscript(TranscriptRole.USER, "one")

        AgentRuntime.endSession(null)
        AgentRuntime.appendTranscript(TranscriptRole.USER, "two")

        val transcripts = state.transcripts
        assertEquals(2, transcripts.size)
        assertEquals("one", transcripts[0].text)
        assertEquals("two", transcripts[1].text)
        assertNotEquals(transcripts[0].id, transcripts[1].id)
    }

    // ---------------------------------------------------------------- simple setters

    @Test
    fun setPhaseUpdatesPhase() {
        AgentRuntime.setPhase(AgentPhase.LIVE)
        assertEquals(AgentPhase.LIVE, state.phase)
        AgentRuntime.setPhase(AgentPhase.THINKING)
        assertEquals(AgentPhase.THINKING, state.phase)
        AgentRuntime.setPhase(AgentPhase.SPEAKING)
        assertEquals(AgentPhase.SPEAKING, state.phase)
    }

    @Test
    fun setMicMutedTogglesFlag() {
        AgentRuntime.setMicMuted(true)
        assertTrue(state.micMuted)
        AgentRuntime.setMicMuted(false)
        assertFalse(state.micMuted)
    }

    @Test
    fun setActiveToolSetsAndClearsTool() {
        AgentRuntime.setActiveTool("tap")
        assertEquals("tap", state.activeTool)
        AgentRuntime.setActiveTool(null)
        assertNull(state.activeTool)
    }

    @Test
    fun setErrorEntersErrorPhaseAndNullClearsErrorOnly() {
        AgentRuntime.setPhase(AgentPhase.LIVE)
        AgentRuntime.setError("socket closed")
        assertEquals("socket closed", state.lastError)
        assertEquals(AgentPhase.ERROR, state.phase)

        AgentRuntime.setPhase(AgentPhase.LIVE)
        AgentRuntime.setError(null)
        assertNull(state.lastError)
        assertEquals(AgentPhase.LIVE, state.phase)
    }

    @Test
    fun dismissErrorClearsErrorAndReturnsErrorPhaseToIdle() {
        AgentRuntime.setError("bad key")
        assertEquals(AgentPhase.ERROR, state.phase)

        AgentRuntime.dismissError()

        assertNull(state.lastError)
        assertEquals(AgentPhase.IDLE, state.phase)
    }

    @Test
    fun dismissErrorFromNonErrorPhaseKeepsPhase() {
        AgentRuntime.setPhase(AgentPhase.SPEAKING)
        AgentRuntime.setError("transient")
        AgentRuntime.setPhase(AgentPhase.SPEAKING)

        AgentRuntime.dismissError()

        assertNull(state.lastError)
        assertEquals(AgentPhase.SPEAKING, state.phase)
    }

    @Test
    fun incrementFrameCountIncrementsMonotonically() {
        AgentRuntime.incrementFrameCount()
        AgentRuntime.incrementFrameCount()
        AgentRuntime.incrementFrameCount()
        assertEquals(3, state.framesSent)
    }

    // ---------------------------------------------------------------- transcripts & captions

    @Test
    fun appendTranscriptMergesConsecutiveSameRoleFragmentsForAgent() {
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "Hel")
        val firstId = state.transcripts.single().id
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "lo")
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "!")

        val transcripts = state.transcripts
        assertEquals(1, transcripts.size)
        assertEquals(firstId, transcripts.single().id)
        assertEquals(TranscriptRole.AGENT, transcripts.single().role)
        assertEquals("Hello!", transcripts.single().text)
        assertEquals("Hello!", state.captions)
    }

    @Test
    fun appendTranscriptMergesConsecutiveUserFragments() {
        AgentRuntime.appendTranscript(TranscriptRole.USER, "what ")
        AgentRuntime.appendTranscript(TranscriptRole.USER, "is this")

        val transcripts = state.transcripts
        assertEquals(1, transcripts.size)
        assertEquals(TranscriptRole.USER, transcripts.single().role)
        assertEquals("what is this", transcripts.single().text)
        assertEquals("", state.captions)
    }

    @Test
    fun appendTranscriptStartsNewEntryOnRoleSwitch() {
        AgentRuntime.appendTranscript(TranscriptRole.USER, "hi")
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "hello")
        AgentRuntime.appendTranscript(TranscriptRole.TOOL, "tap ok")
        AgentRuntime.appendTranscript(TranscriptRole.SYSTEM, "note")

        val transcripts = state.transcripts
        assertEquals(4, transcripts.size)
        assertEquals(listOf(TranscriptRole.USER, TranscriptRole.AGENT, TranscriptRole.TOOL, TranscriptRole.SYSTEM), transcripts.map { it.role })
        assertEquals(listOf("hi", "hello", "tap ok", "note"), transcripts.map { it.text })
        assertEquals(listOf(1L, 2L, 3L, 4L), transcripts.map { it.id })
    }

    @Test
    fun appendTranscriptReturnsToPreviousRoleCreatesNewEntry() {
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "a")
        AgentRuntime.appendTranscript(TranscriptRole.USER, "b")
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "c")

        assertEquals(3, state.transcripts.size)
        assertEquals("c", state.captions)
        assertEquals(3L, state.transcripts.last().id)
    }

    @Test
    fun sealTranscriptForcesNewEntryEvenForSameRole() {
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "first turn")
        AgentRuntime.sealTranscript()
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "second turn")

        val transcripts = state.transcripts
        assertEquals(2, transcripts.size)
        assertEquals("first turn", transcripts[0].text)
        assertEquals("second turn", transcripts[1].text)
        assertEquals(1L, transcripts[0].id)
        assertEquals(2L, transcripts[1].id)
        assertEquals("second turn", state.captions)
    }

    @Test
    fun sealTranscriptOnEmptyStateIsHarmless() {
        AgentRuntime.sealTranscript()
        AgentRuntime.appendTranscript(TranscriptRole.USER, "hi")
        assertEquals(1, state.transcripts.size)
        assertEquals(1L, state.transcripts.single().id)
    }

    @Test
    fun nextEntryIdIncrementsAcrossMergedAndNewEntries() {
        AgentRuntime.appendTranscript(TranscriptRole.USER, "u1")
        AgentRuntime.appendTranscript(TranscriptRole.USER, "u2")
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "a1")
        AgentRuntime.sealTranscript()
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "a2")

        val ids = state.transcripts.map { it.id }
        assertEquals(listOf(1L, 2L, 3L), ids)
    }

    @Test
    fun emptyFragmentIsIgnored() {
        AgentRuntime.appendTranscript(TranscriptRole.USER, "")
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "")

        assertTrue(state.transcripts.isEmpty())
        assertEquals("", state.captions)

        AgentRuntime.appendTranscript(TranscriptRole.USER, "hi")
        AgentRuntime.appendTranscript(TranscriptRole.USER, "")
        AgentRuntime.appendTranscript(TranscriptRole.USER, " there")

        val transcripts = state.transcripts
        assertEquals(1, transcripts.size)
        assertEquals("hi there", transcripts.single().text)
        assertEquals(1L, transcripts.single().id)
    }

    @Test
    fun captionsTrackOnlyAgentText() {
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "visible")
        assertEquals("visible", state.captions)

        AgentRuntime.appendTranscript(TranscriptRole.USER, "user says")
        assertEquals("visible", state.captions)

        AgentRuntime.appendTranscript(TranscriptRole.TOOL, "tool output")
        assertEquals("visible", state.captions)

        AgentRuntime.appendTranscript(TranscriptRole.SYSTEM, "system note")
        assertEquals("visible", state.captions)
    }

    @Test
    fun captionsUpdateWhenNewAgentEntryStartsAfterOtherRole() {
        AgentRuntime.appendTranscript(TranscriptRole.USER, "question")
        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "answer")
        assertEquals("answer", state.captions)

        AgentRuntime.sealTranscript()
        AgentRuntime.appendTranscript(TranscriptRole.SYSTEM, "tool call")
        assertEquals("answer", state.captions)

        AgentRuntime.appendTranscript(TranscriptRole.AGENT, "next")
        assertEquals("next", state.captions)
    }

    @Test
    fun transcriptEntryCarriesRoleTextAndTimestamp() {
        val before = System.currentTimeMillis()
        AgentRuntime.appendTranscript(TranscriptRole.USER, "hello")
        val after = System.currentTimeMillis()

        val entry = state.transcripts.single()
        assertEquals(TranscriptRole.USER, entry.role)
        assertEquals("hello", entry.text)
        assertTrue(entry.timestampMs in before..after)
    }

    // ---------------------------------------------------------------- worker task

    @Test
    fun endingASessionDropsAnUnfinishedTaskAndItsCards() {
        val running = TaskState("t", 0, "goal", TaskPhase.RUNNING)
        AgentRuntime.beginSession()
        AgentRuntime.setTask(running)
        AgentRuntime.setDirectRequest(PendingRequest("r", RequestKind.CONFIRMATION, "?"))
        AgentRuntime.endSession()
        assertNull(state.task)
        assertNull(state.directRequest)

        AgentRuntime.setTask(running.copy(phase = TaskPhase.COMPLETED))
        AgentRuntime.endSession()
        assertEquals(TaskPhase.COMPLETED, state.task?.phase)
    }

    @Test
    fun theConversationCountsFromTheStartOfASessionUntilItsTextIsGone() {
        assertFalse(state.hasConversation())
        AgentRuntime.beginSession()
        assertTrue(state.hasConversation())
        AgentRuntime.appendTranscript(TranscriptRole.USER, "hello")
        AgentRuntime.endSession()
        assertEquals(AgentPhase.IDLE, state.phase)
        assertTrue(state.hasConversation())
    }

    @Test
    fun theHeadlineNeverQuotesTheScreen() {
        val pending = PendingRequest("r", RequestKind.CONFIRMATION, "Send SECRET?", text = "SECRET")
        for (phase in TaskPhase.entries) {
            val task = TaskState("t", 0, "SECRET", phase, step = 2, status = "SECRET", pending = pending)
            assertFalse(task.headline().contains("SECRET"))
        }
    }

    @Test
    fun aLostVoiceNeverLooksLive() {
        AgentRuntime.beginSession()
        AgentRuntime.setPhase(AgentPhase.SPEAKING)
        AgentRuntime.setActiveTool("tap")
        AgentRuntime.setVoiceLost(true)
        AgentRuntime.setPhase(AgentPhase.LIVE)
        AgentRuntime.setPhase(AgentPhase.THINKING)
        with(AgentRuntime.state.value) {
            assertTrue(voiceLost)
            assertEquals(AgentPhase.CONNECTING, phase)
            assertNull(activeTool)
        }
        AgentRuntime.setVoiceLost(false)
        assertEquals(AgentPhase.LIVE, AgentRuntime.state.value.phase)

        // A connection that breaks after the end must not bring the session back.
        AgentRuntime.endSession()
        AgentRuntime.setVoiceLost(true)
        assertEquals(AgentPhase.IDLE, AgentRuntime.state.value.phase)
        assertFalse(AgentRuntime.state.value.voiceLost)
    }
}
