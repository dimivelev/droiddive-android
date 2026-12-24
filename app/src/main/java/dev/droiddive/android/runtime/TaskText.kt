package dev.droiddive.android.runtime

import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState

internal fun TaskState?.isActive(): Boolean = this != null && !phase.isTerminal

/** A short line without anything read from the screen, for the HUD and the notification. */
internal fun TaskState.headline(): String =
    when (phase) {
        TaskPhase.ACCEPTED -> "Task starting"
        TaskPhase.RUNNING -> if (step > 0) "Task running · step $step" else "Task running"
        TaskPhase.WAITING_INPUT -> "Task needs you"
        TaskPhase.WAITING_CONFIRMATION -> "Task needs your approval"
        TaskPhase.PAUSED -> "Task paused"
        TaskPhase.STOPPING -> "Stopping task…"
        TaskPhase.STOPPED -> "Task stopped"
        TaskPhase.COMPLETED -> if (verified) "Task done" else "Task done, not verified"
        TaskPhase.FAILED -> "Task failed"
    }

/** True while the app shows, or may soon show, what was said, or a task. */
internal fun AgentUiState.hasConversation(): Boolean =
    phase != AgentPhase.IDLE || transcripts.isNotEmpty() || task != null
