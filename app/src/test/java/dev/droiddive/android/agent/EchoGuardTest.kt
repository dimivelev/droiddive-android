package dev.droiddive.android.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for [EchoGuard] (alpha.2 half-duplex echo gate), written against the final
 * state-machine API used by AgentSession.
 */
class EchoGuardTest {
    private val t0 = 10_000L

    private fun gated(t: Long = t0): EchoGuard =
        EchoGuard().apply {
            onModelAudio(t, hasPendingAudio = false, remainingPlaybackMs = 0L)
            tick(t, hasPendingAudio = true, remainingPlaybackMs = 1_500L)
        }

    @Test
    fun initialStateIsListeningWithLiveMic() {
        val g = EchoGuard()
        val d = g.tick(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.LISTENING, d.state)
        assertFalse(d.sendSilence)
        assertFalse(d.dropServerAudio)
        assertFalse(d.agentAudioActive)
        assertEquals(EchoGuard.State.LISTENING, g.state)
    }

    @Test
    fun firstAudioGatesMicBeforePlayback() {
        val g = EchoGuard()
        val d = g.onModelAudio(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, d.state)
        assertTrue(d.sendSilence)
        assertFalse(d.dropServerAudio)
        // No audio was audible at the instant the chunk arrived; after enqueueing it is audible.
        assertFalse(d.agentAudioActive)
        val playing = g.tick(t0 + 50, hasPendingAudio = true, remainingPlaybackMs = 1_000L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, playing.state)
        assertTrue(playing.sendSilence)
        assertTrue(playing.agentAudioActive)
    }

    @Test
    fun earlyTurnCompleteWaitsForPlaybackDrainThen450msTail() {
        val g = EchoGuard()
        g.onModelAudio(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        val early = g.onTurnComplete(t0 + 500, interactionInProgress = false, hasPendingAudio = true, remainingPlaybackMs = 2_000L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, early.state)
        assertTrue(early.sendSilence)
        assertTrue(early.agentAudioActive)

        // Still draining at t0+2000 -> gate stays in AGENT_AUDIO.
        val draining = g.tick(t0 + 2_000, hasPendingAudio = true, remainingPlaybackMs = 500L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, draining.state)
        assertTrue(draining.sendSilence)

        // Drain completes at t0+2500 -> TAIL starts, not LISTENING yet.
        val tailStart = g.tick(t0 + 2_500, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.TAIL, tailStart.state)
        assertTrue(tailStart.sendSilence)
        assertFalse(tailStart.agentAudioActive)

        // Tail boundary: 450 ms.
        val beforeEnd = g.tick(t0 + 2_500 + 449, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.TAIL, beforeEnd.state)
        assertTrue(beforeEnd.sendSilence)
        val afterEnd = g.tick(t0 + 2_500 + 450, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.LISTENING, afterEnd.state)
        assertFalse(afterEnd.sendSilence)
    }

    @Test
    fun turnCompleteWhenAlreadyDrainedStartsTailImmediately() {
        val g = EchoGuard()
        g.onModelAudio(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        g.tick(t0 + 100, hasPendingAudio = false, remainingPlaybackMs = 0L)
        val d = g.onTurnComplete(t0 + 200, interactionInProgress = false, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.TAIL, d.state)
        assertTrue(d.sendSilence)
        assertEquals(EchoGuard.State.TAIL, g.tick(t0 + 649, false, 0L).state)
        assertEquals(EchoGuard.State.LISTENING, g.tick(t0 + 650, false, 0L).state)
    }

    @Test
    fun inProgressKeepsGateClosedEvenWhenDrainedUntilWatchdog() {
        val g = EchoGuard()
        g.onModelAudio(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        val d = g.onTurnComplete(t0 + 100, interactionInProgress = true, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, d.state)
        assertTrue(d.sendSilence)
        assertFalse(d.agentAudioActive)

        // No release while background reasoning continues.
        assertEquals(EchoGuard.State.AGENT_AUDIO, g.tick(t0 + 5_000, false, 0L).state)
        assertEquals(EchoGuard.State.AGENT_AUDIO, g.tick(t0 + 29_000, false, 0L).state)

        // touch() (tool call/response) resets the 30 s IN_PROGRESS watchdog.
        g.touch(t0 + 10_000)
        assertEquals(EchoGuard.State.AGENT_AUDIO, g.tick(t0 + 39_999, false, 0L).state)
        val timedOut = g.tick(t0 + 40_000, false, 0L)
        assertEquals(EchoGuard.State.TAIL, timedOut.state)
        assertTrue(timedOut.sendSilence)
        assertEquals(EchoGuard.State.LISTENING, g.tick(t0 + 40_450, false, 0L).state)
    }

    @Test
    fun missingTurnCompleteWatchdogReleasesAfter3Seconds() {
        val g = EchoGuard()
        g.onModelAudio(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, g.tick(t0 + 2_999, false, 0L).state)
        val tail = g.tick(t0 + 3_000, false, 0L)
        assertEquals(EchoGuard.State.TAIL, tail.state)
        assertTrue(tail.sendSilence)
        assertEquals(EchoGuard.State.LISTENING, g.tick(t0 + 3_450, false, 0L).state)
    }

    @Test
    fun newAudioDuringTailReentersAgentAudio() {
        val g = gated()
        g.onTurnComplete(t0 + 100, interactionInProgress = false, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.TAIL, g.tick(t0 + 150, false, 0L).state)
        val d = g.onModelAudio(t0 + 300, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, d.state)
        assertTrue(d.sendSilence)
        assertFalse(d.flushBeforePlay)
    }

    @Test
    fun newTurnAudioWhilePriorTurnStillAudibleRequestsFlushBeforePlay() {
        val g = EchoGuard()
        g.onModelAudio(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        g.onTurnComplete(t0 + 100, interactionInProgress = false, hasPendingAudio = true, remainingPlaybackMs = 2_000L)
        val d = g.onModelAudio(t0 + 500, hasPendingAudio = true, remainingPlaybackMs = 1_500L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, d.state)
        assertTrue(d.sendSilence)
        assertTrue(d.flushBeforePlay)
        // One-shot: next tick does not repeat the flush request.
        assertFalse(g.tick(t0 + 600, true, 1_400L).flushBeforePlay)
    }

    @Test
    fun interruptedDropsLateServerAudioUntilSettleAndTail() {
        val g = EchoGuard()
        g.onModelAudio(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        val interrupted = g.onInterrupted(t0 + 100, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.TAIL, interrupted.state)
        assertTrue(interrupted.sendSilence)
        assertTrue(interrupted.dropServerAudio)

        val dropped = g.onModelAudio(t0 + 200, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.TAIL, dropped.state)
        assertTrue(dropped.dropServerAudio)

        // 450 ms tail ends at +550 but drop settle lasts 1 s: still dropping until t0+1100.
        val stillDropping = g.tick(t0 + 1_099, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertTrue(stillDropping.dropServerAudio)
        val settled = g.tick(t0 + 1_100, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertFalse(settled.dropServerAudio)
        assertEquals(EchoGuard.State.LISTENING, settled.state)
    }

    @Test
    fun interruptedResolvedByFinalTurnComplete() {
        val g = EchoGuard()
        g.onModelAudio(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        g.onInterrupted(t0 + 100, hasPendingAudio = false, remainingPlaybackMs = 0L)
        val d = g.onTurnComplete(t0 + 200, interactionInProgress = false, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertFalse(d.dropServerAudio)
        assertEquals(EchoGuard.State.TAIL, d.state)
        assertTrue(d.sendSilence)
    }

    @Test
    fun strayInterruptedWhileListeningDropsLateAudioForOneSecond() {
        val g = EchoGuard()
        val d = g.onInterrupted(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.LISTENING, d.state)
        assertFalse(d.sendSilence)
        assertTrue(d.dropServerAudio)

        val dropped = g.onModelAudio(t0 + 100, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.LISTENING, dropped.state)
        assertTrue(dropped.dropServerAudio)

        val after = g.tick(t0 + 1_000, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertFalse(after.dropServerAudio)
        val accepted = g.onModelAudio(t0 + 1_100, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, accepted.state)
    }

    @Test
    fun manualInterruptGates250msThenResumesMicWhileDroppingLateAudio() {
        val g = gated()
        val d = g.onManualInterrupt(t0 + 200, hasPendingAudio = true, remainingPlaybackMs = 1_200L)
        assertEquals(EchoGuard.State.MANUAL_INTERRUPT, d.state)
        assertTrue(d.sendSilence)
        assertTrue(d.dropServerAudio)
        assertFalse(d.agentAudioActive)

        assertEquals(EchoGuard.State.MANUAL_INTERRUPT, g.tick(t0 + 449, false, 0L).state)
        assertTrue(g.tick(t0 + 449, false, 0L).sendSilence)

        // After the 250 ms silent tail the real mic resumes even while late audio is dropped.
        val resumed = g.tick(t0 + 450, false, 0L)
        assertEquals(EchoGuard.State.MANUAL_INTERRUPT, resumed.state)
        assertFalse(resumed.sendSilence)
        assertTrue(resumed.dropServerAudio)

        val dropped = g.onModelAudio(t0 + 500, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.MANUAL_INTERRUPT, dropped.state)
        assertTrue(dropped.dropServerAudio)

        val resolved = g.onTurnComplete(t0 + 600, interactionInProgress = false, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertFalse(resolved.dropServerAudio)
        assertEquals(EchoGuard.State.LISTENING, resolved.state)
        assertFalse(resolved.sendSilence)
    }

    @Test
    fun manualInterruptWhenTurnAlreadyIdleDoesNotDropNewAudio() {
        val g = EchoGuard()
        g.onModelAudio(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        g.onTurnComplete(t0 + 100, interactionInProgress = false, hasPendingAudio = true, remainingPlaybackMs = 2_000L)
        val d = g.onManualInterrupt(t0 + 200, hasPendingAudio = true, remainingPlaybackMs = 1_800L)
        assertEquals(EchoGuard.State.MANUAL_INTERRUPT, d.state)
        assertTrue(d.sendSilence)
        assertFalse(d.dropServerAudio)

        val listening = g.tick(t0 + 450, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.LISTENING, listening.state)
        assertFalse(listening.sendSilence)
        val accepted = g.onModelAudio(t0 + 600, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, accepted.state)
    }

    @Test
    fun manualInterruptRejectedWhenNotAudible() {
        val g = EchoGuard()
        g.onModelAudio(t0, hasPendingAudio = false, remainingPlaybackMs = 0L)
        // Not audible (no pending audio, zero remaining) -> no manual interrupt.
        val d = g.onManualInterrupt(t0 + 50, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, d.state)
        assertFalse(g.isManualTailActive(t0 + 50))
    }

    @Test
    fun secondTapDuringManualTailIsNoOp() {
        val g = gated()
        g.onManualInterrupt(t0 + 200, hasPendingAudio = true, remainingPlaybackMs = 1_000L)
        val before = g.tick(t0 + 300, hasPendingAudio = false, remainingPlaybackMs = 0L)
        val again = g.onManualInterrupt(t0 + 300, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.MANUAL_INTERRUPT, again.state)
        assertTrue(again.sendSilence)
        assertEquals(before.dropServerAudio, again.dropServerAudio)
        assertTrue(g.isManualTailActive(t0 + 300))
        assertFalse(g.isManualTailActive(t0 + 450))
    }

    @Test
    fun manualDropTimesOutAfter3Seconds() {
        val g = gated()
        g.onManualInterrupt(t0 + 200, hasPendingAudio = true, remainingPlaybackMs = 1_000L)
        val holding = g.tick(t0 + 3_199, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.MANUAL_INTERRUPT, holding.state)
        assertTrue(holding.dropServerAudio)
        assertFalse(holding.sendSilence)
        val timedOut = g.tick(t0 + 3_200, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.LISTENING, timedOut.state)
        assertFalse(timedOut.dropServerAudio)
    }

    @Test
    fun interruptedDuringManualInterruptTightensDropDeadline() {
        val g = gated()
        g.onManualInterrupt(t0 + 200, hasPendingAudio = true, remainingPlaybackMs = 1_000L)
        val d = g.onInterrupted(t0 + 500, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.MANUAL_INTERRUPT, d.state)
        assertTrue(d.dropServerAudio)
        assertFalse(d.sendSilence) // 250 ms manual tail already elapsed

        assertTrue(g.tick(t0 + 1_499, false, 0L).dropServerAudio)
        val settled = g.tick(t0 + 1_500, false, 0L)
        assertFalse(settled.dropServerAudio)
        assertEquals(EchoGuard.State.LISTENING, settled.state)
    }

    @Test
    fun inProgressTurnCompleteDuringTailReentersAgentAudio() {
        val g = gated()
        g.onTurnComplete(t0 + 100, interactionInProgress = false, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.TAIL, g.tick(t0 + 150, false, 0L).state)
        val d = g.onTurnComplete(t0 + 200, interactionInProgress = true, hasPendingAudio = false, remainingPlaybackMs = 0L)
        assertEquals(EchoGuard.State.AGENT_AUDIO, d.state)
        assertTrue(d.sendSilence)
    }

    @Test
    fun stopAndResetClearEveryState() {
        val g = gated()
        g.onManualInterrupt(t0 + 200, hasPendingAudio = true, remainingPlaybackMs = 1_000L)
        val d = g.stop()
        assertEquals(EchoGuard.State.LISTENING, d.state)
        assertFalse(d.sendSilence)
        assertFalse(d.dropServerAudio)
        assertFalse(d.agentAudioActive)
        val after = g.tick(t0 + 900, false, 0L)
        assertEquals(EchoGuard.State.LISTENING, after.state)
        assertFalse(after.dropServerAudio)
        assertEquals(EchoGuard.State.LISTENING, g.reset().state)
    }

    @Test
    fun constantsMatchAudioDesign() {
        assertEquals(450L, EchoGuard.TAIL_MS)
        assertEquals(450L, EchoGuard.SILENT_TAIL_MS)
        assertEquals(250L, EchoGuard.MANUAL_TAIL_MS)
        assertEquals(3_000L, EchoGuard.MISSING_TURN_COMPLETE_WATCHDOG_MS)
        assertEquals(30_000L, EchoGuard.IN_PROGRESS_WATCHDOG_MS)
        assertEquals(1_000L, EchoGuard.INTERRUPTED_DROP_SETTLE_MS)
        assertEquals(3_000L, EchoGuard.MANUAL_DROP_TIMEOUT_MS)
        assertEquals(3_200, EchoGuard.SILENT_CHUNK_BYTES)
    }
}
