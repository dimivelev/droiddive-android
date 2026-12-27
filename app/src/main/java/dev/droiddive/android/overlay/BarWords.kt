package dev.droiddive.android.overlay

import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.runtime.isActive
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.TaskMode
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState
import dev.droiddive.android.ui.design.Signal

/** What the button in the voice bar does. */
enum class VoiceAction { START, CANCEL, MUTE, UNMUTE, INTERRUPT }

/** The voice bar in one state: signal, word, second line and button. */
data class VoiceLook(
    val signal: Signal,
    val word: String,
    val line: String,
    val button: String,
    val action: VoiceAction,
)

enum class TaskButton(val label: String) { STOP_TASK("Stop task"), CLOSE("Close") }

/** The task stone in one state. A null [button] means that there is no task to stop or to close. */
data class TaskLook(
    val signal: Signal,
    val word: String,
    val line: String,
    val button: TaskButton?,
)

/** The first row that fits wins. [AgentUiState.voiceLost] also sets CONNECTING, so it comes before it. */
fun voiceLook(state: AgentUiState): VoiceLook {
    // A press always unmutes while the microphone is off, also while DroidDive speaks.
    val muted = state.micMuted
    val button = if (muted) "Unmute" else "Mute"
    val action = if (muted) VoiceAction.UNMUTE else VoiceAction.MUTE
    return when {
        state.phase == AgentPhase.IDLE ->
            VoiceLook(Signal.OFF, "Off", CANNOT_HEAR_OR_SEE, "Start", VoiceAction.START)
        state.phase == AgentPhase.ERROR ->
            // The bar shows a known error itself, and that may be something else, such as a bad key.
            VoiceLook(
                Signal.FAILED,
                "No voice",
                if (state.lastError.isNullOrBlank()) "Check the internet" else CANNOT_HEAR_OR_SEE,
                "Try again",
                VoiceAction.START,
            )
        state.voiceLost ->
            VoiceLook(Signal.RECONNECTING, "Reconnecting", "It can’t hear you yet", button, action)
        state.phase == AgentPhase.CONNECTING ->
            VoiceLook(Signal.CONNECTING, "Connecting", "Not listening yet", "Cancel", VoiceAction.CANCEL)
        state.phase == AgentPhase.SPEAKING ->
            if (muted) {
                VoiceLook(Signal.SPEAKING, "Speaking", CANNOT_HEAR, button, action)
            } else {
                VoiceLook(Signal.SPEAKING, "Speaking", "You can cut in", "Interrupt", VoiceAction.INTERRUPT)
            }
        state.phase == AgentPhase.THINKING ->
            VoiceLook(Signal.THINKING, "Thinking", "Working out an answer", button, action)
        muted ->
            VoiceLook(
                Signal.MUTED,
                "Mic off",
                if (state.taskModel) CANNOT_HEAR else "It still sees the screen",
                button,
                action,
            )
        else ->
            VoiceLook(Signal.LISTENING, "Listening", listeningLine(state), button, action)
    }
}

/** Only a request of the task can also be answered by voice. */
private fun listeningLine(state: AgentUiState): String =
    when (state.task?.takeIf { it.isActive() }?.pending?.kind) {
        RequestKind.CONFIRMATION -> "Or say “yes” or “no”"
        RequestKind.QUESTION -> "Or just say it"
        else -> "Say what you need"
    }

/**
 * What the task stone shows: the request that waits for the user, or else the task. A request of the voice model
 * keeps the button of the task that runs beside it. Null means no stone.
 */
fun taskLook(state: AgentUiState): TaskLook? {
    val task = state.task
    val direct = state.directRequest?.takeIf { task?.takeIf { it.isActive() }?.pending == null }
    return when {
        direct != null -> requestLook(direct.kind, if (task.isActive()) TaskButton.STOP_TASK else null, "DroidDive waits for you")
        else -> task?.let(::taskLook)
    }
}

fun taskLook(task: TaskState): TaskLook {
    // Every task that has not ended can be stopped. While one is stopping, this also drops a task that waits behind it.
    val button = if (task.isActive()) TaskButton.STOP_TASK else TaskButton.CLOSE
    val waiting = task.pending?.kind?.takeIf { task.isActive() }
    if (waiting != null) return requestLook(waiting, button)
    val said = realStatus(task)
    return when (task.phase) {
        TaskPhase.ACCEPTED -> TaskLook(Signal.STARTING, "Starting", said ?: "Getting the task ready", button)
        TaskPhase.RUNNING -> TaskLook(Signal.RUNNING, "Working", runningLine(task.step, said), button)
        TaskPhase.WAITING_CONFIRMATION -> requestLook(RequestKind.CONFIRMATION, button)
        TaskPhase.WAITING_INPUT -> requestLook(RequestKind.QUESTION, button)
        TaskPhase.PAUSED -> TaskLook(Signal.PAUSED, "Paused", said ?: "Voice was away too long", button)
        TaskPhase.STOPPING -> TaskLook(Signal.STOPPING, "Stopping", said ?: "No new taps", button)
        TaskPhase.STOPPED -> TaskLook(Signal.STOPPED, "Stopped", said ?: "It does nothing more", button)
        TaskPhase.FAILED -> TaskLook(Signal.TASK_FAILED, "Didn’t work", said ?: "The task is not finished", button)
        TaskPhase.COMPLETED ->
            when {
                task.mode == TaskMode.LOOK -> TaskLook(Signal.LOOKED, "Done", said ?: "It looked at the screen", button)
                task.verified -> TaskLook(Signal.DONE, "Done", said ?: "Checked on the screen", button)
                else -> TaskLook(Signal.UNVERIFIED, "Done, unchecked", said ?: "Please look for yourself", button)
            }
    }
}

/** The status of a waiting task still names its last step, so it is not shown here. */
private fun requestLook(kind: RequestKind, button: TaskButton?, line: String = "The task waits for you"): TaskLook {
    val (signal, word) =
        when (kind) {
            RequestKind.CONFIRMATION -> Signal.APPROVE to "Your OK?"
            RequestKind.QUESTION -> Signal.ASKING to "Question"
            RequestKind.DO_IT_YOURSELF -> Signal.YOURSELF to "Your turn"
        }
    return TaskLook(signal, word, line, button)
}

private fun runningLine(step: Int, said: String?): String =
    when {
        step <= 0 -> said ?: "Doing the next step"
        said == null -> "Step $step"
        else -> "Step $step: ${said.replaceFirstChar { it.lowercaseChar() }}"
    }

/** The status without the words that only repeat the state, or null if nothing is left. */
private fun realStatus(task: TaskState): String? {
    val repeated =
        when (task.phase) {
            TaskPhase.ACCEPTED -> "Starting"
            TaskPhase.PAUSED -> "Paused"
            TaskPhase.STOPPING -> "Stopping"
            TaskPhase.STOPPED -> "Stopped."
            else -> ""
        }
    val status = task.status.trim()
    val rest =
        when {
            status == repeated -> ""
            repeated.endsWith('.') -> status.removePrefix("$repeated ")
            else -> status
        }
    return rest.trim().takeIf { it.isNotEmpty() }
}

private const val CANNOT_HEAR = "It can’t hear you"
private const val CANNOT_HEAR_OR_SEE = "It can’t hear or see"
