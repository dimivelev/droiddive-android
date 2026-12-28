package dev.droiddive.android.task

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

enum class TaskPhase {
    ACCEPTED, RUNNING, WAITING_INPUT, WAITING_CONFIRMATION, PAUSED, STOPPING, STOPPED, COMPLETED, FAILED;

    val isTerminal: Boolean get() = this == STOPPED || this == COMPLETED || this == FAILED
}

/** [LOOK] only answers a question about the screen and never acts on the phone. */
enum class TaskMode { ACT, LOOK }

enum class RequestKind { CONFIRMATION, QUESTION, DO_IT_YOURSELF }

/** What the app will do after an approval, taken from the action itself and not from what the model says about it. */
enum class RequestedAction {
    TAP, LONG_PRESS, SWIPE, TYPE, TYPE_AND_ENTER, PRESS_ENTER, PRESS_BACK, PRESS_HOME, PRESS_KEY, SCROLL, OPEN_APP, OPEN_LINK
}

/**
 * Something only the user can resolve. [app], [target] and [text] come from the screen, not from the model.
 * Two actions have no target on the screen: for OPEN_LINK it is the address that will be opened, and for
 * OPEN_APP the name that the model gave.
 */
data class PendingRequest(
    val id: String,
    val kind: RequestKind,
    val prompt: String,
    val app: String? = null,
    val target: String? = null,
    val text: String? = null,
    /** For display only: nothing is decided by it. */
    val action: RequestedAction? = null,
    /**
     * For display only: when the time to answer ends, in milliseconds of System.nanoTime. Null while that
     * time has not started, because voice is still reading the request aloud.
     */
    val answerByMs: Long? = null,
) {
    companion object {
        /** Stands in for [target] when the screen gives the control no name. */
        const val NO_LABEL = "a button without a label"
    }
}

data class TaskState(
    val taskId: String,
    val rev: Int,
    val goal: String,
    val phase: TaskPhase,
    val step: Int = 0,
    val status: String = "",
    val pending: PendingRequest? = null,
    val verified: Boolean = false,
    val mode: TaskMode = TaskMode.ACT,
)

sealed interface StartResult {
    /** [queued] means that it starts once the task that is stopping has stopped. */
    data class Accepted(val taskId: String, val rev: Int, val queued: Boolean = false) : StartResult
    data class Busy(val activeTaskId: String) : StartResult
    data class Refused(val reason: String) : StartResult
}

/**
 * What the HUD, the app and the voice tier may do with a task. Every call returns at once.
 *
 * ownWords is true only if the user typed exactly this text. Anything a model wrote is not, even if
 * it repeats the user: a web address in it opens only after approval.
 */
interface TaskControls {
    val state: StateFlow<TaskState?>

    /**
     * Every final state, once per task and without replay. A queued task replaces the stopped one in
     * [state] in one step, so only this flow is sure to show the end of each.
     */
    val ended: Flow<TaskState> get() = emptyFlow()

    fun start(goal: String, mode: TaskMode = TaskMode.ACT, ownWords: Boolean = false): StartResult

    /** A paused task takes the instruction but stays paused until [resume]. */
    fun update(taskId: String, instruction: String, ownWords: Boolean = false): Boolean

    fun respond(requestId: String, approved: Boolean): Boolean

    fun answer(requestId: String, text: String, ownWords: Boolean = false): Boolean

    /**
     * While on, the time to answer a card starts when [requestDelivered] is called for it, or after a
     * time limit. While off, it starts at once; switching off starts it for a card that is waiting.
     */
    fun setVoiceDelivery(on: Boolean) = Unit

    /** Voice has finished speaking this request. False if it is no longer open. */
    fun requestDelivered(requestId: String): Boolean = false

    /** Voice has been gone too long. Expires an open request; only [resume] or [stop] leaves this state. */
    fun pause(taskId: String? = null): Boolean

    fun resume(taskId: String): Boolean

    /**
     * The user is speaking: no new action starts until [release], or until a time limit passes.
     * Repeated calls do not extend it.
     */
    fun hold()

    fun release()

    /** Cancels the worker directly, without any model. Null also drops a queued task. */
    fun stop(taskId: String? = null): Boolean
}
