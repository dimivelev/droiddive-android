package dev.droiddive.android.voice

import dev.droiddive.android.protocol.ToolCallItem
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.StartResult
import dev.droiddive.android.task.TaskControls
import dev.droiddive.android.task.TaskMode
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState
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
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Runs the voice model's calls in task mode, one at a time, and answers each once.
 *
 * Starting, changing and approving need words of the user, see [VoiceFloor]. Stopping needs nothing
 * and never waits behind another call.
 */
internal class VoiceToolCalls(
    private val scope: CoroutineScope,
    private val controls: TaskControls,
    private val floor: VoiceFloor,
    private val events: TaskEvents,
    private val start: suspend (String, TaskMode) -> StartResult,
    private val phone: suspend (ToolCallItem) -> JsonObject,
    private val matchApproval: (String) -> Boolean?,
    private val link: VoiceLink,
    private val redact: (String) -> String,
    private val nowMs: () -> Long,
    /** Called when calls have been answered. */
    private val onHandled: () -> Unit,
) {
    private class Call(val item: ToolCallItem, val atMs: Long) {
        /** The user or the server took it back. It must have no effect from then on. */
        @Volatile
        var withdrawn = false

        /** The server took it back and expects no answer. */
        @Volatile
        var cancelled = false
        var action: Deferred<JsonObject>? = null
    }

    private class InvalidArgument(message: String) : Exception(message)

    private val lock = Any()
    private val queue = Channel<Call>(Channel.UNLIMITED)

    // Guarded by lock.
    private val seenIds = LinkedHashSet<String>()
    private val unsent = LinkedHashMap<String, JsonObject>()
    private val open = LinkedHashSet<Call>()
    private var refuseUntilMs = Long.MIN_VALUE

    init {
        scope.launch {
            for (call in queue) {
                try {
                    answer(call, run(call))
                } finally {
                    synchronized(lock) { open.remove(call) }
                    floor.callsHandled(1)
                    onHandled()
                }
            }
        }
    }

    fun submit(items: List<ToolCallItem>) {
        for (item in items) {
            val call = Call(item, nowMs())
            var again: JsonObject? = null
            val isNew =
                synchronized(lock) {
                    val id = item.id
                    if (id != null && !seenIds.add(id)) {
                        again = unsent.remove(id)
                        false
                    } else {
                        while (seenIds.size > MAX_IDS) seenIds.remove(seenIds.first())
                        if (item.name == "stop_task") open.forEach(::withdraw)
                        if (nowMs() < refuseUntilMs) call.withdrawn = true
                        open.add(call)
                        true
                    }
                }
            // A repeated call is never executed again. It is answered only if its answer got lost.
            again?.let { send(item.id, it) }
            if (!isNew) continue
            floor.callsArrived(1)
            if (item.name == "stop_task") {
                answer(call, envelope(item) { stop(item) })
                synchronized(lock) { open.remove(call) }
                floor.callsHandled(1)
            } else {
                queue.trySend(call)
            }
        }
        onHandled()
    }

    fun cancel(ids: Collection<String>) {
        synchronized(lock) {
            for (id in ids) {
                // Also covers a call that arrives after its cancellation.
                if (id.isNotBlank()) seenIds.add(id)
                unsent.remove(id)
            }
            for (call in open) {
                if (call.item.id == null || call.item.id !in ids) continue
                call.cancelled = true
                withdraw(call)
            }
        }
    }

    /** With [stop], calls of the next moment are refused too: the model chose them before it heard the user. */
    fun interrupt(stop: Boolean) {
        synchronized(lock) {
            if (stop) refuseUntilMs = nowMs() + REFUSE_AFTER_STOP_MS
            open.forEach(::withdraw)
        }
    }

    /** Ends only an action on the phone; the task that is about to start may come from a call here. */
    fun yieldPhone() {
        synchronized(lock) {
            for (call in open) if (call.action != null) withdraw(call)
        }
    }

    fun disconnected() {
        synchronized(lock) {
            for (call in open) withdraw(call)
        }
    }

    /** A new conversation: the server has forgotten all earlier calls. */
    fun newConversation() {
        synchronized(lock) {
            seenIds.clear()
            unsent.clear()
            for (call in open) {
                call.cancelled = true
                withdraw(call)
            }
        }
    }

    private fun withdraw(call: Call) {
        call.withdrawn = true
        call.action?.cancel()
    }

    private suspend fun run(call: Call): JsonObject {
        val item = call.item
        val response =
            try {
                if (call.withdrawn) {
                    envelope(item) { interrupted() }
                } else {
                    when (item.name) {
                        "start_task" -> start(call)
                        "update_task" -> update(call)
                        "respond_confirmation" -> respond(call)
                        "get_task_status" -> envelope(item) { status(item) }
                        "open_app" -> {
                            item.text("query")
                            act(call)
                        }
                        "press_key" -> {
                            if (item.text("key").lowercase(Locale.ROOT) !in KEYS) throw InvalidArgument("key must be back or home.")
                            act(call)
                        }
                        else -> envelope(item) { error("unknown_tool", "There is no such tool.") }
                    }
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                envelope(item) { interrupted() }
            } catch (e: InvalidArgument) {
                envelope(item) { error("invalid_args", e.message.orEmpty()) }
            } catch (_: Exception) {
                envelope(item) { error("internal", "Something went wrong inside DroidDive.") }
            }
        // The server's own cancellation can follow an interruption; then no answer is expected.
        if (call.withdrawn && !call.cancelled) delay(CANCELLATION_GRACE_MS)
        return response
    }

    // ---- The tools -------------------------------------------------------------------------------

    private suspend fun start(call: Call): JsonObject {
        val item = call.item
        val limits = item.optionalText("constraints")
        val goal = item.text("goal") + if (limits == null) "" else "\nConstraints: $limits"
        val mode =
            when (item.text("mode").lowercase(Locale.ROOT)) {
                "act" -> TaskMode.ACT
                "look" -> TaskMode.LOOK
                else -> throw InvalidArgument("mode must be act or look.")
            }
        val turn = await(call) { floor.use() } ?: return envelope(item) { refused(call) }
        var accepted = false
        try {
            if (call.withdrawn) return envelope(item) { interrupted() }
            return when (val result = start(goal, mode)) {
                is StartResult.Accepted -> {
                    if (call.withdrawn) {
                        controls.stop(result.taskId)
                        return envelope(item) { interrupted() }
                    }
                    accepted = true
                    events.startedByVoice(result.taskId, result.queued)
                    envelope(item) {
                        put("task_id", result.taskId)
                        put("rev", result.rev)
                        put("status", if (result.queued) "queued" else "accepted")
                        put("message", "It has only started. Wait for its final event before you say anything about the result.")
                    }
                }
                is StartResult.Busy ->
                    envelope(item) {
                        put("active_task", result.activeTaskId)
                        error("busy", "Another task is active. Change it with update_task, or stop it first if the user wants that.")
                    }
                is StartResult.Refused -> envelope(item) { error("refused", result.reason) }
            }
        } finally {
            if (!accepted) floor.release(turn)
        }
    }

    private suspend fun update(call: Call): JsonObject {
        val item = call.item
        val taskId = item.text("task_id")
        val instruction = item.text("instruction")
        val requestId = item.optionalText("request_id")
        if (active(taskId) == null) return envelope(item) { notActive() }
        val turn = await(call) { floor.use() } ?: return envelope(item) { refused(call) }
        var done = false
        try {
            if (call.withdrawn) return envelope(item) { interrupted() }
            val now = active(taskId) ?: return envelope(item) { notActive() }
            val open = now.pending?.takeIf { it.kind == RequestKind.QUESTION }
            // Words that were said before the question reached the user are not its answer.
            val question =
                open?.takeIf {
                    val heard = events.heardAt(it.id)
                    heard != null && turn.began > heard && (requestId == null || requestId == it.id)
                }
            if (requestId != null && question == null) {
                val wrongTool = now.pending?.id == requestId
                return envelope(item) {
                    if (wrongTool && open != null) {
                        error("not_asked", "The user has not heard this question yet. For something else, leave out request_id.")
                    } else if (wrongTool) {
                        error("wrong_tool", "This request needs a yes or no: use respond_confirmation. To change the task, leave out request_id.")
                    } else {
                        error("not_open", "This request is no longer open.")
                    }
                }
            }
            done =
                when {
                    question != null -> controls.answer(question.id, instruction).also { if (it) events.answeredByVoice(question.id) }
                    now.phase == TaskPhase.PAUSED && isContinue(instruction) -> controls.resume(taskId)
                    now.phase == TaskPhase.PAUSED -> controls.update(taskId, instruction) && controls.resume(taskId)
                    else -> controls.update(taskId, instruction)
                }
            return envelope(item) {
                if (done) put("rev", controls.state.value?.takeIf { it.taskId == taskId }?.rev ?: now.rev) else notActive()
            }
        } finally {
            if (!done) floor.release(turn)
        }
    }

    private suspend fun respond(call: Call): JsonObject {
        val item = call.item
        val requestId = item.text("request_id")
        val approve =
            when (item.text("decision").lowercase(Locale.ROOT)) {
                "approve" -> true
                "decline" -> false
                else -> throw InvalidArgument("decision must be approve or decline.")
            }
        // "yes" may be followed by "but change it", so wait until the utterance is over.
        while (!floor.isSettled(call.atMs) && nowMs() - call.atMs < LONGEST_SETTLE_MS && !call.withdrawn) delay(POLL_MS)
        if (call.withdrawn) return envelope(item) { interrupted() }
        val request = controls.state.value?.pending?.takeIf { it.id == requestId }
            ?: return envelope(item) { error("not_open", "This request is no longer open.") }
        if (request.kind == RequestKind.QUESTION) {
            return envelope(item) { error("wrong_tool", "This is a question: use update_task with this request_id.") }
        }
        if (request.kind == RequestKind.DO_IT_YOURSELF) {
            return envelope(item) { error("card_only", "Only the user can finish this step, by tapping \"I did it\" on the card.") }
        }
        val heard = events.heardAt(requestId)
        val verdict =
            if (heard == null || !floor.isSettled(call.atMs)) {
                VoiceFloor.Verdict.NOT_HEARD
            } else {
                // The model and the user's own words must agree on an approval.
                floor.verdict(heard) { text -> matchApproval(text)?.takeIf { yes -> !yes || approve } }
            }
        return envelope(item) {
            when (verdict) {
                VoiceFloor.Verdict.YES, VoiceFloor.Verdict.NO -> {
                    val yes = verdict == VoiceFloor.Verdict.YES
                    events.answeredByVoice(requestId)
                    if (controls.respond(requestId, yes)) {
                        put("status", if (yes) "approved" else "declined")
                    } else {
                        error("not_open", "This request is no longer open.")
                    }
                }
                VoiceFloor.Verdict.UNCLEAR, VoiceFloor.Verdict.NOT_HEARD -> {
                    put("status", "still_open")
                    error(
                        "no_clear_answer",
                        "Nothing was approved. Only a plain yes or no right after the whole question counts, or a tap on the card. The app will have the question asked again.",
                    )
                }
            }
        }
    }

    /** Only words written by the app, so that asking for the status brings in nothing from the screen. */
    private fun JsonObjectBuilder.status(item: ToolCallItem) {
        val now = controls.state.value
        val wanted = item.optionalText("task_id")
        if (wanted != null && wanted == events.queuedTask()) {
            put("task_id", wanted)
            put("status", "queued")
            put("message", "It starts when the present task has stopped.")
            return
        }
        if (now == null || (wanted != null && wanted != now.taskId)) {
            put("status", "none")
            put("message", "There is no such task.")
            return
        }
        put("task_id", now.taskId)
        put("status", TaskEvents.phaseName(now.phase))
        put("step", now.step)
        put("rev", now.rev)
        if (now.phase == TaskPhase.COMPLETED) put("verified", now.verified)
        if (now.phase.isTerminal && !events.wasReported(now.taskId)) put("message", "The report follows as an event.")
        now.pending?.let {
            put("pending_request", it.id)
            put("pending_kind", it.kind.name.lowercase(Locale.ROOT))
        }
    }

    private fun JsonObjectBuilder.stop(item: ToolCallItem) {
        val stopped = runCatching { controls.stop(item.optionalText("task_id")) }.getOrDefault(false)
        if (stopped) {
            put("status", "stopping")
            put("message", "Say that it has stopped only after its final event.")
        } else {
            notActive()
        }
    }

    private suspend fun act(call: Call): JsonObject {
        val item = call.item
        if (isTaskActive()) return envelope(item) { taskIsUsingThePhone() }
        await(call) { floor.useForDirectAction().takeIf { it } } ?: return envelope(item) { refused(call) }
        val action = scope.async(start = CoroutineStart.LAZY) { phone(item) }
        val begins =
            synchronized(lock) {
                val allowed = !call.withdrawn && !isTaskActive()
                if (allowed) call.action = action
                allowed
            }
        if (!begins) {
            action.cancel()
            return envelope(item) { if (call.withdrawn) interrupted() else taskIsUsingThePhone() }
        }
        val result =
            try {
                action.await()["response"] as? JsonObject
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                return envelope(item) { unclear() }
            } catch (_: Exception) {
                return envelope(item) { unclear() }
            } finally {
                action.cancel()
            }
        // Nothing else of the result goes out: it could describe the screen.
        return envelope(item) {
            put("ok", result?.get("ok") == JsonPrimitive(true))
            (result?.get("message") as? JsonPrimitive)?.contentOrNull?.let { put("message", redact(it)) }
            for (key in listOf("error_code", "may_have_executed")) {
                (result?.get(key) as? JsonPrimitive)?.let { put(key, it) }
            }
        }
    }

    // ---- Helpers ---------------------------------------------------------------------------------

    /** Transcripts can lag behind the call that they caused. */
    private suspend fun <T : Any> await(call: Call, take: () -> T?): T? {
        while (!call.withdrawn) {
            take()?.let { return it }
            if (nowMs() - call.atMs >= VoiceFloor.LATE_TRANSCRIPT_MS) return null
            delay(POLL_MS)
        }
        return null
    }

    private fun isTaskActive(): Boolean = controls.state.value?.phase?.isTerminal == false

    private fun active(taskId: String): TaskState? =
        controls.state.value?.takeIf { it.taskId == taskId && !it.phase.isTerminal && it.phase != TaskPhase.STOPPING }

    private fun JsonObjectBuilder.error(code: String, message: String) {
        put("error", code)
        put("message", message)
    }

    private fun JsonObjectBuilder.notActive() = error("not_active", "This task is not active. If the user wants more, start a new one.")

    private fun JsonObjectBuilder.interrupted() = error("interrupted", "Not executed. The user interrupted.")

    private fun JsonObjectBuilder.unclear() {
        put("may_have_executed", true)
        error("interrupted", "It was interrupted and may already have gone through. Do not repeat it unless the user asks.")
    }

    private fun JsonObjectBuilder.taskIsUsingThePhone() = error("busy", "Not executed. A task is using the phone.")

    private fun JsonObjectBuilder.refused(call: Call) =
        if (call.withdrawn) {
            interrupted()
        } else {
            error("needs_user", "Not executed. This needs a new request by the user, made after the last task event. Ask the user.")
        }

    private fun envelope(item: ToolCallItem, response: JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject {
            item.id?.let { put("id", it) }
            put("name", item.name)
            put("response", buildJsonObject(response))
        }

    private fun answer(call: Call, response: JsonObject) {
        if (!call.cancelled) send(call.item.id, response)
    }

    private fun send(id: String?, response: JsonObject) {
        if (link.sendToolResponses(JsonArray(listOf(response))) || id == null) return
        synchronized(lock) {
            unsent[id] = response
            while (unsent.size > MAX_IDS) unsent.remove(unsent.keys.first())
        }
    }

    private fun ToolCallItem.optionalText(name: String): String? =
        (args[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }

    private fun ToolCallItem.text(name: String): String =
        optionalText(name) ?: throw InvalidArgument("$name is missing.")

    companion object {
        private val KEYS = setOf("back", "home")
        private val CONTINUE = setOf("continue", "continue it", "continue the task", "resume", "resume it", "resume the task", "go on")
        private const val MAX_IDS = 256
        private const val POLL_MS = 50L
        private const val CANCELLATION_GRACE_MS = 200L
        private const val LONGEST_SETTLE_MS = 3_000L
        const val REFUSE_AFTER_STOP_MS = 1_000L

        private fun isContinue(instruction: String): Boolean =
            instruction.trim().trimEnd('.', '!').lowercase(Locale.ROOT) in CONTINUE
    }
}
