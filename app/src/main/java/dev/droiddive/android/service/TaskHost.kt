package dev.droiddive.android.service

import dev.droiddive.android.runtime.isActive
import dev.droiddive.android.task.StartResult
import dev.droiddive.android.task.TaskControls
import dev.droiddive.android.task.TaskMode
import dev.droiddive.android.task.TaskPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** What the voice session needs to know about, and may do to, the worker's task. */
interface TaskLink {
    /** While true, the voice model gets no screen frames and may not touch the phone. */
    val isTaskActive: Boolean

    fun stopTask(): Boolean

    /** Voice has been gone too long. False if there was nothing to pause. */
    fun pauseTask(): Boolean

    /** Tells the user if the question is no longer open. */
    fun answer(requestId: String, text: String)

    /** On while voice reads questions aloud; see [TaskControls.setVoiceDelivery]. */
    fun setVoiceDelivery(on: Boolean)

    fun requestDelivered(requestId: String)

    companion object {
        val NONE =
            object : TaskLink {
                override val isTaskActive = false

                override fun stopTask() = false

                override fun pauseTask() = false

                override fun answer(requestId: String, text: String) = Unit

                override fun setVoiceDelivery(on: Boolean) = Unit

                override fun requestDelivered(requestId: String) = Unit
            }
    }
}

/**
 * Connects a [TaskControls] to the running session: who may start a task, when the voice model must
 * step back, and what ends a task without anybody asking.
 */
class TaskHost(
    private val controls: TaskControls,
    private val scope: CoroutineScope,
    /** Why no task can start (model not set up, no consent), or null. */
    private val startProblem: suspend () -> String?,
    /** Runs before a task starts, with [isTaskActive] already true: stops the voice model's action. */
    private val onStarting: () -> Unit,
    /** Why a running task must stop now (screen locked, accessibility off), or null. */
    private val stopReason: () -> String?,
    /** Tells the user something in the app. Never reaches a model. */
    private val say: (String) -> Unit,
) : TaskLink {
    private val starting = AtomicBoolean(false)

    @Volatile
    private var closed = false

    override val isTaskActive: Boolean
        get() = starting.get() || controls.state.value.isActive()

    init {
        scope.launch {
            // By id, because a queued task follows the stopped one without a gap.
            controls.state.map { state -> state?.takeIf { it.isActive() }?.taskId }.distinctUntilChanged().collectLatest { id ->
                while (id != null) {
                    // A paused task does nothing; [resumeTask] checks before it goes on.
                    val reason = if (controls.state.value?.phase == TaskPhase.PAUSED) null else stopReason()
                    if (reason != null) {
                        controls.stop()
                        say("Task stopped: $reason.")
                        break
                    }
                    delay(WATCH_INTERVAL_MS)
                }
            }
        }
    }

    /** Starts a task the user typed and tells them if that fails. */
    fun start(goal: String) {
        if (goal.isBlank() || closed) return
        scope.launch {
            when (val result = startTask(goal, TaskMode.ACT, ownWords = true)) {
                is StartResult.Accepted -> if (result.queued) say("The task starts when the current one has stopped.")
                is StartResult.Busy -> say("A task is already running. Stop it before starting another.")
                is StartResult.Refused -> say("Task not started: ${result.reason.trimEnd('.')}.")
            }
        }
    }

    /** The one way to start a task, for the app and for voice. [ownWords]: the user typed exactly this goal. */
    suspend fun startTask(goal: String, mode: TaskMode, ownWords: Boolean = false): StartResult {
        // While a task is stopping, one more may wait for it.
        val running = controls.state.value?.takeIf { it.isActive() && it.phase != TaskPhase.STOPPING }
        if (running != null) return StartResult.Busy(running.taskId)
        if (!starting.compareAndSet(false, true)) return StartResult.Refused("Another task is just starting.")
        try {
            val problem = startProblem() ?: stopReason()
            if (problem != null) return StartResult.Refused(problem)
            if (closed) return StartResult.Refused(SESSION_ENDED)
            onStarting()
            val result = controls.start(goal.trim(), mode, ownWords)
            if (closed) {
                controls.stop()
                return StartResult.Refused(SESSION_ENDED)
            }
            return result
        } finally {
            starting.set(false)
        }
    }

    /** Goes on with a paused task, unless the phone is not ready for it. */
    fun resumeTask(taskId: String): Boolean = !closed && stopReason() == null && controls.resume(taskId)

    /** The user pressed "Continue". */
    fun continueTask() {
        val paused = controls.state.value?.takeIf { it.phase == TaskPhase.PAUSED } ?: return
        scope.launch {
            if (!resumeTask(paused.taskId)) {
                say(stopReason()?.let { "Task not continued: $it." } ?: "The task is no longer paused.")
            }
        }
    }

    /** Only for what the user typed. */
    override fun answer(requestId: String, text: String) {
        if (text.isBlank()) return
        if (!controls.answer(requestId, text.trim(), ownWords = true)) say("That question is no longer open.")
    }

    fun respond(requestId: String, approved: Boolean): Boolean = controls.respond(requestId, approved)

    override fun pauseTask(): Boolean = controls.pause()

    override fun setVoiceDelivery(on: Boolean) = controls.setVoiceDelivery(on)

    override fun requestDelivered(requestId: String) {
        controls.requestDelivered(requestId)
    }

    /** Needs no model and no network. */
    override fun stopTask(): Boolean = controls.stop()

    /** The session is over: no task may run on or start. */
    fun close() {
        closed = true
        controls.stop()
    }

    private companion object {
        const val WATCH_INTERVAL_MS = 500L
        const val SESSION_ENDED = "The session has ended."
    }
}
