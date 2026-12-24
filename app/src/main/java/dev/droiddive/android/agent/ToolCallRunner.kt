package dev.droiddive.android.agent

import dev.droiddive.android.capture.FrameStatus
import dev.droiddive.android.capture.Observation
import dev.droiddive.android.capture.ScreenObserver
import dev.droiddive.android.debug.StepOutcome
import dev.droiddive.android.debug.TaskTrace
import dev.droiddive.android.protocol.ToolCallItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Runs the model's tool calls one at a time and answers them.
 *
 * Rules enforced here, whatever the model asks for:
 * - After an action the screen is observed again before the model gets the result.
 * - One action per observation. Calls that were chosen before that observation are not executed.
 * - A cancelled call never starts. [cancel] and [interrupt] also stop the call that is running; its
 *   result then says whether the action may already have gone through.
 *
 * [scope] must have a supervisor job; cancelling it ends the runner. [submit], [cancel] and
 * [interrupt] may be called from any thread.
 */
class ToolCallRunner(
    private val scope: CoroutineScope,
    private val execute: suspend (ToolCallItem) -> JsonObject,
    private val observer: ScreenObserver,
    /** Returns the reason a call is over budget, or null. */
    private val overBudget: () -> String?,
    /** Why the model may not touch the phone now, or null. Checked under the lock that starts a call. */
    private val busy: () -> String? = { null },
    private val send: (JsonArray) -> Boolean,
    private val listener: Listener,
    private val nowMs: () -> Long,
    private val trace: TaskTrace? = null,
) {
    interface Listener {
        fun onCallStarted(name: String)

        fun onCallFinished()

        /** All calls of one batch are done and answered. */
        fun onBatchFinished()

        /** A call was interrupted after its action was, or may have been, sent to the phone. */
        fun onInterruptedAction(name: String)
    }

    private class Batch(val calls: List<ToolCallItem>, val observation: Long) {
        /** Set, under the lock, when the user interrupted this batch. */
        var interruptedAtMs: Long? = null
    }

    private enum class Stage { NOT_STARTED, ACTING, OBSERVING }

    private class Running(val call: ToolCallItem) {
        lateinit var job: Deferred<JsonObject>

        @Volatile
        var stage = Stage.NOT_STARTED

        @Volatile
        var actionMs = 0L

        /** The action's own result, before the screen was observed. */
        @Volatile
        var result: JsonObject? = null
    }

    private val lock = Any()
    private val queue = Channel<Batch>(Channel.UNLIMITED)

    // Guarded by lock.
    private val openBatches = LinkedHashSet<Batch>()
    private val cancelledIds = LinkedHashSet<String>()
    private var running: Running? = null
    private var observationCount = 0L
    private var refuseUntilMs = Long.MIN_VALUE
    private var pendingNotice: String? = null

    init {
        scope.launch {
            for (batch in queue) {
                try {
                    run(batch)
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                } catch (_: Exception) {
                    // One broken batch must not stop later ones.
                } finally {
                    synchronized(lock) { openBatches.remove(batch) }
                }
                listener.onBatchFinished()
            }
        }
    }

    fun submit(calls: List<ToolCallItem>) {
        if (calls.isEmpty()) return
        synchronized(lock) {
            val batch = Batch(calls, observationCount)
            nowMs().let { now -> if (now < refuseUntilMs) batch.interruptedAtMs = now }
            openBatches.add(batch)
            queue.trySend(batch)
        }
    }

    /** The server withdrew these calls. They get no answer. */
    fun cancel(ids: Collection<String>) {
        synchronized(lock) {
            for (id in ids) if (id.isNotBlank()) cancelledIds.add(id)
            while (cancelledIds.size > MAX_CANCELLED_IDS) cancelledIds.remove(cancelledIds.first())
            val current = running
            if (current != null && isCancelled(current.call)) current.job.cancel()
        }
    }

    /**
     * The user interrupted. Drops everything running or queued. With [stop], calls that arrive in
     * the next moment are refused too, because the model chose them before it heard the user.
     */
    fun interrupt(stop: Boolean) {
        val hadWork =
            synchronized(lock) {
                val now = nowMs()
                if (stop) refuseUntilMs = now + REFUSE_AFTER_STOP_MS
                for (batch in openBatches) if (batch.interruptedAtMs == null) batch.interruptedAtMs = now
                running?.job?.cancel()
                openBatches.isNotEmpty()
            }
        if (hadWork) trace?.interrupted(stop)
    }

    private suspend fun run(batch: Batch) {
        val responses = ArrayList<Pair<ToolCallItem, JsonObject>>(batch.calls.size)
        var acted = false
        for (call in batch.calls) {
            val endsObservation = call.name !in KEEPS_OBSERVATION
            val stale = synchronized(lock) { batch.observation != observationCount }
            val response =
                when {
                    busy() != null -> notStarted(call)
                    acted || (stale && endsObservation) -> notExecuted(call, NEEDS_LOOK, "NEEDS_NEW_OBSERVATION")
                    else -> runCall(batch, call, endsObservation)
                }
            if (endsObservation) acted = true
            if (response != null) responses.add(call to response)
        }

        // The server's own cancellation can follow the interruption; cancelled calls get no answer.
        // The wait counts from the interruption, so batches dropped together share it.
        val interruptedAt = synchronized(lock) { batch.interruptedAtMs }
        if (interruptedAt != null) {
            delay((interruptedAt + CANCELLATION_GRACE_MS - nowMs()).coerceIn(0L, CANCELLATION_GRACE_MS))
        }

        val answers =
            synchronized(lock) {
                if (acted) observationCount++
                val (withdrawn, answered) = responses.partition { isCancelled(it.first) }
                val open = answered.map { it.second }
                // The model gets no answer to a withdrawn call, so tell it in the next one it does get.
                withdrawn.lastOrNull { (call, response) -> mayHaveActed(call, response) }?.let { (call, _) ->
                    pendingNotice = "The withdrawn ${call.name} call may already have gone through. $CHECK_FIRST"
                }
                val notice = pendingNotice
                if (open.isEmpty() || notice == null) {
                    open
                } else {
                    pendingNotice = null
                    listOf(open.first().withResponse { put("notice", notice) }) + open.drop(1)
                }
            }
        if (answers.isNotEmpty()) send(JsonArray(answers))
    }

    /** Null when the server cancelled the call before it started. */
    private suspend fun runCall(batch: Batch, call: ToolCallItem, observe: Boolean): JsonObject? {
        val startedAt = nowMs()
        val current = Running(call)
        current.job = scope.async(start = CoroutineStart.LAZY) { perform(batch, current, observe) }
        var cancelled = false
        val start =
            synchronized(lock) {
                cancelled = isCancelled(call)
                val allowed = !cancelled && batch.interruptedAtMs == null && busy() == null
                if (allowed) running = current
                allowed
            }
        if (!start) {
            current.job.cancel()
            trace?.step(call.name, StepOutcome.CANCELLED_BEFORE_START, actionMs = 0L, totalMs = 0L)
            return if (cancelled) null else notStarted(call)
        }
        return try {
            overBudget()?.let { reason ->
                current.job.cancel()
                return notExecuted(call, reason, "BUDGET")
            }
            listener.onCallStarted(call.name)
            current.job.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            interruptedResponse(current, observe, nowMs() - startedAt)
        } catch (_: Exception) {
            envelope(call) {
                put("ok", false)
                put("message", "Tool execution failed.")
                put("error_code", "INTERNAL_ERROR")
            }
        } finally {
            synchronized(lock) { running = null }
            current.job.cancel()
            listener.onCallFinished()
        }
    }

    /**
     * The last point at which a cancellation prevents the call. Coroutine cancellation alone is not
     * enough: it takes effect only at a suspension point, and there may be none before the action.
     */
    private fun beginActing(batch: Batch, current: Running) {
        synchronized(lock) {
            if (isCancelled(current.call) || batch.interruptedAtMs != null || busy() != null) {
                throw CancellationException("Cancelled before it started")
            }
            current.stage = Stage.ACTING
        }
    }

    private suspend fun perform(batch: Batch, current: Running, observe: Boolean): JsonObject {
        val call = current.call
        val startedAt = nowMs()
        if (!observe) {
            beginActing(batch, current)
            val response = execute(call)
            val elapsed = nowMs() - startedAt
            trace?.step(call.name, response.outcome(), actionMs = elapsed, totalMs = elapsed)
            return response
        }
        return observer.duringAction {
            val mark = observer.mark()
            beginActing(batch, current)
            val response = execute(call)
            current.result = response
            current.actionMs = nowMs() - startedAt
            current.stage = Stage.OBSERVING
            if (response.errorCode() in REJECTED_BEFORE_ACTING) {
                trace?.step(call.name, StepOutcome.FAILED, current.actionMs, totalMs = current.actionMs)
                return@duringAction response
            }
            val seen = observer.observeAfterAction(mark)
            trace?.step(
                tool = call.name,
                outcome = response.outcome(),
                actionMs = current.actionMs,
                settleMs = seen.settleMs,
                totalMs = nowMs() - startedAt,
                change = seen.change,
                frame = seen.frame,
            )
            response.withObservation(seen)
        }
    }

    private fun interruptedResponse(current: Running, changesPhone: Boolean, elapsedMs: Long): JsonObject {
        val call = current.call
        val stage = current.stage
        val refused = current.result?.takeIf { stage == Stage.OBSERVING && !mayHaveActed(call, it) }
        if (refused != null && changesPhone && call.name != "wait") {
            // The action failed before the interruption, so its own error is the whole truth.
            trace?.step(call.name, StepOutcome.FAILED, actionMs = current.actionMs, totalMs = elapsedMs)
            return refused.withResponse { put("interrupted", true) }
        }
        val outcome =
            when (stage) {
                Stage.NOT_STARTED -> StepOutcome.CANCELLED_BEFORE_START
                Stage.ACTING -> StepOutcome.CANCELLED_MAY_HAVE_RUN
                Stage.OBSERVING -> StepOutcome.CANCELLED_AFTER_RUN
            }
        trace?.step(call.name, outcome, actionMs = current.actionMs, totalMs = elapsedMs)
        if (stage == Stage.NOT_STARTED || !changesPhone || call.name == "wait") return notStarted(call)
        val message =
            if (stage == Stage.ACTING) {
                "Interrupted while ${call.name} was running. It may already have gone through. $CHECK_FIRST"
            } else {
                "Interrupted after ${call.name} was sent to the phone. Its effect was not checked. $CHECK_FIRST"
            }
        listener.onInterruptedAction(call.name)
        return envelope(call) {
            put("ok", false)
            put("message", message)
            put("error_code", "INTERRUPTED")
            put("may_have_executed", true)
        }
    }

    private fun notStarted(call: ToolCallItem): JsonObject {
        val reason = busy()
        return if (reason != null) {
            notExecuted(call, reason, "BUSY", traced = true)
        } else {
            notExecuted(call, INTERRUPTED, "INTERRUPTED", traced = true)
        }
    }

    private fun notExecuted(
        call: ToolCallItem,
        message: String,
        code: String,
        traced: Boolean = false,
    ): JsonObject {
        if (!traced) trace?.step(call.name, StepOutcome.NOT_EXECUTED, actionMs = 0L, totalMs = 0L)
        return envelope(call) {
            put("ok", false)
            put("message", message)
            put("error_code", code)
            put("may_have_executed", false)
        }
    }

    /** True unless [response] shows that the call had no effect on the phone. */
    private fun mayHaveActed(call: ToolCallItem, response: JsonObject): Boolean {
        if (call.name in KEEPS_OBSERVATION || call.name == "wait") return false
        val result = response["response"] as? JsonObject ?: return true
        val yes = JsonPrimitive(true)
        return result["ok"] == yes ||
            result["may_have_executed"] == yes ||
            // type_text failed only at submitting; the text is in the field.
            result["entered"] == yes ||
            response.errorCode() == "INTERNAL_ERROR"
    }

    /** Callers hold [lock]. */
    private fun isCancelled(call: ToolCallItem): Boolean = call.id != null && call.id in cancelledIds

    private fun envelope(
        call: ToolCallItem,
        response: JsonObjectBuilder.() -> Unit,
    ): JsonObject =
        buildJsonObject {
            call.id?.let { put("id", it) }
            put("name", call.name)
            put("response", buildJsonObject(response))
        }

    private fun JsonObject.withObservation(seen: Observation): JsonObject =
        withResponse {
            put("screen_change", seen.change.name.lowercase(Locale.ROOT))
            put("settled", seen.settled)
            put(
                "frame",
                when (seen.frame) {
                    FrameStatus.SENT -> "new"
                    FrameStatus.UNCHANGED -> "unchanged"
                    FrameStatus.BLOCKED -> "blocked"
                    FrameStatus.UNAVAILABLE -> "unavailable"
                },
            )
            val controls = seen.controls?.data ?: return@withResponse
            controls["observation_id"]?.let { put("observation_id", it) }
            put("screen", JsonObject(controls - "observation_id"))
        }

    private fun JsonObject.withResponse(
        add: JsonObjectBuilder.() -> Unit,
    ): JsonObject {
        val old = this["response"]?.jsonObject ?: JsonObject(emptyMap())
        return JsonObject(this + ("response" to JsonObject(old + buildJsonObject(add))))
    }

    private fun JsonObject.errorCode(): String? =
        (this["response"] as? JsonObject)?.get("error_code")?.jsonPrimitive?.contentOrNull

    private fun JsonObject.outcome(): StepOutcome =
        if ((this["response"] as? JsonObject)?.get("ok") == JsonPrimitive(true)) StepOutcome.OK else StepOutcome.FAILED

    companion object {
        /** These neither touch the phone nor wait, so several may share one observation. */
        private val KEEPS_OBSERVATION = setOf("get_ui_tree", "draw_annotation", "clear_annotations")

        private val REJECTED_BEFORE_ACTING = setOf("INVALID_ARGS", "UNKNOWN_TOOL")

        private const val NEEDS_LOOK =
            "Not executed. Only one action runs at a time. Check its result and the current screen, then decide again."
        private const val INTERRUPTED = "Not executed. The user interrupted."
        private const val CHECK_FIRST = "Do not repeat it; look at the screen first."

        private const val MAX_CANCELLED_IDS = 256
        internal const val CANCELLATION_GRACE_MS = 200L
        internal const val REFUSE_AFTER_STOP_MS = 1_000L
    }
}
