package dev.droiddive.android.service

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.droiddive.android.BuildConfig
import dev.droiddive.android.agent.AgentToolCatalog
import dev.droiddive.android.agent.AgentToolExecutor
import dev.droiddive.android.agent.EchoGuard
import dev.droiddive.android.agent.StopPhraseDetector
import dev.droiddive.android.agent.SystemPrompt
import dev.droiddive.android.agent.ToolCallRunner
import dev.droiddive.android.audio.AudioInput
import dev.droiddive.android.audio.AudioOutput
import dev.droiddive.android.capture.DeviceScreen
import dev.droiddive.android.capture.FrameStatus
import dev.droiddive.android.capture.ScreenObserver
import dev.droiddive.android.control.SafetyPolicy
import dev.droiddive.android.control.ScreenController
import dev.droiddive.android.control.UiChangeSource
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.debug.TaskTrace
import dev.droiddive.android.overlay.OverlayController
import dev.droiddive.android.protocol.LiveClient
import dev.droiddive.android.protocol.LiveProtocol
import dev.droiddive.android.protocol.ServerEvent
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentRuntime
import dev.droiddive.android.runtime.TranscriptRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * W14 live-session orchestrator for one Gemini Live session (alpha.2 integration).
 *
 * Owns screen capture (flicker-free accessibility window capture first, MediaProjection fallback
 * with ink-only hiding), microphone input, audio playback, the Live WebSocket client and
 * sequential tool execution. All session coroutines are children of a private SupervisorJob
 * parented to [scope], so [stop]/[finish] cancel only session work and never the service scope.
 *
 * Threading: [start]/[stop]/[toggleMute]/[sendText] are called from the main thread; [LiveClient]
 * listener callbacks arrive on OkHttp reader threads. [AgentRuntime] is thread-safe and
 * [OverlayController.render] posts to the main thread. [ToolCallRunner] runs tool calls one at a
 * time on [Dispatchers.IO]; the frame loop, echo ticker and session orchestration use background
 * dispatchers. Teardown is guarded by [ended] so cleanup and [onEnded] happen exactly once;
 * cleanup exceptions are swallowed and logs contain only lifecycle codes (never API keys, screen
 * frames, audio, or transcripts).
 */
class AgentSession(
    private val context: Context,
    private val screenController: ScreenController,
    private val changes: UiChangeSource?,
    private val overlay: OverlayController,
    private val screen: DeviceScreen,
    private val task: TaskLink,
    /** Removes stored keys from text shown to the user. */
    private val redact: (String) -> String,
    private val settings: AppSettings,
    private val apiKey: String,
    private val scope: CoroutineScope,
    private val onEnded: (String?) -> Unit = {},
    private val clientFactory: ((LiveClient.Listener) -> LiveClient)? = null,
) {
    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private val ended = AtomicBoolean(false)
    private val streamsStarted = AtomicBoolean(false)
    private val micStarted = AtomicBoolean(false)
    private val consecutiveToolCalls = AtomicInteger(0)
    private val stopPhrases = StopPhraseDetector()
    private val lifecycleLock = Any()
    private val echoLock = Any()
    private val echoGuard = EchoGuard()

    @Volatile
    private var muted = false

    @Volatile
    private var frameJob: Job? = null

    @Volatile
    private var echoTickerJob: Job? = null

    @Volatile
    private var toolJob: Job? = null

    @Volatile
    private var sessionJob: Job? = null

    @Volatile
    private var audioInput: AudioInput? = null

    @Volatile
    private var audioOutput: AudioOutput? = null

    @Volatile
    private var liveClient: LiveClient? = null

    @Volatile
    private var screenObserver: ScreenObserver? = null

    @Volatile
    private var toolRunner: ToolCallRunner? = null

    @Volatile
    private var trace: TaskTrace? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val safetyPolicy = SafetyPolicy(settings.strictSafety)

    /** True from a successful [start] until [stop] or internal termination completes. */
    val isActive: Boolean
        get() = started.get() && !stopped.get() && !ended.get()

    val isMuted: Boolean
        get() = muted

    fun start(resultCode: Int, data: Intent) {
        if (stopped.get() || ended.get()) return
        if (!started.compareAndSet(false, true)) return
        if (!scope.isActive) {
            finish("Could not start the session. Please try again.")
            return
        }

        val session: Job? =
            synchronized(lifecycleLock) {
                if (stopped.get() || ended.get()) return
                muted = false
                synchronized(echoLock) { echoGuard.stop() }
                val job = SupervisorJob(scope.coroutineContext[Job])
                sessionJob = job
                val tools = SupervisorJob(job)
                toolJob = tools

                AgentRuntime.beginSession()
                runCatching { overlay.showHud() }
                runCatching { overlay.showInk() }
                publish()

                audioOutput = AudioOutput()
                trace = createTrace()
                val observer = createObserver()
                screenObserver = observer
                toolRunner = createToolRunner(CoroutineScope(tools + Dispatchers.IO), observer)
                audioInput =
                    AudioInput(
                        onChunk = { chunk ->
                            val client = liveClient
                            if (isActive && !muted && client != null && client.isOpen && client.isSetupComplete) {
                                val now = SystemClock.elapsedRealtime()
                                val pending = hasPendingOutputAudio()
                                val remaining = remainingOutputAudioMs()
                                val decision =
                                    synchronized(echoLock) {
                                        if (isActive) echoGuard.tick(now, pending, remaining) else null
                                    }
                                val payload = if (decision?.sendSilence == true) SILENT_CHUNK else chunk
                                runCatching { client.sendAudio(payload) }
                            }
                        },
                        onError = { _ ->
                            if (isActive && micStarted.get()) {
                                Log.w(TAG, "audio_input_error")
                                muted = true
                                runCatching { audioInput?.setMuted(true) }
                                AgentRuntime.setMicMuted(true)
                                publish()
                            }
                        },
                        context = context,
                    )
                job
            }
        if (session == null) return

        Log.i(TAG, "session_start")
        scope.launch(session + Dispatchers.Main.immediate) {
            try {
                if (!isActive) return@launch
                val startedCapture = screen.start(resultCode, data)
                if (!startedCapture) {
                    finish("Screen capture could not start. Grant screen capture and try again.")
                    return@launch
                }
                if (!isActive) {
                    screen.stop()
                    return@launch
                }

                val output = audioOutput
                if (output == null || !output.start()) {
                    finish("Audio playback could not start.")
                    return@launch
                }
                if (!isActive) {
                    runCatching { output.stop() }
                    screen.stop()
                    return@launch
                }

                val tools = AgentToolCatalog.declarations(settings.thinkingLevel)
                val prompt = SystemPrompt.build(settings)
                val setup = LiveProtocol.buildSetup(settings, tools, prompt)
                if (!isActive) return@launch

                val listener = createListener()
                val client = clientFactory?.invoke(listener) ?: LiveClient(apiKey, listener)
                liveClient = client
                if (!isActive) {
                    runCatching { client.close(1000, "client stop") }
                    return@launch
                }
                if (!client.connect(setup)) {
                    finish("Could not connect to Gemini Live.")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "start_failed")
                val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                finish("Could not start the session: ${sanitize(detail)}")
            }
        }
    }

    fun stop() {
        terminate(null, "client stop")
    }

    /**
     * Manual barge-in vs mute toggle.
     *
     * While the agent is audible and unmuted (EchoGuard AGENT_AUDIO + audible), tapping the mic
     * interrupts playback without muting: playback is flushed, the response audio is dropped
     * until the server turn resolves/interrupted/3 s, a 250 ms silent tail runs, then the real
     * mic resumes. A second tap during that 250 ms tail is a no-op. Otherwise this toggles
     * mute/unmute as before (audioStreamEnd is sent only on the mute transition).
     */
    fun toggleMute(): Boolean {
        val wasMuted = muted
        if (!wasMuted) {
            val now = SystemClock.elapsedRealtime()
            var interruptAccepted = false
            var manualTailNoop = false
            synchronized(echoLock) {
                if (isActive) {
                    val pending = hasPendingOutputAudio()
                    val remaining = remainingOutputAudioMs()
                    val current = echoGuard.tick(now, pending, remaining)
                    if (current.agentAudioActive) {
                        val manual = echoGuard.onManualInterrupt(now, pending, remaining)
                        if (manual.state == EchoGuard.State.MANUAL_INTERRUPT) {
                            runCatching { audioOutput?.interrupt() }
                            interruptAccepted = true
                        }
                    } else if (current.state == EchoGuard.State.MANUAL_INTERRUPT && current.sendSilence) {
                        // Second tap during the 250 ms manual-interrupt tail: no-op, not mute.
                        manualTailNoop = true
                    }
                }
            }
            if (interruptAccepted) {
                toolRunner?.interrupt(stop = true)
                AgentRuntime.sealTranscript()
                AgentRuntime.setPhase(AgentPhase.LIVE)
                publish()
                return wasMuted
            }
            if (manualTailNoop) {
                return wasMuted
            }
        }

        val newMuted = !muted
        muted = newMuted
        runCatching { audioInput?.setMuted(newMuted) }
        if (newMuted) {
            runCatching { liveClient?.sendAudioStreamEnd() }
        }
        AgentRuntime.setMicMuted(newMuted)
        publish()
        return newMuted
    }

    fun sendText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || !isActive) return
        val client = liveClient ?: return
        if (!client.isSetupComplete) return

        if (AgentRuntime.state.value.transcripts.lastOrNull()?.role == TranscriptRole.USER) {
            AgentRuntime.sealTranscript()
        }
        AgentRuntime.appendTranscript(TranscriptRole.USER, trimmed)
        onUserInput()
        if (StopPhraseDetector.isStop(trimmed)) onStopPhrase()
        runCatching { client.sendText(trimmed) }
        publish()
    }

    private fun createListener(): LiveClient.Listener =
        object : LiveClient.Listener {
            override fun onOpen() {
                if (!isActive || streamsStarted.get()) return
                AgentRuntime.setPhase(AgentPhase.CONNECTING)
                publish()
            }

            override fun onSetupComplete() {
                handleSetupComplete()
            }

            override fun onEvent(event: ServerEvent) {
                handleEvent(event)
            }

            override fun onClosed(code: Int, reason: String) {
                if (!isActive) return
                Log.i(TAG, "live_closed code=$code")
                if (code == 1000) finish(null) else finish(describeClose(code, reason))
            }

            override fun onFailure(error: Throwable) {
                if (!isActive) return
                Log.w(TAG, "live_failure")
                val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                finish("Network error: ${sanitize(detail)}")
            }
        }

    private fun handleSetupComplete() {
        if (!isActive) return
        if (AgentRuntime.state.value.phase != AgentPhase.LIVE) {
            AgentRuntime.setPhase(AgentPhase.LIVE)
            publish()
        }
        // LiveClient emits both onSetupComplete and a SetupComplete event; start streams once.
        if (!streamsStarted.compareAndSet(false, true)) return

        val parent = sessionJob ?: return
        if (!parent.isActive) return
        scope.launch(parent + Dispatchers.Main.immediate) {
            if (!isActive) return@launch
            val input = audioInput
            if (input == null) {
                Log.w(TAG, "mic_start_failed")
                finish(START_MIC_ERROR)
                return@launch
            }
            val micOk =
                try {
                    input.start()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    false
                }
            if (!micOk) {
                Log.w(TAG, "mic_start_failed")
                finish(START_MIC_ERROR)
                return@launch
            }
            if (!isActive) {
                runCatching { input.stop() }
                return@launch
            }
            micStarted.set(true)
            input.setMuted(muted)
            AgentRuntime.setMicMuted(muted)
            startFrameLoop()
            startEchoTicker()
            publish()
        }
    }

    private fun handleEvent(event: ServerEvent) {
        if (!isActive) return
        when (event) {
            is ServerEvent.SetupComplete -> handleSetupComplete()
            is ServerEvent.ServerContent -> handleServerContent(event)
            is ServerEvent.ToolCall -> {
                synchronized(echoLock) { echoGuard.touch(SystemClock.elapsedRealtime()) }
                stopPhrases.reset()
                toolRunner?.submit(event.calls)
            }
            is ServerEvent.ToolCallCancellation -> handleToolCallCancellation(event.ids)
            is ServerEvent.GoAway -> {
                Log.i(TAG, "go_away")
                finish(GOAWAY_MESSAGE)
            }
            is ServerEvent.SessionResumptionUpdate -> Unit
            is ServerEvent.UsageMetadata -> Unit
            is ServerEvent.Unknown -> Unit
        }
    }

    private fun handleServerContent(event: ServerEvent.ServerContent) {
        if (!isActive) return
        val before = AgentRuntime.state.value
        val now = SystemClock.elapsedRealtime()

        // The model acting, speaking or being interrupted ends the user's previous utterance, so a
        // later "stop" is matched on its own and not as the end of the original command.
        if (event.interrupted || event.audioChunks.isNotEmpty()) stopPhrases.reset()

        // Process interrupted BEFORE audio chunks so a same-frame interrupted+audio message
        // cannot enqueue stale audio, and late chunks following interrupted stay dropped.
        var interruptedDecision: EchoGuard.GateDecision? = null
        if (event.interrupted) {
            toolRunner?.interrupt(stop = false)
            runCatching { audioOutput?.interrupt() }
            synchronized(echoLock) {
                interruptedDecision = echoGuard.onInterrupted(now, false, 0L)
            }
        }

        if (event.audioChunks.isNotEmpty()) {
            var played = false
            var decision: EchoGuard.GateDecision? = null
            synchronized(echoLock) {
                if (!isActive) return
                val pending = hasPendingOutputAudio()
                val remaining = remainingOutputAudioMs()
                val accepted = echoGuard.onModelAudio(now, pending, remaining)
                if (!accepted.dropServerAudio) {
                    if (accepted.flushBeforePlay) {
                        // New-turn audio while previous queued audio is still audible: flush stale
                        // playback before enqueueing the new turn.
                        runCatching { audioOutput?.interrupt() }
                    }
                    val output = audioOutput
                    if (output != null) {
                        for (chunk in event.audioChunks) {
                            if (!isActive) break
                            if (chunk.isNotEmpty()) {
                                runCatching { output.playPcm16(chunk) }
                            }
                        }
                        played = true
                    }
                }
                val postPending = hasPendingOutputAudio()
                val postRemaining = remainingOutputAudioMs()
                decision = echoGuard.tick(now, postPending, postRemaining)
            }
            val d = decision
            if ((played || d?.agentAudioActive == true) && d?.dropServerAudio != true) {
                if (AgentRuntime.state.value.phase != AgentPhase.SPEAKING) {
                    AgentRuntime.setPhase(AgentPhase.SPEAKING)
                }
            }
        }

        event.outputTranscript?.let { fragment ->
            if (fragment.isNotEmpty()) {
                AgentRuntime.appendTranscript(TranscriptRole.AGENT, fragment)
            }
        }

        event.inputTranscript?.let { transcript ->
            AgentRuntime.appendTranscript(TranscriptRole.USER, transcript)
            onUserInput()
            if (stopPhrases.onFragment(transcript)) onStopPhrase()
            if (transcript.isNotBlank()) {
                val phase = AgentRuntime.state.value.phase
                AgentRuntime.setPhase(if (phase == AgentPhase.SPEAKING) AgentPhase.SPEAKING else AgentPhase.LIVE)
            }
        }

        event.modelText?.let { text ->
            if (text.isNotEmpty()) {
                AgentRuntime.appendTranscript(TranscriptRole.AGENT, text)
            }
        }

        if (event.interrupted) {
            AgentRuntime.sealTranscript()
            val d = interruptedDecision
            if (d?.agentAudioActive != true) {
                val current = AgentRuntime.state.value
                if (!(current.phase == AgentPhase.THINKING && current.activeTool != null)) {
                    AgentRuntime.setPhase(AgentPhase.LIVE)
                }
            }
        }

        if (event.turnComplete) {
            stopPhrases.reset()
            AgentRuntime.sealTranscript()
            val interactionInProgress =
                event.interactionStatus.equals("IN_PROGRESS", ignoreCase = true)
            var decision: EchoGuard.GateDecision? = null
            synchronized(echoLock) {
                val pending = hasPendingOutputAudio()
                val remaining = remainingOutputAudioMs()
                decision = echoGuard.onTurnComplete(now, interactionInProgress, pending, remaining)
            }
            val d = decision
            if (interactionInProgress) {
                if (d?.agentAudioActive == true) {
                    AgentRuntime.setPhase(AgentPhase.SPEAKING)
                } else {
                    AgentRuntime.setPhase(AgentPhase.THINKING)
                }
            } else if (d?.agentAudioActive == true) {
                // Early turnComplete while queued playback is still draining: keep SPEAKING/gate
                // until playback drains into TAIL (ticker flips LIVE then).
                AgentRuntime.setPhase(AgentPhase.SPEAKING)
            } else {
                val current = AgentRuntime.state.value
                val toolRunning = current.activeTool != null
                if (!(current.phase == AgentPhase.THINKING && toolRunning)) {
                    AgentRuntime.setPhase(AgentPhase.LIVE)
                }
            }
        }

        if (AgentRuntime.state.value != before) publish()
    }

    private fun handleToolCallCancellation(ids: List<String>) {
        if (!isActive) return
        toolRunner?.cancel(ids)
    }

    /** Call when a task takes over the phone: ends the action the voice model has running. */
    fun yieldPhone() {
        toolRunner?.interrupt(stop = false)
    }

    private fun onStopPhrase() {
        toolRunner?.interrupt(stop = true)
        task.stopTask()
    }

    private fun onUserInput() {
        // Transcripts arrive in fragments; only the first after some tool work starts a new turn.
        if (consecutiveToolCalls.getAndSet(0) > 0) trace?.userTurn()
    }

    private fun createTrace(): TaskTrace? {
        if (!BuildConfig.DEBUG) return null
        return TaskTrace.toFile(
            directory = File(context.noBackupFilesDir, "traces"),
            wallClockMs = System.currentTimeMillis(),
            nowMs = SystemClock::elapsedRealtime,
        )
    }

    private fun createObserver(): ScreenObserver =
        ScreenObserver(
            changes = changes,
            captureFrame = { screen.camera.take().takeIf { it.status == FrameStatus.SENT }?.frame },
            sendFrame = { jpeg ->
                val sent = isActive && !task.isTaskActive && runCatching { liveClient?.sendVideoJpeg(jpeg) }.getOrNull() == true
                if (sent) AgentRuntime.incrementFrameCount()
                sent
            },
            readControls = { screenController.getUiTree() },
            mayCapture = screen::mayCapture,
            nowMs = SystemClock::elapsedRealtime,
        )

    private fun createToolRunner(runnerScope: CoroutineScope, observer: ScreenObserver): ToolCallRunner {
        val executor = AgentToolExecutor(screenController)
        return ToolCallRunner(
            scope = runnerScope,
            execute = executor::execute,
            observer = observer,
            overBudget = {
                val decision = safetyPolicy.checkToolCallCount(consecutiveToolCalls.incrementAndGet())
                (decision as? SafetyPolicy.Decision.Deny)?.reason
            },
            busy = { if (task.isTaskActive) TASK_BUSY else null },
            send = ::sendToolResponses,
            listener = toolListener,
            nowMs = SystemClock::elapsedRealtime,
            trace = trace,
        )
    }

    private val toolListener =
        object : ToolCallRunner.Listener {
            override fun onCallStarted(name: String) {
                AgentRuntime.setActiveTool(name)
                AgentRuntime.setPhase(AgentPhase.THINKING)
                publish()
            }

            override fun onCallFinished() {
                AgentRuntime.setActiveTool(null)
                if (isActive) publish()
            }

            override fun onBatchFinished() {
                if (!isActive) return
                if (AgentRuntime.state.value.phase != AgentPhase.SPEAKING) {
                    AgentRuntime.setPhase(AgentPhase.LIVE)
                }
                publish()
            }

            override fun onInterruptedAction(name: String) {
                if (!isActive) return
                AgentRuntime.sealTranscript()
                AgentRuntime.appendTranscript(
                    TranscriptRole.SYSTEM,
                    "Stopped. The last action ($name) may already have gone through.",
                )
                AgentRuntime.sealTranscript()
                publish()
            }
        }

    private fun sendToolResponses(responses: JsonArray): Boolean {
        if (!isActive) return false
        val sent = runCatching { liveClient?.sendToolResponses(responses) }.getOrNull() == true
        if (!sent) Log.w(TAG, "tool_response_not_sent")
        synchronized(echoLock) { echoGuard.touch(SystemClock.elapsedRealtime()) }
        return sent
    }

    private fun startFrameLoop() {
        if (!isActive) return
        val parent = sessionJob ?: return
        if (!parent.isActive) return
        frameJob = scope.launch(parent + Dispatchers.Default) { runFrameLoop() }
    }

    private fun startEchoTicker() {
        if (!isActive) return
        val parent = sessionJob ?: return
        if (!parent.isActive) return
        if (echoTickerJob?.isActive == true) return
        echoTickerJob = scope.launch(parent + Dispatchers.Default) { runEchoTickerLoop() }
    }

    /**
     * Drives EchoGuard timers/watchdogs every 100 ms even if microphone callbacks stall or are
     * muted, and publishes phase transitions derived from the gate decision.
     */
    private suspend fun runEchoTickerLoop() {
        while (isActive) {
            val now = SystemClock.elapsedRealtime()
            val pending = hasPendingOutputAudio()
            val remaining = remainingOutputAudioMs()
            var decision: EchoGuard.GateDecision? = null
            synchronized(echoLock) {
                if (!isActive) return
                val d = echoGuard.tick(now, pending, remaining)
                decision = d
                if (d.flushBeforePlay) {
                    runCatching { audioOutput?.interrupt() }
                }
            }
            val d = decision
            if (d != null) applyGateDecision(d)
            delay(ECHO_TICK_INTERVAL_MS)
        }
    }

    /**
     * Mirrors EchoGuard into AgentRuntime phase/publishing:
     * - agent audio audible (or still inside the AGENT_AUDIO gate) keeps SPEAKING;
     * - leaving AGENT_AUDIO into TAIL/LISTENING (or manual/interrupted) with no audible audio
     *   publishes LIVE (unless a tool is running/thinking);
     * - IN_PROGRESS drained stays THINKING until TAIL/watchdog.
     */
    private fun applyGateDecision(decision: EchoGuard.GateDecision) {
        val current = AgentRuntime.state.value
        if (decision.agentAudioActive) {
            if (current.activeTool == null && current.phase != AgentPhase.SPEAKING) {
                AgentRuntime.setPhase(AgentPhase.SPEAKING)
                publish()
            }
            return
        }
        if (decision.state == EchoGuard.State.AGENT_AUDIO) {
            // Gate still holds but nothing is audible right now (e.g. IN_PROGRESS reasoning has
            // drained, or a brief drain gap). Do not leave the UI showing "Interrupt" while a tap
            // would actually toggle mute: reflect the thinking state instead.
            if (current.phase == AgentPhase.SPEAKING && current.activeTool == null) {
                AgentRuntime.setPhase(AgentPhase.THINKING)
                publish()
            }
            return
        }
        val shouldGoLive =
            current.phase == AgentPhase.SPEAKING ||
                (decision.state == EchoGuard.State.TAIL &&
                    current.phase == AgentPhase.THINKING &&
                    current.activeTool == null)
        if (shouldGoLive) {
            val next = if (current.activeTool != null) AgentPhase.THINKING else AgentPhase.LIVE
            if (current.phase != next) {
                AgentRuntime.setPhase(next)
                publish()
            }
        }
    }

    private suspend fun runFrameLoop() {
        val intervalMs = frameIntervalMs()
        var lastAttemptAt = 0L
        while (isActive) {
            val client = liveClient ?: break
            if (!client.isOpen) break
            if (!client.isSetupComplete) {
                delay(FRAME_POLL_MS)
                continue
            }
            val observer = screenObserver ?: break
            if (task.isTaskActive) {
                // The worker is acting; the screen goes only to its own model.
                delay(FRAME_RETRY_MS)
                continue
            }
            val now = SystemClock.elapsedRealtime()
            val dueAt = observer.lastFrameSentAtMs?.plus(intervalMs) ?: now
            val retryAt = if (lastAttemptAt > 0L) lastAttemptAt + FRAME_RETRY_MS else 0L
            val earliestAt = maxOf(dueAt, retryAt)
            if (now < earliestAt) {
                // Wait in small slices so a stop is noticed promptly, without exceeding 1 FPS.
                delay(minOf(earliestAt - now, FRAME_POLL_MS))
                continue
            }
            lastAttemptAt = now
            observer.sendPeriodicFrame()
        }
    }

    private fun remainingOutputAudioMs(): Long =
        try {
            audioOutput?.remainingPlaybackMs()?.coerceAtLeast(0L) ?: 0L
        } catch (_: Throwable) {
            0L
        }

    private fun hasPendingOutputAudio(): Boolean =
        try {
            audioOutput?.hasPendingAudio() == true
        } catch (_: Throwable) {
            false
        }

    private fun frameIntervalMs(): Long {
        val fps =
            settings.screenFps.let { raw ->
                if (raw.isFinite() && raw > 0f) {
                    raw.coerceIn(AppSettings.MIN_SCREEN_FPS, AppSettings.MAX_SCREEN_FPS)
                } else {
                    AppSettings.DEFAULT_SCREEN_FPS
                }
            }
        return maxOf(MIN_FRAME_INTERVAL_MS, (1000f / fps).toLong())
    }

    private fun finish(error: String?) {
        val message = error?.let { sanitize(it).ifBlank { "Something went wrong. Tap Go Live to try again." } }
        terminate(message, "ended")
    }

    private fun terminate(error: String?, closeReason: String) {
        if (!ended.compareAndSet(false, true)) return
        stopped.set(true)
        runCatching { task.stopTask() }
        Log.i(TAG, if (error == null) "session_ended" else "session_ended_error")

        val snapshot =
            synchronized(lifecycleLock) {
                val components =
                    Components(
                        frameJob = frameJob,
                        echoTickerJob = echoTickerJob,
                        toolJob = toolJob,
                        sessionJob = sessionJob,
                        audioInput = audioInput,
                        audioOutput = audioOutput,
                        liveClient = liveClient,
                    )
                frameJob = null
                echoTickerJob = null
                toolJob = null
                sessionJob = null
                audioInput = null
                audioOutput = null
                liveClient = null
                toolRunner = null
                screenObserver = null
                trace = null
                components
            }
        micStarted.set(false)
        synchronized(echoLock) {
            echoGuard.stop()
        }

        snapshot.frameJob?.cancel()
        snapshot.echoTickerJob?.cancel()
        snapshot.toolJob?.cancel()
        snapshot.sessionJob?.cancel()
        runCatching { snapshot.audioInput?.stop() }
        runCatching { snapshot.audioOutput?.stop() }
        screen.stop()
        runCatching { snapshot.liveClient?.close(1000, closeReason) }
        runCatching { overlay.hideInk() }
        runCatching { overlay.hideHud() }
        AgentRuntime.sealTranscript()
        AgentRuntime.endSession(error)
        publish()
        mainHandler.post {
            runCatching { onEnded(error) }
        }
    }

    private fun describeClose(code: Int, rawReason: String): String {
        val reason = sanitize(rawReason)
        val lower = reason.lowercase()
        return when (code) {
            1000 -> "Session ended."
            1006 -> "Connection lost. Your session ended. Nothing was saved."
            1007 -> "Gemini rejected the session setup. Check your settings and API key, then try again."
            1008 ->
                when {
                    lower.contains("inactiv") || lower.contains("idle") ||
                        lower.contains("timeout") || lower.contains("timed out") ->
                        "The session timed out after a quiet spell. Tap Go Live to start again."
                    lower.contains("key") || lower.contains("auth") || lower.contains("permission") ||
                        lower.contains("forbidden") || lower.contains("denied") ->
                        "Your API key isn't working. Update it in DroidDive."
                    reason.isNotEmpty() -> "The session was closed by Gemini: ${reason.take(MAX_REASON_CHARS)}"
                    else -> "The session was closed by Gemini. Tap Go Live to start again."
                }
            1009 -> "The session message was too large for Gemini. Tap Go Live to try again."
            1011 -> "Gemini is busy or unavailable right now. Wait a moment, then tap Go Live to try again."
            else ->
                if (reason.isNotEmpty()) {
                    "The session ended: ${reason.take(MAX_REASON_CHARS)}"
                } else {
                    "The session ended unexpectedly. Tap Go Live to try again."
                }
        }
    }

    private fun publish() {
        runCatching { overlay.render(AgentRuntime.state.value) }
    }

    /** Redacts `key=...` query values and any echoed API key from error/close text. */
    private fun sanitize(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var safe = KEY_QUERY_REGEX.replace(raw) { match -> match.groupValues[1] + "***" }
        if (apiKey.length >= MIN_LITERAL_KEY_SCRUB_LENGTH) {
            safe = safe.replace(apiKey, "***")
        }
        return runCatching { redact(safe) }.getOrDefault("").trim()
    }

    private data class Components(
        val frameJob: Job?,
        val echoTickerJob: Job?,
        val toolJob: Job?,
        val sessionJob: Job?,
        val audioInput: AudioInput?,
        val audioOutput: AudioOutput?,
        val liveClient: LiveClient?,
    )

    private companion object {
        const val TAG = "AgentSession"
        const val MAX_REASON_CHARS = 200
        const val MIN_LITERAL_KEY_SCRUB_LENGTH = 12
        const val START_MIC_ERROR = "Microphone could not start. Check microphone permission and try again."
        const val TASK_BUSY =
            "Busy: a task the user started in the app is using the phone. Do not use phone tools until it ends."
        const val GOAWAY_MESSAGE = "Session ending soon — reconnect when ready."
        const val FRAME_POLL_MS = 100L
        const val FRAME_RETRY_MS = 250L
        const val MIN_FRAME_INTERVAL_MS = 1_000L
        const val ECHO_TICK_INTERVAL_MS = 100L
        val SILENT_CHUNK: ByteArray = ByteArray(EchoGuard.SILENT_CHUNK_BYTES)
        val KEY_QUERY_REGEX = Regex("(?i)(key=)[^&\\s]+")
    }
}
