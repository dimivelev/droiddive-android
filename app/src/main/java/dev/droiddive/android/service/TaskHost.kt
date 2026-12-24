package dev.droiddive.android.service

import dev.droiddive.android.runtime.isActive
import dev.droiddive.android.task.StartResult
import dev.droiddive.android.task.TaskControls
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

    companion object {
        val NONE =
            object : TaskLink {
                override val isTaskActive = false

                override fun stopTask() = false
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
            controls.state.map { it.isActive() }.distinctUntilChanged().collectLatest { active ->
                while (active) {
                    val reason = stopReason()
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

    fun start(goal: String) {
        val text = goal.trim()
        if (text.isEmpty() || closed) return
        scope.launch {
            if (controls.state.value.isActive() || !starting.compareAndSet(false, true)) {
                say("A task is already running. Stop it before starting another.")
                return@launch
            }
            try {
                val problem = startProblem() ?: stopReason()
                if (problem != null) {
                    say("Task not started: ${problem.trimEnd('.')}.")
                    return@launch
                }
                if (closed) return@launch
                onStarting()
                when (val result = controls.start(text)) {
                    is StartResult.Accepted -> if (closed) controls.stop()
                    is StartResult.Busy -> say("A task is already running. Stop it before starting another.")
                    is StartResult.Refused -> say("Task not started: ${result.reason.trimEnd('.')}.")
                }
            } finally {
                starting.set(false)
            }
        }
    }

    fun answer(requestId: String, text: String) {
        if (text.isBlank()) return
        if (!controls.answer(requestId, text.trim())) say("That question is no longer open.")
    }

    fun respond(requestId: String, approved: Boolean): Boolean = controls.respond(requestId, approved)

    /** Needs no model and no network. */
    override fun stopTask(): Boolean = controls.stop()

    /** The session is over: no task may run on or start. */
    fun close() {
        closed = true
        controls.stop()
    }

    private companion object {
        const val WATCH_INTERVAL_MS = 500L
    }
}
