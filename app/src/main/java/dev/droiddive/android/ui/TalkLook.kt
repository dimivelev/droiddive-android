package dev.droiddive.android.ui

import dev.droiddive.android.overlay.TaskCard
import dev.droiddive.android.overlay.voiceLook
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.runtime.TranscriptEntry
import dev.droiddive.android.runtime.TranscriptRole
import dev.droiddive.android.runtime.isActive
import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.TaskMode
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.Signal

/* What DroidDive's own page shows in each state, as plain values. TalkScreen.kt draws it. */

/** The whole page is the message, in the color of [signal]. */
data class TurnLook(
    val signal: Signal,
    val goal: String?,
    val title: String,
    val line: String,
    /** Says who wrote [title] when it is not the app, or null. */
    val source: String? = null,
    /** Label and value pairs that are read from the screen, as on the card of the floating bar. */
    val facts: List<Pair<String, String>> = emptyList(),
    /** Set when the user can type the answer here. */
    val question: PendingRequest? = null,
    val back: BackLook? = null,
    val canStop: Boolean = true,
)

/** The way back to the other app. [urgent] when the task cannot go on until the user leaves. */
data class BackLook(val label: String, val line: String = "", val urgent: Boolean = false, val continues: Boolean = false)

/** The task's own stone on the conversation page. */
data class SlipLook(val signal: Signal, val word: String, val line: String, val button: SlipButton?, val back: BackLook?)

enum class SlipButton { STOP_TASK, PUT_AWAY }

/** Why there is no session. */
data class FailLook(val signal: Signal, val title: String, val line: String, val fixInSettings: Boolean, val needsKey: Boolean = false)

/** Null when no task or request takes the whole page. */
fun turnLook(state: AgentUiState): TurnLook? {
    val task = state.task?.takeIf { it.isActive() }
    val request = task?.pending ?: state.directRequest
    if (request != null) return requestLook(request, task)
    return when (task?.phase) {
        TaskPhase.ACCEPTED ->
            TurnLook(Signal.STARTING, task.goal, "Starting the task", "DroidDive steps aside now, so it can see the app behind it.")
        TaskPhase.PAUSED ->
            TurnLook(
                Signal.PAUSED,
                task.goal,
                "The task is paused",
                "Voice was away too long, so DroidDive stopped tapping" + (if (task.step > 0) " after step ${task.step}." else "."),
                back = BackLook("Continue the task", "DroidDive steps aside", urgent = true, continues = true),
            )
        else -> null
    }
}

/** The words come from the card on the floating bar, so that both always say the same. */
private fun requestLook(request: PendingRequest, task: TaskState?): TurnLook {
    val card = TaskCard.of(request)
    val app = request.app?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_NAME_CHARS }
    val there = app ?: "the other app"
    val look =
        TurnLook(
            signal = Signal.ASKING,
            goal = task?.goal,
            title = card.title,
            line = "",
            source = card.source,
            facts = card.facts,
            canStop = task != null,
        )
    return when (request.kind) {
        RequestKind.QUESTION -> look.copy(question = request)
        RequestKind.CONFIRMATION ->
            look.copy(
                signal = Signal.APPROVE,
                line = "${card.explanation} Nothing has been done yet. Say yes or no on the floating bar, where you can see $there too.",
                back = BackLook("Decide in $there", card.silence),
            )
        RequestKind.DO_IT_YOURSELF ->
            look.copy(
                signal = Signal.YOURSELF,
                title = "Do this step yourself",
                line = "${card.explanation} That button is on the floating bar.",
                back = BackLook("Do it in $there", "You have about a minute"),
            )
    }
}

private const val MAX_NAME_CHARS = 24

/** The task on the conversation page, or null when there is none or when [turnLook] shows it. */
fun slipLook(task: TaskState?): SlipLook? {
    val said = task?.status?.trim().orEmpty()
    return when (task?.phase) {
        TaskPhase.RUNNING ->
            SlipLook(
                Signal.PAUSED,
                "Waiting for you to leave",
                "DroidDive can’t see the other app while this page covers it.",
                SlipButton.STOP_TASK,
                BackLook("Back to the task", "It goes on there", urgent = true),
            )
        // A task that waits behind this one can still be dropped.
        TaskPhase.STOPPING -> SlipLook(Signal.STOPPING, "Stopping", "The last tap has to finish first.", SlipButton.STOP_TASK, null)
        TaskPhase.STOPPED ->
            SlipLook(Signal.STOPPED, "Stopped", said.removePrefix("Stopped.").trim().ifEmpty { "It does nothing more." }, SlipButton.PUT_AWAY, BackLook("Check the other app"))
        TaskPhase.FAILED ->
            SlipLook(Signal.TASK_FAILED, "Didn’t work", sentences(said, "Some of it may be done."), SlipButton.PUT_AWAY, BackLook("See what it did"))
        TaskPhase.COMPLETED ->
            when {
                task.mode == TaskMode.LOOK ->
                    SlipLook(Signal.LOOKED, "Done", sentences(said, "DroidDive only looked. It tapped nothing."), SlipButton.PUT_AWAY, null)
                task.verified ->
                    SlipLook(Signal.DONE, "Done", said.ifEmpty { "Checked on the screen." }, SlipButton.PUT_AWAY, BackLook("See it there"))
                else ->
                    SlipLook(
                        Signal.UNVERIFIED,
                        "Done, unchecked",
                        sentences(said, "DroidDive found no proof of it on the screen."),
                        SlipButton.PUT_AWAY,
                        BackLook("Check it yourself", urgent = true),
                    )
            }
        else -> null
    }
}

private fun sentences(first: String, second: String): String =
    when {
        first.isEmpty() -> second
        first.last() in ".!?…" -> "$first $second"
        else -> "$first. $second"
    }

/** The second line of the voice stone. In the app it also says who gets the screen. */
fun voiceLine(state: AgentUiState): String {
    val tool = state.activeTool
    return when {
        tool != null && !state.voiceLost -> "Using ${tool.replace('_', ' ')}"
        state.phase == AgentPhase.LIVE && !state.micMuted && !state.voiceLost ->
            if (state.taskModel) "Gemini hears you" else "Gemini hears you and sees your screen"
        else -> voiceLook(state).line
    }
}

/** [message] is one of the app's own texts or, after a colon, the reason that Gemini gave. */
fun failLook(message: String?): FailLook {
    val text = message?.trim().orEmpty()
    fun has(vararg words: String) = words.any { text.contains(it, ignoreCase = true) }
    return when {
        has("quiet spell") -> FailLook(Signal.OFF, "Closed after a quiet spell", "Nobody spoke for a while, so Gemini closed the line. Nothing is broken.", false)
        has("API key isn't working") -> FailLook(Signal.FAILED, "Your key does not work", "DroidDive uses that key to reach Gemini. Put in a new key, then start again.", true, needsKey = true)
        has("Add your Gemini API key") -> FailLook(Signal.FAILED, "There is no key yet", "DroidDive needs your Gemini key to talk.", true, needsKey = true)
        has("Connection lost") -> FailLook(Signal.FAILED, "The connection was lost", "Check that your phone is online, then start again.", false)
        has("Gemini is busy") -> FailLook(Signal.FAILED, "Gemini is busy", "This is on Google’s side, not your phone. Wait a moment, then start again.", false)
        has("Microphone could not start") ->
            FailLook(Signal.FAILED, "The microphone did not start", "Another app may be using it, or DroidDive is not allowed to. Nothing was heard.", false)
        // The app's own words say what is known, so nothing is added.
        else -> FailLook(Signal.FAILED, "The session stopped", text.ifEmpty { "Start again when you are ready." }, has("settings and API key"))
    }
}

/** True if [entry] is being spoken right now, so it stands on a color. */
fun isSpokenNow(state: AgentUiState, entry: TranscriptEntry): Boolean =
    state.phase == AgentPhase.SPEAKING && !state.voiceLost && entry.role == TranscriptRole.AGENT && entry.id == state.transcripts.lastOrNull()?.id

fun composerLabel(state: AgentUiState): String =
    when {
        state.voiceLost -> "Can’t send yet. Your words stay here."
        state.task.isActive() -> "Or type to DroidDive"
        else -> "Or type a question, or something to do"
    }

fun timeLeft(answerByMs: Long?, nowMs: Long): String {
    val seconds = answerByMs?.let { (it - nowMs + 999) / 1000 } ?: return "You have about a minute."
    return when {
        seconds > 50 -> "You have about a minute."
        seconds <= 10 -> "Less than 10 seconds left."
        else -> "About ${(seconds + 9) / 10 * 10} seconds left."
    }
}

/** The color of the page. */
fun pageGround(state: AgentUiState): Ground {
    val active = state.phase.isSessionActive()
    return when {
        state.phase == AgentPhase.ERROR || (!active && state.lastError != null) -> failLook(state.lastError).signal.ground
        !active -> if (state.transcripts.isEmpty() && state.task == null) Ground.BLUE else Ground.WHITE
        else -> turnLook(state)?.signal?.ground ?: Ground.WHITE
    }
}
