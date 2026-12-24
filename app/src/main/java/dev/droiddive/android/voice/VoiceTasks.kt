package dev.droiddive.android.voice

import dev.droiddive.android.protocol.ToolCallItem
import dev.droiddive.android.task.StartResult
import dev.droiddive.android.task.TaskControls
import dev.droiddive.android.task.TaskMode
import dev.droiddive.android.task.TaskState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** What [VoiceTasks] needs from the voice session. No call may block. */
interface VoiceLink {
    /** Ready envelopes `{id?, name, response}`. False if they could not be sent. */
    fun sendToolResponses(responses: JsonArray): Boolean

    /** Adds [text] to the conversation. With [speak] the model must answer it aloud. False if not sent. */
    fun sendContext(text: String, speak: Boolean): Boolean

    /** True while the agent's voice is queued or audible. */
    fun isPlaying(): Boolean

    /** The user heard this request to its end. May come more than once. */
    fun onQuestionHeard(requestId: String)
}

/**
 * Lets the voice model hand work to the task model, and tells it how that goes. One per session.
 *
 * All calls return at once and may come from any thread. For one server message, report in this
 * order: interrupted, user transcript, model output, turn complete. [scope] needs a supervisor job.
 */
class VoiceTasks(
    private val scope: CoroutineScope,
    private val controls: TaskControls,
    start: suspend (goal: String, mode: TaskMode) -> StartResult,
    /** Runs open_app and press_key through the action gate. */
    phone: suspend (ToolCallItem) -> JsonObject,
    link: VoiceLink,
    redact: (String) -> String,
    nowMs: () -> Long,
    /** Each task's final state, once. */
    ended: Flow<TaskState>,
) {
    private val floor = VoiceFloor(nowMs, link::isPlaying)
    private val events = TaskEvents({ controls.state.value }, floor, link, redact)
    private val calls =
        VoiceToolCalls(scope, controls, floor, events, start, phone, ApprovalPhrases::match, link, redact, nowMs, ::changed)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val holdLock = Any()
    private var holding = false

    init {
        // Subscribes at once, because final states are not repeated.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            ended.collect {
                events.onEnded(it)
                wake.trySend(Unit)
            }
        }
        scope.launch {
            controls.state.collect {
                events.onState(it)
                wake.trySend(Unit)
            }
        }
        scope.launch {
            for (signal in wake) {
                do {
                    try {
                        floor.tick()
                        syncHold()
                        events.step()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Tried again in the next round.
                    }
                    delay(POLL_MS)
                } while (floor.isBusy() || events.hasWork())
                syncHold()
            }
        }
    }

    // ---- Connection ------------------------------------------------------------------------------

    /** Call after each finished setup, with [resumed] false for a new conversation. */
    fun onConnected(resumed: Boolean) {
        if (!resumed) calls.newConversation()
        events.onConnected(resumed)
        floor.connected()
        changed()
    }

    fun onDisconnected() {
        calls.disconnected()
        floor.disconnected()
        changed()
    }

    // ---- The user --------------------------------------------------------------------------------

    /** The speech detector's result for each chunk of real microphone sound. */
    fun onSpeech(speaking: Boolean) {
        floor.speech(speaking)
        if (speaking) changed()
    }

    fun onUserTranscript(fragment: String) {
        floor.transcript(fragment)
        changed()
    }

    /** Only for text that also goes to the voice model. Call it before sending. */
    fun onTypedText(text: String) {
        floor.typed(text)
        changed()
    }

    /** The user said only "stop": ends the task and all calls without asking the model. */
    fun onStopPhrase() {
        calls.interrupt(stop = true)
        controls.stop()
    }

    // ---- The model -------------------------------------------------------------------------------

    /** Audio, its transcript, or text. */
    fun onModelOutput() {
        floor.modelOutput()
        changed()
    }

    fun onToolCalls(items: List<ToolCallItem>) = calls.submit(items)

    fun onToolCallsCancelled(ids: Collection<String>) = calls.cancel(ids)

    /** The server stopped the answer, or the user cut the playback. */
    fun onInterrupted() {
        calls.interrupt(stop = false)
        floor.interrupted()
        changed()
    }

    fun onTurnComplete(inProgress: Boolean) {
        floor.turnComplete(inProgress)
        changed()
    }

    // ---- The phone -------------------------------------------------------------------------------

    /** A task is about to start: ends a running open_app or press_key. */
    fun yieldPhone() = calls.yieldPhone()

    private fun changed() {
        syncHold()
        wake.trySend(Unit)
    }

    private fun syncHold() {
        synchronized(holdLock) {
            val wanted = floor.wantsHold()
            if (wanted == holding) return
            holding = wanted
            if (wanted) controls.hold() else controls.release()
        }
    }

    private companion object {
        const val POLL_MS = 100L
    }
}
