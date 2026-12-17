package dev.droiddive.android.agent

/**
 * Pure-JVM half-duplex echo-gate state machine (no Android dependencies, no timers).
 *
 * Implements the alpha.2 audio design in `docs/technical/AUDIO_ECHO_FIX.md`. All time values are
 * injected monotonic milliseconds (e.g. `SystemClock.elapsedRealtime()`). The caller (AgentSession)
 * drives a ~100 ms ticker with [tick] and reports media events with [onModelAudio],
 * [onTurnComplete], [onInterrupted], [onManualInterrupt] and [touch]. Every transition returns a
 * [GateDecision] snapshot. All public methods are thread-safe (`@Synchronized`).
 *
 * States:
 * - [State.LISTENING]: mic live, no silence. Accepted server audio enters [State.AGENT_AUDIO].
 *   A stray `interrupted` keeps LISTENING but sets [GateDecision.dropServerAudio] until the next
 *   final `turnComplete` or [INTERRUPTED_DROP_SETTLE_MS].
 * - [State.AGENT_AUDIO]: entered on the first accepted audio chunk *before* it is enqueued for
 *   playback; mic is replaced with silent PCM ([GateDecision.sendSilence] = true). More audio
 *   updates `lastServerAt`. A final `turnComplete` while playback is still draining keeps the
 *   gate closed until `!hasPending && remainingMs <= 0`, then starts [State.TAIL] (450 ms).
 *   `interactionStatus == IN_PROGRESS` keeps AGENT_AUDIO even when drained. Server `interrupted`
 *   (caller flushes playback) enters TAIL immediately and drops late audio until final
 *   `turnComplete`/1 s settle. Watchdogs: drained + 3 s without a server event -> TAIL;
 *   IN_PROGRESS + 30 s without activity (`touch()` on tool call/response) -> TAIL.
 *   New audio arriving while a prior `turnComplete` left audio pending sets
 *   [GateDecision.flushBeforePlay] = true so the caller flushes stale audio before enqueueing the
 *   new turn.
 * - [State.TAIL]: silent 450 ms after both idle and drained. Expiry -> LISTENING.
 *   `dropServerAudio` audio is ignored; accepted audio re-enters AGENT_AUDIO;
 *   `turnComplete(IN_PROGRESS)` re-enters AGENT_AUDIO.
 * - [State.MANUAL_INTERRUPT]: from AGENT_AUDIO while audible and unmuted. Silence for
 *   [MANUAL_TAIL_MS] (250 ms), then real mic resumes while [GateDecision.dropServerAudio] may
 *   still be true until final `turnComplete` (IDLE), `interrupted` + [INTERRUPTED_DROP_SETTLE_MS],
 *   or [MANUAL_DROP_TIMEOUT_MS] (3 s). If the server turn was already IDLE when interrupted,
 *   drop is false immediately. Accepted audio while drop is false re-enters AGENT_AUDIO.
 *   `turnComplete(IN_PROGRESS)` keeps an existing drop. Second taps during the 250 ms tail are
 *   no-ops (the guard returns the unchanged MANUAL_INTERRUPT decision; callers check
 *   [GateDecision.state]/[GateDecision.sendSilence]).
 *
 * `flushBeforePlay` is one-shot: it is delivered on the decision returned by the call that
 * detected it (normally [onModelAudio]).
 */
class EchoGuard {
    enum class State {
        LISTENING,
        AGENT_AUDIO,
        TAIL,
        MANUAL_INTERRUPT,
    }

    data class GateDecision(
        val state: State,
        val sendSilence: Boolean,
        val dropServerAudio: Boolean,
        val agentAudioActive: Boolean,
        val flushBeforePlay: Boolean,
    )

    private var currentState: State = State.LISTENING

    /** Final (IDLE/absent) turnComplete was received for the current AGENT_AUDIO turn. */
    private var turnComplete: Boolean = false

    /** Last turnComplete carried interactionStatus IN_PROGRESS. */
    private var interactionInProgress: Boolean = false

    private var lastServerAtMs: Long = 0L
    private var tailUntilMs: Long = 0L
    private var manualTailUntilMs: Long = 0L
    private var dropServerAudio: Boolean = false
    private var dropUntilMs: Long = 0L
    private var pendingFlush: Boolean = false

    val state: State
        @Synchronized get() = currentState

    val isDropServerAudio: Boolean
        @Synchronized get() = dropServerAudio

    /** True while the 250 ms silent/real-mic manual-interrupt tail is still active. */
    @Synchronized
    fun isManualTailActive(now: Long): Boolean =
        currentState == State.MANUAL_INTERRUPT && now < manualTailUntilMs

    /**
     * Advances timers/watchdogs/transitions at [now] and returns the resulting decision.
     * Call every ~100 ms from the session ticker and/or from the mic callback.
     */
    @Synchronized
    fun tick(
        now: Long,
        hasPendingAudio: Boolean = false,
        remainingPlaybackMs: Long = 0L,
    ): GateDecision {
        advanceLocked(now, hasPendingAudio, remainingPlaybackMs)
        return buildDecisionLocked(now, hasPendingAudio, remainingPlaybackMs, consumeFlush = true)
    }

    /**
     * Reports one or more server audio chunks (accepted unless [dropServerAudio] is set).
     * Transitions to [State.AGENT_AUDIO] and sets `sendSilence` before the caller enqueues
     * playback. When a prior final `turnComplete` still has audio pending, returns
     * `flushBeforePlay = true` so the caller flushes stale audio before playing this new turn.
     *
     * @param hasPendingAudio playback state *before* the new chunks are enqueued.
     */
    @Synchronized
    fun onModelAudio(
        now: Long,
        hasPendingAudio: Boolean = true,
        remainingPlaybackMs: Long = 0L,
    ): GateDecision = onServerAudio(now, hasPendingAudio, remainingPlaybackMs)

    /** Alias of [onModelAudio] using explicit server-audio naming. */
    @Synchronized
    fun onServerAudio(
        now: Long,
        hasPendingAudio: Boolean = true,
        remainingPlaybackMs: Long = 0L,
    ): GateDecision {
        advanceLocked(now, hasPendingAudio, remainingPlaybackMs)
        val audible = hasPendingAudio || remainingPlaybackMs > 0L
        if (dropServerAudio) {
            // Late/ignored audio: never transitions, never flushes, never updates lastServer.
            return buildDecisionLocked(now, hasPendingAudio, remainingPlaybackMs, consumeFlush = true)
        }
        when (currentState) {
            State.LISTENING -> {
                currentState = State.AGENT_AUDIO
                turnComplete = false
                interactionInProgress = false
                lastServerAtMs = now
            }

            State.AGENT_AUDIO -> {
                if (turnComplete && audible) {
                    // New-turn audio arrived while the previous turn's queued audio is audible:
                    // the caller must flush stale playback before playing the new turn.
                    pendingFlush = true
                }
                if (turnComplete) {
                    turnComplete = false
                    interactionInProgress = false
                }
                lastServerAtMs = now
            }

            State.TAIL -> {
                // Accepted new-turn audio during the silent tail re-enters AGENT_AUDIO.
                currentState = State.AGENT_AUDIO
                turnComplete = false
                interactionInProgress = false
                lastServerAtMs = now
                if (audible) pendingFlush = true
            }

            State.MANUAL_INTERRUPT -> {
                // Only reachable with dropServerAudio == false (checked above): real mic has
                // resumed and a new/post-interrupt turn audio accepted.
                currentState = State.AGENT_AUDIO
                turnComplete = false
                interactionInProgress = false
                lastServerAtMs = now
                if (audible) pendingFlush = true
            }
        }
        return buildDecisionLocked(now, hasPendingAudio, remainingPlaybackMs, consumeFlush = true)
    }

    /**
     * Handles `serverContent.turnComplete`.
     *
     * @param interactionInProgress true when `interactionStatus == IN_PROGRESS` (stays gated even
     *   if drained; in [State.TAIL] re-enters AGENT_AUDIO; keeps any existing manual drop).
     * @param hasPendingAudio playback state at [now].
     * @param remainingPlaybackMs estimated remaining playback at [now].
     */
    @Synchronized
    fun onTurnComplete(
        now: Long,
        interactionInProgress: Boolean,
        hasPendingAudio: Boolean,
        remainingPlaybackMs: Long,
    ): GateDecision {
        val drained = !hasPendingAudio && remainingPlaybackMs <= 0L
        advanceLocked(now, hasPendingAudio, remainingPlaybackMs)
        lastServerAtMs = now
        if (interactionInProgress) {
            this.interactionInProgress = true
            turnComplete = false
            when (currentState) {
                State.LISTENING -> Unit
                State.AGENT_AUDIO -> Unit // stay, even if drained
                State.TAIL -> {
                    // IN_PROGRESS re-enters AGENT_AUDIO (gate closed again).
                    currentState = State.AGENT_AUDIO
                }
                State.MANUAL_INTERRUPT -> Unit // IN_PROGRESS keeps an existing drop; state stays
            }
        } else {
            this.interactionInProgress = false
            // Final IDLE/absent turnComplete resolves any drop (late chunks are over).
            dropServerAudio = false
            dropUntilMs = 0L
            when (currentState) {
                State.AGENT_AUDIO -> {
                    turnComplete = true
                    if (drained) enterTailLocked(now)
                }
                State.TAIL -> {
                    turnComplete = false
                }
                State.LISTENING -> {
                    turnComplete = false
                }
                State.MANUAL_INTERRUPT -> {
                    turnComplete = false
                    if (now >= manualTailUntilMs) currentState = State.LISTENING
                }
            }
        }
        advanceLocked(now, hasPendingAudio, remainingPlaybackMs)
        return buildDecisionLocked(now, hasPendingAudio, remainingPlaybackMs, consumeFlush = true)
    }

    /** Convenience overload matching the initial squad contract (hasPending derived from remaining). */
    @Synchronized
    fun onTurnComplete(
        now: Long,
        interactionInProgress: Boolean,
        remainingPlaybackMs: Long,
    ): GateDecision =
        onTurnComplete(now, interactionInProgress, remainingPlaybackMs > 0L, remainingPlaybackMs)

    /**
     * Handles a server `interrupted` event. The caller must flush [AudioOutput] playback before
     * or around this call. In AGENT_AUDIO/TAIL this enters TAIL for [TAIL_MS] and drops late
     * server audio until final `turnComplete` or [INTERRUPTED_DROP_SETTLE_MS]. A stray
     * interrupted in LISTENING stays in LISTENING while dropping; in MANUAL_INTERRUPT it keeps
     * the manual state and tightens the drop deadline to `interrupted + 1 s` (capped by the
     * existing drop deadline).
     */
    @Synchronized
    fun onInterrupted(
        now: Long,
        hasPendingAudio: Boolean = false,
        remainingPlaybackMs: Long = 0L,
    ): GateDecision {
        advanceLocked(now, hasPendingAudio, remainingPlaybackMs)
        lastServerAtMs = now
        pendingFlush = false
        when (currentState) {
            State.LISTENING -> {
                // Stray interrupted: stay listening, ignore the mic echo; drop late audio.
                dropServerAudio = true
                dropUntilMs = now + INTERRUPTED_DROP_SETTLE_MS
            }

            State.AGENT_AUDIO, State.TAIL -> {
                currentState = State.TAIL
                tailUntilMs = now + TAIL_MS
                turnComplete = false
                interactionInProgress = false
                dropServerAudio = true
                dropUntilMs = now + INTERRUPTED_DROP_SETTLE_MS
            }

            State.MANUAL_INTERRUPT -> {
                dropServerAudio = true
                val settleUntil = now + INTERRUPTED_DROP_SETTLE_MS
                dropUntilMs =
                    if (dropUntilMs > 0L) minOf(dropUntilMs, settleUntil) else settleUntil
            }
        }
        return buildDecisionLocked(now, hasPendingAudio, remainingPlaybackMs, consumeFlush = true)
    }

    /**
     * Handles a manual barge-in tap. Only accepted from [State.AGENT_AUDIO] while audible
     * (`hasPendingAudio || remainingPlaybackMs > 0`); otherwise returns the unchanged decision
     * (no-op). On acceptance: enters MANUAL_INTERRUPT, silent tail for [MANUAL_TAIL_MS], and
     * starts dropping server audio unless the current server turn was already final IDLE
     * (`turnComplete` received with `interactionProgress == false`).
     *
     * The caller is responsible for calling `AudioOutput.interrupt()` and for keeping the mic
     * unmuted (no `audioStreamEnd`).
     */
    @Synchronized
    fun onManualInterrupt(
        now: Long,
        hasPendingAudio: Boolean = true,
        remainingPlaybackMs: Long = 0L,
    ): GateDecision {
        advanceLocked(now, hasPendingAudio, remainingPlaybackMs)
        val audible = hasPendingAudio || remainingPlaybackMs > 0L
        if (currentState != State.AGENT_AUDIO || !audible) {
            return buildDecisionLocked(now, hasPendingAudio, remainingPlaybackMs, consumeFlush = true)
        }
        val alreadyIdle = turnComplete && !interactionInProgress
        currentState = State.MANUAL_INTERRUPT
        manualTailUntilMs = now + MANUAL_TAIL_MS
        turnComplete = false
        interactionInProgress = false
        pendingFlush = false
        lastServerAtMs = now
        dropServerAudio = !alreadyIdle
        dropUntilMs = if (dropServerAudio) now + MANUAL_DROP_TIMEOUT_MS else 0L
        return buildDecisionLocked(now, hasPendingAudio, remainingPlaybackMs, consumeFlush = true)
    }

    /** Resets the IN_PROGRESS / missing-turnComplete watchdog clock (toolCall/toolResponse). */
    @Synchronized
    fun touch(now: Long) {
        lastServerAtMs = now
    }

    /**
     * Clears timers, drop and state from any state, returning to [State.LISTENING]
     * (session teardown / restart).
     */
    @Synchronized
    fun stop(): GateDecision {
        currentState = State.LISTENING
        turnComplete = false
        interactionInProgress = false
        lastServerAtMs = 0L
        tailUntilMs = 0L
        manualTailUntilMs = 0L
        dropServerAudio = false
        dropUntilMs = 0L
        pendingFlush = false
        return GateDecision(
            state = State.LISTENING,
            sendSilence = false,
            dropServerAudio = false,
            agentAudioActive = false,
            flushBeforePlay = false,
        )
    }

    /** Alias of [stop]. */
    @Synchronized
    fun reset(): GateDecision = stop()

    private fun advanceLocked(now: Long, hasPendingAudio: Boolean, remainingPlaybackMs: Long) {
        val drained = !hasPendingAudio && remainingPlaybackMs <= 0L
        if (dropServerAudio && dropUntilMs > 0L && now >= dropUntilMs) {
            dropServerAudio = false
            dropUntilMs = 0L
        }
        when (currentState) {
            State.LISTENING -> Unit

            State.AGENT_AUDIO -> {
                if (interactionInProgress) {
                    if (drained && now - lastServerAtMs >= IN_PROGRESS_WATCHDOG_MS) {
                        enterTailLocked(now)
                    }
                } else if (turnComplete) {
                    if (drained) enterTailLocked(now)
                } else {
                    // Missing turnComplete / interrupted watchdog: drained + 3 s no server event.
                    if (drained && now - lastServerAtMs >= MISSING_TURN_COMPLETE_WATCHDOG_MS) {
                        enterTailLocked(now)
                    }
                }
            }

            State.TAIL -> {
                if (now >= tailUntilMs) {
                    currentState = State.LISTENING
                    // dropServerAudio (if any, e.g. interrupted's 1 s settle) is resolved above
                    // or in a later tick while LISTENING.
                }
            }

            State.MANUAL_INTERRUPT -> {
                if (now >= manualTailUntilMs && !dropServerAudio) {
                    currentState = State.LISTENING
                }
            }
        }
        // Drop may have expired this tick while tail was already over.
        if (currentState == State.MANUAL_INTERRUPT && now >= manualTailUntilMs && !dropServerAudio) {
            currentState = State.LISTENING
        }
    }

    private fun enterTailLocked(now: Long) {
        currentState = State.TAIL
        tailUntilMs = now + TAIL_MS
        turnComplete = false
        interactionInProgress = false
    }

    private fun buildDecisionLocked(
        now: Long,
        hasPendingAudio: Boolean,
        remainingPlaybackMs: Long,
        consumeFlush: Boolean,
    ): GateDecision {
        val audible = hasPendingAudio || remainingPlaybackMs > 0L
        val sendSilence =
            when (currentState) {
                State.AGENT_AUDIO, State.TAIL -> true
                State.MANUAL_INTERRUPT -> now < manualTailUntilMs
                State.LISTENING -> false
            }
        val flush = pendingFlush
        if (consumeFlush) pendingFlush = false
        return GateDecision(
            state = currentState,
            sendSilence = sendSilence,
            dropServerAudio = dropServerAudio,
            agentAudioActive = currentState == State.AGENT_AUDIO && audible,
            flushBeforePlay = flush,
        )
    }

    companion object {
        /** Echo tail after final turnCompletion and playback drain (also used after interrupted). */
        const val TAIL_MS: Long = 450L

        /** Alias for [TAIL_MS] matching the earlier squad contract name. */
        const val SILENT_TAIL_MS: Long = TAIL_MS

        /** Silent speaker tail after a manual barge-in tap. */
        const val MANUAL_TAIL_MS: Long = 250L

        /** Watchdog fallback after last server event when playback is drained and turnComplete is missing. */
        const val MISSING_TURN_COMPLETE_WATCHDOG_MS: Long = 3_000L

        /** Watchdog fallback for an IN_PROGRESS interaction with no server activity (tool gaps touch()). */
        const val IN_PROGRESS_WATCHDOG_MS: Long = 30_000L

        /** Late-audio drop settle after a server `interrupted` event. */
        const val INTERRUPTED_DROP_SETTLE_MS: Long = 1_000L

        /** Maximum drop window after a manual interrupt if no turnComplete/interrupted resolves it. */
        const val MANUAL_DROP_TIMEOUT_MS: Long = 3_000L

        /** 100 ms of 16 kHz mono PCM16 zeros. */
        const val SILENT_CHUNK_BYTES: Int = 3_200
    }
}
