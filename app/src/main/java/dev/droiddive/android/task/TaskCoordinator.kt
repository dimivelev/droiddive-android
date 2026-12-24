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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : TaskControls {
    private val worker = ActionWorker(model, screen, gate, allowControlsOnly, nowMs)

    /** One try at one revision of the goal. Permits given under it end when it does. */
    private class Attempt {
        @Volatile
        var withdrawn = false
        var job: Job? = null
    }

    private class Card(val request: PendingRequest, val reply: CompletableDeferred<UserReply>)

    private class Task(val id: String, val memory: TaskMemory) {
        val sessionId: String = UUID.randomUUID().toString()
        val updates = ArrayList<String>()
        var attempt = Attempt()
        var card: Card? = null
        var job: Job? = null
    }

    /** Guards [task] and every write to [current]. Never held while waiting for anything. */
    private val lock = Any()
    private var task: Task? = null
    private val current = MutableStateFlow<TaskState?>(null)
    override val state: StateFlow<TaskState?> = current.asStateFlow()

    init {
        gate.isTaskActive = { current.value?.phase?.isTerminal == false }
        gate.isTaskCardOpen = { current.value?.pending != null }
    }

    override fun start(goal: String): StartResult {
        val wanted = goal.trim()
        if (wanted.isEmpty()) return StartResult.Refused("Say what should be done.")
        if (wanted.length > MAX_TEXT) return StartResult.Refused("The task is too long. Use at most $MAX_TEXT characters.")
        val started = synchronized(lock) {
            val active = current.value?.takeIf { !it.phase.isTerminal }
            if (active != null) return StartResult.Busy(active.taskId)
            if (!scope.isActive) return StartResult.Refused("The session has ended.")
            val new = Task(UUID.randomUUID().toString(), TaskMemory(wanted))
            task = new
            current.value = TaskState(new.id, rev = 1, goal = wanted, phase = TaskPhase.ACCEPTED, status = "Starting")
            new.job = scope.launch(start = CoroutineStart.LAZY) { run(new) }
            new
        }
        // Lets an action of the voice model finish its hand-off before the task looks at the screen.
        gate.awaitIdle()
        val job = started.job
        // Also covers a job that never got to run because the scope ended.
        job?.invokeOnCompletion { settle(started, null) }
        job?.start()
        return StartResult.Accepted(started.id, rev = 1)
    }

    override fun update(taskId: String, instruction: String): Boolean {
        val text = instruction.trim()
        if (text.isEmpty() || text.length > MAX_TEXT) return false
        val old = synchronized(lock) {
            val task = active(taskId) ?: return false
            task.updates.add(text)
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
            val task = active(taskId) ?: return false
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

    override fun answer(requestId: String, text: String): Boolean {
        val answer = text.trim()
        if (answer.isEmpty() || answer.length > MAX_TEXT) return false
        return reply(requestId, UserReply.Answer(answer)) { it == RequestKind.QUESTION }
    }

    /** Nothing pauses a task yet; that comes with the voice connection. */
    override fun resume(taskId: String): Boolean = false

    private fun reply(requestId: String, reply: UserReply, fits: (RequestKind) -> Boolean): Boolean {
        synchronized(lock) {
            val task = task ?: return false
            val card = task.card?.takeIf { it.request.id == requestId && fits(it.request.kind) } ?: return false
            task.card = null
            change { it.copy(phase = TaskPhase.RUNNING, pending = null) }
            card.reply.complete(reply)
            return true
        }
    }

    // ---- The task's own coroutine --------------------------------------------------------------

    private suspend fun run(task: Task) {
        while (true) {
            val attempt = synchronized(lock) {
                if (current.value?.phase == TaskPhase.STOPPING) return
                task.updates.forEach(task.memory::addInstruction)
                task.updates.clear()
                if (current.value?.phase == TaskPhase.ACCEPTED) change { it.copy(phase = TaskPhase.RUNNING) }
                task.attempt
            }
            val end = try {
                coroutineScope {
                    synchronized(lock) { attempt.job = coroutineContext.job }
                    if (attempt.withdrawn) throw CancellationException("The goal changed")
                    worker.run(task.sessionId, task.memory, Host(task, attempt))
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

    /** Writes the final state once. Null [end] means that the coroutine was cancelled. */
    private fun settle(task: Task, end: WorkerEnd?, attempt: Attempt? = null): Boolean {
        synchronized(lock) {
            val now = current.value ?: return true
            if (now.taskId != task.id || now.phase.isTerminal) return true
            if (end != null && now.phase != TaskPhase.STOPPING && attempt !== task.attempt) return false
            task.attempt.withdrawn = true
            task.card = null
            change {
                val stopped = it.copy(phase = TaskPhase.STOPPED, status = "Stopped.${uncertainty(task)}", pending = null)
                when {
                    it.phase == TaskPhase.STOPPING || end == null -> stopped
                    end is WorkerEnd.Completed ->
                        it.copy(phase = TaskPhase.COMPLETED, status = end.message, pending = null, verified = end.verified)
                    end is WorkerEnd.Failed -> it.copy(phase = TaskPhase.FAILED, status = end.message, pending = null)
                    else -> stopped.copy(status = end.message)
                }
            }
            return true
        }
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

        override suspend fun ask(request: PendingRequest): UserReply {
            val card = Card(request, CompletableDeferred())
            synchronized(lock) {
                if (attempt.withdrawn) throw CancellationException("The task was stopped or changed")
                task.card = card
                val phase = if (request.kind == RequestKind.CONFIRMATION) TaskPhase.WAITING_CONFIRMATION else TaskPhase.WAITING_INPUT
                change { it.copy(phase = phase, pending = request) }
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
        private const val MAX_TEXT = 2_000
    }
}
