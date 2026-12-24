package dev.droiddive.android.task

import kotlinx.coroutines.flow.StateFlow

enum class TaskPhase {
    ACCEPTED, RUNNING, WAITING_INPUT, WAITING_CONFIRMATION, PAUSED, STOPPING, STOPPED, COMPLETED, FAILED;

    val isTerminal: Boolean get() = this == STOPPED || this == COMPLETED || this == FAILED
}

enum class RequestKind { CONFIRMATION, QUESTION, DO_IT_YOURSELF }

/** Something only the user can resolve. [app], [target] and [text] come from the screen, not from the model. */
data class PendingRequest(
    val id: String,
    val kind: RequestKind,
    val prompt: String,
    val app: String? = null,
    val target: String? = null,
    val text: String? = null,
)

data class TaskState(
    val taskId: String,
    val rev: Int,
    val goal: String,
    val phase: TaskPhase,
    val step: Int = 0,
    val status: String = "",
    val pending: PendingRequest? = null,
    val verified: Boolean = false,
)

sealed interface StartResult {
    data class Accepted(val taskId: String, val rev: Int) : StartResult
    data class Busy(val activeTaskId: String) : StartResult
    data class Refused(val reason: String) : StartResult
}

/** What the HUD, the app and later the voice tier may do with a task. Every call returns at once. */
interface TaskControls {
    val state: StateFlow<TaskState?>

    fun start(goal: String): StartResult

    fun update(taskId: String, instruction: String): Boolean

    fun respond(requestId: String, approved: Boolean): Boolean

    fun answer(requestId: String, text: String): Boolean

    fun resume(taskId: String): Boolean

    /** Cancels the worker directly, without any model. */
    fun stop(taskId: String? = null): Boolean
}
