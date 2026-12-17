package dev.skydive.android.service

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.skydive.android.agent.AgentToolCatalog
import dev.skydive.android.agent.AgentToolExecutor
import dev.skydive.android.agent.SystemPrompt
import dev.skydive.android.audio.AudioInput
import dev.skydive.android.audio.AudioOutput
import dev.skydive.android.capture.ScreenCaptureManager
import dev.skydive.android.control.AgentAccessibilityService
import dev.skydive.android.control.SafetyPolicy
import dev.skydive.android.control.ScreenController
import dev.skydive.android.data.AppSettings
import dev.skydive.android.overlay.OverlayController
import dev.skydive.android.protocol.LiveClient
import dev.skydive.android.protocol.LiveProtocol
import dev.skydive.android.protocol.ServerEvent
import dev.skydive.android.protocol.ToolCallItem
import dev.skydive.android.runtime.AgentPhase
import dev.skydive.android.runtime.AgentRuntime
import dev.skydive.android.runtime.TranscriptRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * W14 live-session orchestrator for one Gemini Live session.
 *
 * Owns MediaProjection capture, microphone input, audio playback, the Live WebSocket client and
 * sequential tool execution. All session coroutines are children of a private SupervisorJob
 * parented to [scope], so [stop]/[finish] cancel only session work and never the service scope.
 *
 * Threading: [start]/[stop]/[toggleMute]/[sendText] are called from the main thread; [LiveClient]
 * listener callbacks arrive on OkHttp reader threads. [AgentRuntime] is thread-safe and
 * [OverlayController.render] posts to the main thread. Tool batches run on [Dispatchers.IO]
 * serialized by [toolMutex]; the frame loop runs on [Dispatchers.Default]. Teardown is guarded by
 * [ended] so cleanup and [onEnded] happen exactly once; cleanup exceptions are swallowed and logs
 * contain only lifecycle codes (never API keys, screen frames, audio, or transcripts).
 */
class AgentSession(
    private val context: Context,
    private val screenController: ScreenController,
    private val overlay: OverlayController,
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
    private val cancelledIds: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()
    private val toolMutex = Mutex()
    private val lifecycleLock = Any()

    @Volatile
    private var muted = false

    @Volatile
    private var frameJob: Job? = null

    @Volatile
    private var toolJob: Job? = null

    @Volatile
    private var sessionJob: Job? = null

    @Volatile
    private var captureManager: ScreenCaptureManager? = null

    @Volatile
    private var audioInput: AudioInput? = null

    @Volatile
    private var audioOutput: AudioOutput? = null

    @Volatile
    private var liveClient: LiveClient? = null

    @Volatile
    private var toolExecutor: AgentToolExecutor? = null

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
                val job = SupervisorJob(scope.coroutineContext[Job])
                sessionJob = job
                toolJob = SupervisorJob(job)

                AgentRuntime.beginSession()
                runCatching { overlay.showHud() }
                runCatching { overlay.showInk() }
                publish()

                captureManager = ScreenCaptureManager(context)
                audioOutput = AudioOutput()
                toolExecutor = AgentToolExecutor(screenController)
                audioInput =
                    AudioInput(
                        onChunk = { chunk ->
                            val client = liveClient
                            if (isActive && !muted && client != null && client.isOpen && client.isSetupComplete) {
                                runCatching { client.sendAudio(chunk) }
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
                    )
                job
            }
        if (session == null) return

        Log.i(TAG, "session_start")
        scope.launch(session + Dispatchers.Main.immediate) {
            try {
                if (!isActive) return@launch
                val capture = captureManager
                if (capture == null) {
                    finish("Screen capture could not start. Grant screen capture and try again.")
                    return@launch
                }
                val startedCapture =
                    capture.start(resultCode, data, settings.maxFrameLongSide, settings.jpegQuality)
                if (!startedCapture) {
                    finish("Screen capture could not start. Grant screen capture and try again.")
                    return@launch
                }
                if (!isActive) {
                    runCatching { capture.stop() }
                    return@launch
                }

                val output = audioOutput
                if (output == null || !output.start()) {
                    finish("Audio playback could not start.")
                    return@launch
                }
                if (!isActive) {
                    runCatching { output.stop() }
                    runCatching { capture.stop() }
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

    fun toggleMute(): Boolean {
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
        consecutiveToolCalls.set(0)
        cancelledIds.clear()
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
            publish()
        }
    }

    private fun handleEvent(event: ServerEvent) {
        if (!isActive) return
        when (event) {
            is ServerEvent.SetupComplete -> handleSetupComplete()
            is ServerEvent.ServerContent -> handleServerContent(event)
            is ServerEvent.ToolCall -> enqueueToolCalls(event.calls)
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

        if (event.audioChunks.isNotEmpty()) {
            val output = audioOutput
            if (output != null) {
                for (chunk in event.audioChunks) {
                    if (!isActive) return
                    if (chunk.isNotEmpty()) {
                        runCatching { output.playPcm16(chunk) }
                    }
                }
                AgentRuntime.setPhase(AgentPhase.SPEAKING)
            }
        }

        event.outputTranscript?.let { fragment ->
            if (fragment.isNotEmpty()) {
                AgentRuntime.appendTranscript(TranscriptRole.AGENT, fragment)
            }
        }

        event.inputTranscript?.let { transcript ->
            AgentRuntime.appendTranscript(TranscriptRole.USER, transcript)
            consecutiveToolCalls.set(0)
            cancelledIds.clear()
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
            runCatching { audioOutput?.interrupt() }
            AgentRuntime.sealTranscript()
            AgentRuntime.setPhase(AgentPhase.LIVE)
        }

        if (event.turnComplete) {
            AgentRuntime.sealTranscript()
            if (event.interactionStatus.equals("IN_PROGRESS", ignoreCase = true)) {
                AgentRuntime.setPhase(AgentPhase.THINKING)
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
        for (id in ids) {
            if (id.isNotBlank()) cancelledIds.add(id)
        }
        if (AgentRuntime.state.value.activeTool != null) {
            AgentRuntime.setActiveTool(null)
            publish()
        }
    }

    private fun enqueueToolCalls(calls: List<ToolCallItem>) {
        if (!isActive || calls.isEmpty()) return
        val parent = toolJob ?: return
        if (!parent.isActive) return
        scope.launch(parent + Dispatchers.IO) {
            try {
                toolMutex.withLock {
                    processToolBatch(calls)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                Log.w(TAG, "tool_batch_failed")
                AgentRuntime.setActiveTool(null)
                if (isActive) {
                    if (AgentRuntime.state.value.phase != AgentPhase.SPEAKING) {
                        AgentRuntime.setPhase(AgentPhase.LIVE)
                    }
                    publish()
                }
            }
        }
    }

    private suspend fun processToolBatch(calls: List<ToolCallItem>) {
        val responseObjects = ArrayList<JsonObject>(calls.size)
        for (call in calls) {
            if (!isActive) break
            val id = call.id
            if (id != null && cancelledIds.contains(id)) continue

            val count = consecutiveToolCalls.incrementAndGet()
            val decision = safetyPolicy.checkToolCallCount(count)
            val response: JsonObject =
                if (decision is SafetyPolicy.Decision.Deny) {
                    failureResponse(call, decision.reason)
                } else {
                    if (!isActive) break
                    val executor = toolExecutor
                    if (executor == null) {
                        failureResponse(call, "Tool execution is unavailable.")
                    } else {
                        AgentRuntime.setActiveTool(call.name)
                        AgentRuntime.setPhase(AgentPhase.THINKING)
                        publish()
                        try {
                            executor.execute(call)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            failureResponse(call, "Tool execution failed.")
                        } finally {
                            AgentRuntime.setActiveTool(null)
                            if (isActive) publish()
                        }
                    }
                }
            if (id != null && cancelledIds.contains(id)) continue
            responseObjects.add(response)
        }

        if (!isActive) return
        if (responseObjects.isNotEmpty()) {
            val responses = buildJsonArray { for (response in responseObjects) add(response) }
            val client = liveClient
            val sent = client != null && runCatching { client.sendToolResponses(responses) }.getOrDefault(false)
            if (!sent) Log.w(TAG, "tool_response_not_sent")
        }
        if (!isActive) return
        if (AgentRuntime.state.value.phase != AgentPhase.SPEAKING) {
            AgentRuntime.setPhase(AgentPhase.LIVE)
        }
        publish()
    }

    private fun startFrameLoop() {
        if (!isActive) return
        val parent = sessionJob ?: return
        if (!parent.isActive) return
        frameJob = scope.launch(parent + Dispatchers.Default) { runFrameLoop() }
    }

    private suspend fun runFrameLoop() {
        val intervalMs = frameIntervalMs()
        while (isActive) {
            val client = liveClient ?: break
            if (!client.isOpen) break
            if (!client.isSetupComplete) {
                delay(intervalMs)
                continue
            }
            // Do not upload frames of banking/payment/password/system-settings surfaces. Tool
            // actions and UI-tree reads are also denied by SafetyPolicy; here we additionally
            // prevent the model from *seeing* a blocked app while the user handles it.
            if (settings.strictSafety && isBlockedForegroundApp()) {
                delay(intervalMs)
                continue
            }
            val capture = captureManager ?: break
            val frame =
                try {
                    overlay.withOverlaysHidden { capture.captureFrame() }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            if (!isActive) break
            if (frame != null) {
                val activeClient = liveClient ?: break
                if (activeClient.isOpen && activeClient.isSetupComplete) {
                    val sent =
                        try {
                            activeClient.sendVideoJpeg(frame.jpeg)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            false
                        }
                    if (sent) AgentRuntime.incrementFrameCount()
                }
            }
            delay(intervalMs)
        }
    }

    private fun isBlockedForegroundApp(): Boolean =
        try {
            val pkg = AgentAccessibilityService.instance()?.foregroundPackage
            pkg != null && safetyPolicy.isBlockedPackage(pkg)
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
        return maxOf(50L, (1000f / fps).toLong())
    }

    private fun finish(error: String?) {
        val message = error?.let { sanitize(it).ifBlank { "Something went wrong. Tap Go Live to try again." } }
        terminate(message, "ended")
    }

    private fun terminate(error: String?, closeReason: String) {
        if (!ended.compareAndSet(false, true)) return
        stopped.set(true)
        Log.i(TAG, if (error == null) "session_ended" else "session_ended_error")

        val snapshot =
            synchronized(lifecycleLock) {
                val components =
                    Components(
                        frameJob = frameJob,
                        toolJob = toolJob,
                        sessionJob = sessionJob,
                        captureManager = captureManager,
                        audioInput = audioInput,
                        audioOutput = audioOutput,
                        liveClient = liveClient,
                    )
                frameJob = null
                toolJob = null
                sessionJob = null
                captureManager = null
                audioInput = null
                audioOutput = null
                liveClient = null
                toolExecutor = null
                components
            }
        micStarted.set(false)

        snapshot.frameJob?.cancel()
        snapshot.toolJob?.cancel()
        snapshot.sessionJob?.cancel()
        runCatching { snapshot.audioInput?.stop() }
        runCatching { snapshot.audioOutput?.stop() }
        runCatching { snapshot.captureManager?.stop() }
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
                        "Your API key isn't working. Update it in Skydive."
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

    private fun failureResponse(call: ToolCallItem, message: String): JsonObject =
        buildJsonObject {
            call.id?.let { put("id", it) }
            put("name", call.name)
            put(
                "response",
                buildJsonObject {
                    put("ok", false)
                    put("message", message)
                },
            )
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
        return safe.trim()
    }

    private data class Components(
        val frameJob: Job?,
        val toolJob: Job?,
        val sessionJob: Job?,
        val captureManager: ScreenCaptureManager?,
        val audioInput: AudioInput?,
        val audioOutput: AudioOutput?,
        val liveClient: LiveClient?,
    )

    private companion object {
        const val TAG = "AgentSession"
        const val MAX_REASON_CHARS = 200
        const val MIN_LITERAL_KEY_SCRUB_LENGTH = 12
        const val START_MIC_ERROR = "Microphone could not start. Check microphone permission and try again."
        const val GOAWAY_MESSAGE = "Session ending soon — reconnect when ready."
        val KEY_QUERY_REGEX = Regex("(?i)(key=)[^&\\s]+")
    }
}
