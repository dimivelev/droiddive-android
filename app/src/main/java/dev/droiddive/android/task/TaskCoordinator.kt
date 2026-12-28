package dev.droiddive.android.task

import dev.droiddive.android.control.ActionGate
import dev.droiddive.android.worker.ActionWorker
import dev.droiddive.android.worker.TaskMemory
import dev.droiddive.android.worker.UserReply
import dev.droiddive.android.worker.WorkerEnd
import dev.droiddive.android.worker.WorkerHost
import dev.droiddive.android.worker.WorkerScreen
import dev.droiddive.android.worker.model.WorkerModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Owns the one task: its state, its revision and its cards. All calls return at once and may come
 * from any thread. [scope] should not use the main dispatcher, because reading the screen blocks.
 */
class TaskCoordinator(
    private val scope: CoroutineScope,
    model: WorkerModel,
    screen: WorkerScreen,
    private val gate: ActionGate,
    allowControlsOnly: Boolean,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : TaskControls {
    private val worker = ActionWorker(model, screen, gate, allowControlsOnly, nowMs)

    /** One try at one revision of the goal. Permits given under it end when it does. */
    private class Attempt(
        /** Not null for a pause: nothing runs until it completes. */
        val resumed: CompletableDeferred<Unit>? = null,
    ) {
        @Volatile
        var withdrawn = false
        var job: Job? = null
    }

    private class Card(val request: PendingRequest) {
        val reply = CompletableDeferred<UserReply>()

        /** The time to answer has started. */
        val delivered = CompletableDeferred<Unit>()
    }

    private class Task(val goal: String, val mode: TaskMode, ownWords: Boolean) {
        val id: String = UUID.randomUUID().toString()
        val memory = TaskMemory(goal, ownWords)
        val sessionId: String = UUID.randomUUID().toString()

        /** Instructions the worker has not seen yet, and whether they are the user's own words. */
        val updates = ArrayList<Pair<String, Boolean>>()
        var attempt = Attempt()
        var card: Card? = null
        var job: Job? = null
    }

    /** Guards [task], [queued], [voiceDelivery] and every write to [current]. Never held while waiting for anything. */
    private val lock = Any()
    private var task: Task? = null

    /** Starts when [task] has stopped. Exists only while that one is stopping. */
    private var queued: Task? = null
    private var voiceDelivery = false
    private val current = MutableStateFlow<TaskState?>(null)
    override val state: StateFlow<TaskState?> = current.asStateFlow()
    private val finals = MutableSharedFlow<TaskState>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val ended: Flow<TaskState> = finals.asSharedFlow()

    /** When the user began to speak, or null. */
    private val heldSince = MutableStateFlow<Long?>(null)

    init {
        gate.isTaskActive = { current.value?.phase?.isTerminal == false }
        gate.isTaskCardOpen = { current.value?.pending != null }
    }

    override fun start(goal: String, mode: TaskMode, ownWords: Boolean): StartResult {
        val wanted = goal.trim()
        if (wanted.isEmpty()) return StartResult.Refused("Say what should be done.")
        if (wanted.length > MAX_TEXT) return StartResult.Refused("The task is too long. Use at most $MAX_TEXT characters.")
        val new = Task(wanted, mode, ownWords)
        synchronized(lock) {
            val active = current.value?.takeIf { !it.phase.isTerminal }
            if (active != null && active.phase != TaskPhase.STOPPING) return StartResult.Busy(active.taskId)
            queued?.let { return StartResult.Busy(it.id) }
            if (!scope.isActive) return StartResult.Refused("The session has ended.")
            if (active != null) {
                queued = new
                return StartResult.Accepted(new.id, rev = 1, queued = true)
            }
            accept(new)
        }
        // Lets an action of the voice model finish its hand-off before the task looks at the screen.
        gate.awaitIdle()
        launch(new)
        return StartResult.Accepted(new.id, rev = 1)
    }

    /** Callers hold [lock] and call [launch] after leaving it. */
    private fun accept(new: Task) {
        task = new
        current.value = TaskState(new.id, rev = 1, goal = new.goal, phase = TaskPhase.ACCEPTED, status = "Starting", mode = new.mode)
        new.job = scope.launch(start = CoroutineStart.LAZY) { run(new) }
    }

    private fun launch(new: Task) {
        // Also covers a job that never got to run because the scope ended.
        new.job?.invokeOnCompletion { settle(new, null) }
        new.job?.start()
    }

    /** Callers hold [lock]. Null [taskId] means whichever is queued. */
    private fun dropQueued(taskId: String?): Boolean {
        val dropped = queued?.takeIf { taskId == null || taskId == it.id } ?: return false
        queued = null
        finals.tryEmit(
            TaskState(dropped.id, rev = 1, goal = dropped.goal, phase = TaskPhase.STOPPED, status = "Stopped before it started.", mode = dropped.mode),
        )
        return true
    }

    override fun update(taskId: String, instruction: String, ownWords: Boolean): Boolean {
        val text = instruction.trim()
        if (text.isEmpty() || text.length > MAX_TEXT) return false
        val old = synchronized(lock) {
            val task = active(taskId) ?: return false
            task.updates.add(text to ownWords)
            if (current.value?.phase == TaskPhase.PAUSED) {
                change { it.copy(rev = it.rev + 1, goal = "${it.goal}\nUpdate: $text") }
                return true
            }
            task.card = null
            change { it.copy(rev = it.rev + 1, goal = "${it.goal}\nUpdate: $text", phase = TaskPhase.RUNNING, status = "Goal updated", pending = null) }
            task.attempt.also {
                it.withdrawn = true
                task.attempt = Attempt()
            }
        }
        gate.awaitIdle()
        old.job?.cancel()
        return true
    }

    override fun stop(taskId: String?): Boolean {
        val stopped = synchronized(lock) {
            val dropped = dropQueued(taskId)
            val task = active(taskId) ?: return dropped
            task.attempt.withdrawn = true
            task.card = null
            change { it.copy(phase = TaskPhase.STOPPING, status = "Stopping", pending = null) }
            task
        }
        gate.awaitIdle()
        stopped.job?.cancel()
        return true
    }

    override fun respond(requestId: String, approved: Boolean): Boolean =
        reply(requestId, if (approved) UserReply.Approved else UserReply.Declined) { it != RequestKind.QUESTION }

    override fun answer(requestId: String, text: String, ownWords: Boolean): Boolean {
        val answer = text.trim()
        if (answer.isEmpty() || answer.length > MAX_TEXT) return false
        return reply(requestId, UserReply.Answer(answer, ownWords)) { it == RequestKind.QUESTION }
    }

    override fun setVoiceDelivery(on: Boolean) {
        synchronized(lock) {
            voiceDelivery = on
            if (!on) task?.card?.delivered?.complete(Unit)
        }
    }

    override fun requestDelivered(requestId: String): Boolean {
        synchronized(lock) {
            val card = task?.card?.takeIf { it.request.id == requestId } ?: return false
            card.delivered.complete(Unit)
            return true
        }
    }

    override fun pause(taskId: String?): Boolean {
        val old = synchronized(lock) {
            // With nobody there, a waiting task must not start either.
            dropQueued(null)
            val task = active(taskId) ?: return false
            if (current.value?.phase == TaskPhase.PAUSED) return false
            task.card = null
            change { it.copy(phase = TaskPhase.PAUSED, status = "Paused", pending = null) }
            task.attempt.also {
                it.withdrawn = true
                task.attempt = Attempt(resumed = CompletableDeferred())
            }
        }
        gate.awaitIdle()
        old.job?.cancel()
        return true
    }

    override fun resume(taskId: String): Boolean {
        synchronized(lock) {
            val task = active(taskId) ?: return false
            val resumed = task.attempt.resumed ?: return false
            task.attempt = Attempt()
            change { it.copy(phase = TaskPhase.RUNNING, status = "Continuing") }
            resumed.complete(Unit)
            return true
        }
    }

    override fun hold() {
        heldSince.compareAndSet(null, nowMs())
    }

    override fun release() {
        heldSince.value = null
    }

    private fun reply(requestId: String, reply: UserReply, fits: (RequestKind) -> Boolean): Boolean {
        synchronized(lock) {
            val task = task ?: return false
            val card = task.card?.takeIf { it.request.id == requestId && fits(it.request.kind) } ?: return false
            task.card = null
            change { it.copy(phase = TaskPhase.RUNNING, pending = null) }
            card.reply.complete(reply)
            card.delivered.complete(Unit)
            return true
        }
    }

    // ---- The task's own coroutine --------------------------------------------------------------

    private suspend fun run(task: Task) {
        while (true) {
            val attempt = synchronized(lock) {
                if (current.value?.phase == TaskPhase.STOPPING) return
                task.updates.forEach { (text, ownWords) -> task.memory.addInstruction(text, ownWords) }
                task.updates.clear()
                if (current.value?.phase == TaskPhase.ACCEPTED) change { it.copy(phase = TaskPhase.RUNNING) }
                task.attempt
            }
            if (attempt.resumed != null) {
                withTimeoutOrNull(MAX_PAUSE_MS) { attempt.resumed.await() }
                // Changes nothing if the task was resumed, also at the last moment.
                val message = "Paused for ${MAX_PAUSE_MS / 60_000} minutes, so the task was stopped.${uncertainty(task)}"
                if (settle(task, WorkerEnd.Stopped(message), attempt)) return
                continue
            }
            val end = try {
                coroutineScope {
                    synchronized(lock) { attempt.job = coroutineContext.job }
                    if (attempt.withdrawn) throw CancellationException("The goal changed")
                    worker.run(task.sessionId, task.memory, task.mode, Host(task, attempt))
                }
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (!attempt.withdrawn) throw cancelled
                continue
            } catch (_: Exception) {
                WorkerEnd.Failed("Something went wrong inside DroidDive.${uncertainty(task)}")
            }
            // An update that came at the last moment starts another round.
            if (settle(task, end, attempt)) return
        }
    }

    /**
     * Writes the final state once and starts a queued task. Null [end] means that the coroutine was
     * cancelled.
     */
    private fun settle(task: Task, end: WorkerEnd?, attempt: Attempt? = null): Boolean {
        val next = synchronized(lock) {
            val now = current.value ?: return true
            if (now.taskId != task.id || now.phase.isTerminal) return true
            if (end != null && now.phase != TaskPhase.STOPPING && attempt !== task.attempt) return false
            task.attempt.withdrawn = true
            task.card = null
            val stopped = now.copy(phase = TaskPhase.STOPPED, status = "Stopped.${uncertainty(task)}", pending = null)
            val final = when {
                now.phase == TaskPhase.STOPPING || end == null -> stopped
                end is WorkerEnd.Completed ->
                    now.copy(phase = TaskPhase.COMPLETED, status = end.message, pending = null, verified = end.verified)
                end is WorkerEnd.Failed -> now.copy(phase = TaskPhase.FAILED, status = end.message, pending = null)
                else -> stopped.copy(status = end.message)
            }
            finals.tryEmit(final)
            if (!scope.isActive) dropQueued(null)
            val next = queued
            queued = null
            // In one step, so that the voice model cannot act between the two tasks.
            if (next != null) accept(next) else current.value = final
            next
        }
        next?.let(::launch)
        return true
    }

    private fun uncertainty(task: Task): String =
        if (task.memory.mayHaveActed) " The last action may already have gone through." else ""

    private inner class Host(private val task: Task, private val attempt: Attempt) : WorkerHost {
        override fun isCurrent(): Boolean = !attempt.withdrawn

        override fun progress(step: Int, status: String) {
            synchronized(lock) {
                if (attempt.withdrawn) return
                change { it.copy(step = step, status = status) }
            }
        }

        override fun stepIsOver(requestId: String) {
            reply(requestId, UserReply.Approved) { it == RequestKind.DO_IT_YOURSELF }
        }

        override suspend fun awaitRelease() {
            val since = heldSince.value ?: return
            val left = since + MAX_HOLD_MS - nowMs()
            if (left > 0) withTimeoutOrNull(left) { heldSince.first { it == null } }
        }

        override suspend fun ask(request: PendingRequest): UserReply {
            val card = Card(request)
            synchronized(lock) {
                if (attempt.withdrawn) throw CancellationException("The task was stopped or changed")
                task.card = card
                if (!voiceDelivery) card.delivered.complete(Unit)
                val phase = if (request.kind == RequestKind.CONFIRMATION) TaskPhase.WAITING_CONFIRMATION else TaskPhase.WAITING_INPUT
                change { it.copy(phase = phase, pending = request) }
            }
            withTimeoutOrNull(MAX_DELIVERY_MS) { card.delivered.await() }
            synchronized(lock) {
                if (task.card === card) change { it.copy(pending = request.copy(answerByMs = nowMs() + ANSWER_TIMEOUT_MS)) }
            }
            withTimeoutOrNull(ANSWER_TIMEOUT_MS) { card.reply.await() }?.let { return it }
            synchronized(lock) {
                if (task.card === card) {
                    task.card = null
                    change { it.copy(phase = TaskPhase.RUNNING, pending = null) }
                }
                // Has no effect if the user answered in the very last moment.
                card.reply.complete(UserReply.None)
            }
            return card.reply.await()
        }
    }

    private fun active(taskId: String?): Task? {
        val now = current.value ?: return null
        if (now.phase.isTerminal || now.phase == TaskPhase.STOPPING) return null
        return task?.takeIf { it.id == now.taskId && (taskId == null || taskId == it.id) }
    }

    /** Callers hold [lock]. */
    private fun change(edit: (TaskState) -> TaskState) {
        current.value?.let { current.value = edit(it) }
    }

    companion object {
        const val ANSWER_TIMEOUT_MS = 60_000L

        /** After this the time to answer starts even if voice never delivered the question. */
        const val MAX_DELIVERY_MS = 60_000L
        const val MAX_PAUSE_MS = 600_000L
        const val MAX_HOLD_MS = 3_000L
        private const val MAX_TEXT = 2_000
    }
}
