package dev.droiddive.android.overlay

import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.TaskMode
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.Signal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BarWordsTest {
    private fun task(
        phase: TaskPhase,
        status: String = "",
        step: Int = 0,
        pending: RequestKind? = null,
        verified: Boolean = false,
        mode: TaskMode = TaskMode.ACT,
    ) = TaskState("t", 1, "goal", phase, step, status, pending?.let { PendingRequest("r", it, "?") }, verified, mode)

    @Test
    fun everyVoicePhaseHasItsRow() {
        val expected =
            mapOf(
                AgentPhase.IDLE to VoiceLook(Signal.OFF, "Off", "It can’t hear or see", "Start", VoiceAction.START),
                AgentPhase.CONNECTING to
                    VoiceLook(Signal.CONNECTING, "Connecting", "Not listening yet", "Cancel", VoiceAction.CANCEL),
                AgentPhase.LIVE to VoiceLook(Signal.LISTENING, "Listening", "Say what you need", "Mute", VoiceAction.MUTE),
                AgentPhase.THINKING to
                    VoiceLook(Signal.THINKING, "Thinking", "Working out an answer", "Mute", VoiceAction.MUTE),
                AgentPhase.SPEAKING to
                    VoiceLook(Signal.SPEAKING, "Speaking", "You can cut in", "Interrupt", VoiceAction.INTERRUPT),
                AgentPhase.ERROR to
                    VoiceLook(Signal.FAILED, "No voice", "Check the internet", "Try again", VoiceAction.START),
            )
        for (phase in AgentPhase.entries) assertEquals(expected[phase], voiceLook(AgentUiState(phase)))
    }

    @Test
    fun aKnownErrorIsNotBlamedOnTheInternet() {
        fun line(error: String?) = voiceLook(AgentUiState(AgentPhase.ERROR, lastError = error)).line
        assertEquals("Check the internet", line(null))
        assertEquals("Check the internet", line(" "))
        assertEquals("It can’t hear or see", line("The API key is not valid."))
    }

    @Test
    fun aLostVoiceIsReconnectingAndNotConnecting() {
        val look = voiceLook(AgentUiState(AgentPhase.CONNECTING, voiceLost = true))
        assertEquals(VoiceLook(Signal.RECONNECTING, "Reconnecting", "It can’t hear you yet", "Mute", VoiceAction.MUTE), look)
    }

    @Test
    fun aMutedBarSaysThatItSeesTheScreenOnlyWithoutATaskModel() {
        val muted = AgentUiState(AgentPhase.LIVE, micMuted = true)
        assertEquals(
            VoiceLook(Signal.MUTED, "Mic off", "It still sees the screen", "Unmute", VoiceAction.UNMUTE),
            voiceLook(muted),
        )
        assertEquals("It can’t hear you", voiceLook(muted.copy(taskModel = true)).line)
    }

    /** AgentSession.toggleMute only unmutes while the microphone is off, whatever else happens. */
    @Test
    fun theButtonSaysUnmuteInEveryConnectedStateWhileMuted() {
        for (phase in listOf(AgentPhase.LIVE, AgentPhase.THINKING, AgentPhase.SPEAKING)) {
            val look = voiceLook(AgentUiState(phase, micMuted = true))
            assertEquals("Unmute", look.button)
            assertEquals(VoiceAction.UNMUTE, look.action)
        }
        assertEquals("It can’t hear you", voiceLook(AgentUiState(AgentPhase.SPEAKING, micMuted = true)).line)
        assertEquals(
            VoiceAction.UNMUTE,
            voiceLook(AgentUiState(AgentPhase.CONNECTING, micMuted = true, voiceLost = true)).action,
        )
    }

    @Test
    fun everyTaskPhaseHasItsSignalAndGround() {
        val expected =
            mapOf(
                TaskPhase.ACCEPTED to ("Starting" to Signal.STARTING),
                TaskPhase.RUNNING to ("Working" to Signal.RUNNING),
                TaskPhase.WAITING_INPUT to ("Question" to Signal.ASKING),
                TaskPhase.WAITING_CONFIRMATION to ("Your OK?" to Signal.APPROVE),
                TaskPhase.PAUSED to ("Paused" to Signal.PAUSED),
                TaskPhase.STOPPING to ("Stopping" to Signal.STOPPING),
                TaskPhase.STOPPED to ("Stopped" to Signal.STOPPED),
                TaskPhase.COMPLETED to ("Done, unchecked" to Signal.UNVERIFIED),
                TaskPhase.FAILED to ("Didn’t work" to Signal.TASK_FAILED),
            )
        for (phase in TaskPhase.entries) {
            val look = taskLook(task(phase))
            assertEquals(expected[phase], look.word to look.signal)
        }
    }

    @Test
    fun everyActiveTaskCanBeStopped() {
        for (phase in TaskPhase.entries) {
            val button = if (phase.isTerminal) TaskButton.CLOSE else TaskButton.STOP_TASK
            assertEquals(button, taskLook(task(phase)).button)
        }
    }

    @Test
    fun theKindOfRequestDecidesAndIsAlwaysYellow() {
        val expected =
            mapOf(
                RequestKind.CONFIRMATION to ("Your OK?" to Signal.APPROVE),
                RequestKind.QUESTION to ("Question" to Signal.ASKING),
                RequestKind.DO_IT_YOURSELF to ("Your turn" to Signal.YOURSELF),
            )
        for (kind in RequestKind.entries) {
            val phase = if (kind == RequestKind.CONFIRMATION) TaskPhase.WAITING_CONFIRMATION else TaskPhase.WAITING_INPUT
            // The status is still that of the step before.
            val look = taskLook(task(phase, status = "Tapping", step = 3, pending = kind))
            assertEquals(expected[kind], look.word to look.signal)
            assertEquals("The task waits for you", look.line)
            assertEquals(Ground.YELLOW, look.signal.ground)
        }
    }

    @Test
    fun doneNeedsProofAndALookIsNeverUnchecked() {
        assertEquals(Signal.DONE, taskLook(task(TaskPhase.COMPLETED, verified = true)).signal)
        assertEquals(Signal.UNVERIFIED, taskLook(task(TaskPhase.COMPLETED)).signal)
        for (verified in listOf(true, false)) {
            val look = taskLook(task(TaskPhase.COMPLETED, "Two new messages", verified = verified, mode = TaskMode.LOOK))
            assertEquals(TaskLook(Signal.LOOKED, "Done", "Two new messages", TaskButton.CLOSE), look)
        }
    }

    @Test
    fun aRealStatusReplacesTheDefaultLineAndDoesNotRepeatTheWord() {
        fun line(phase: TaskPhase, status: String, step: Int = 0) = taskLook(task(phase, status, step)).line
        assertEquals("Step 4: typing", line(TaskPhase.RUNNING, "Typing", 4))
        assertEquals("Goal updated", line(TaskPhase.RUNNING, "Goal updated"))
        assertEquals("Getting the task ready", line(TaskPhase.ACCEPTED, "Starting"))
        assertEquals("Voice was away too long", line(TaskPhase.PAUSED, "Paused"))
        assertEquals("No new taps", line(TaskPhase.STOPPING, "Stopping"))
        assertEquals("It does nothing more", line(TaskPhase.STOPPED, "Stopped."))
        assertEquals(
            "The last action may already have gone through.",
            line(TaskPhase.STOPPED, "Stopped. The last action may already have gone through."),
        )
        assertEquals("Stopped before it started.", line(TaskPhase.STOPPED, "Stopped before it started."))
        assertEquals("The time limit was reached.", line(TaskPhase.FAILED, "The time limit was reached."))
    }

    @Test
    fun aRequestWithoutATaskHasACardButNothingToStop() {
        assertNull(taskLook(AgentUiState(AgentPhase.LIVE)))
        val request = PendingRequest("d", RequestKind.CONFIRMATION, "?")
        val alone = AgentUiState(AgentPhase.LIVE, directRequest = request)
        assertEquals(TaskLook(Signal.APPROVE, "Your OK?", "DroidDive waits for you", null), taskLook(alone))
        assertNull(taskLook(alone.copy(task = task(TaskPhase.STOPPED)))?.button)
        val beside = taskLook(alone.copy(task = task(TaskPhase.RUNNING)))
        // The voice model waits here, not the task.
        assertEquals(TaskLook(Signal.APPROVE, "Your OK?", "DroidDive waits for you", TaskButton.STOP_TASK), beside)
    }

    @Test
    fun theListeningBarOffersAVoiceAnswerOnlyForTheTasksOwnRequest() {
        fun line(kind: RequestKind) =
            voiceLook(AgentUiState(AgentPhase.LIVE, task = task(TaskPhase.WAITING_INPUT, pending = kind))).line
        assertEquals("Or say “yes” or “no”", line(RequestKind.CONFIRMATION))
        assertEquals("Or just say it", line(RequestKind.QUESTION))
        assertEquals("Say what you need", line(RequestKind.DO_IT_YOURSELF))
        val direct = PendingRequest("d", RequestKind.CONFIRMATION, "?")
        assertEquals("Say what you need", voiceLook(AgentUiState(AgentPhase.LIVE, directRequest = direct)).line)
    }

    @Test
    fun aStoneKeepsItsSizeOnlyWhileItShrinks() {
        assertEquals(300, stoneBoxHeight(needed = 300, shown = 76f, current = 76))
        assertEquals(300, stoneBoxHeight(needed = 76, shown = 299.4f, current = 300))
        assertEquals(76, stoneBoxHeight(needed = 76, shown = 76f, current = 300))
    }
}
