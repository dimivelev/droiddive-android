package dev.droiddive.android.look

import dev.droiddive.android.overlay.InkShape
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentUiState
import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.RequestedAction
import dev.droiddive.android.task.TaskMode
import dev.droiddive.android.task.TaskPhase
import dev.droiddive.android.task.TaskState

/** The clock of [PendingRequest.answerByMs]. */
internal fun requestClockMs(): Long = System.nanoTime() / 1_000_000

/** Something the bar can show, with made-up data. */
internal class LookScene(
    val name: String,
    /** Drawn over the app below, after the bar shows its state. */
    val ink: List<InkShape> = emptyList(),
    val does: Does = Does.NOTHING,
    /** Made anew each time, because a deadline counts from now. */
    val state: () -> AgentUiState,
) {
    /** What a person does to the bar in this scene. */
    enum class Does { NOTHING, OPEN_MENU, FOLD, MOVE }
}

/** Where things are in [LookPage], in thousandths of the screen. */
internal object LookTargets {
    val row = InkShape.Box(40f, 300f, 920f, 80f)
    val rowWithLabel = row.copy(label = "Tap here")
    val switch = InkShape.Circle(880f, 340f, 90f)
    val switchWithLabel = switch.copy(label = "Tap here")
    val arrow = InkShape.Arrow(500f, 560f, 800f, 375f)
    val arrowWithLabel = arrow.copy(label = "This one")
    val label = InkShape.TextLabel(300f, 400f, "Tap here")
    val longLabel = InkShape.TextLabel(700f, 400f, "Hold this row until a menu opens, then choose Pin")
    val tap = InkShape.Ripple(300f, 340f)
    val longPress = InkShape.Ripple(300f, 340f, longPress = true)
}

internal object LookScenes {
    private const val MESSAGE = "I’m running 10 minutes late, sorry!"
    private const val GOAL = "Tell Maria I’m running 10 minutes late"

    private val voice = AgentUiState(phase = AgentPhase.LIVE, screenSharing = true)
    private val speaking = voice.copy(phase = AgentPhase.SPEAKING)
    private val withTasks = voice.copy(taskModel = true)

    private fun task(
        phase: TaskPhase,
        status: String = "",
        step: Int = 0,
        verified: Boolean = false,
        mode: TaskMode = TaskMode.ACT,
        pending: PendingRequest? = null,
    ) = TaskState("look", 1, GOAL, phase, step, status, pending, verified, mode)

    private fun scene(name: String, ink: List<InkShape> = emptyList(), does: LookScene.Does = LookScene.Does.NOTHING, state: () -> AgentUiState) =
        LookScene(name, ink, does, state)

    private fun taskScene(name: String, does: LookScene.Does = LookScene.Does.NOTHING, task: () -> TaskState) =
        scene(name, does = does) { withTasks.copy(task = task()) }

    /** [seconds] is null while voice still reads the card aloud, so the time has not started. */
    private fun sending(seconds: Int?, text: String = MESSAGE) =
        PendingRequest(
            id = "send-$seconds-${text.length}",
            kind = RequestKind.CONFIRMATION,
            prompt = "This may send something.",
            app = "Messages",
            target = "Send",
            text = text,
            action = RequestedAction.TAP,
            answerByMs = deadline(seconds),
        )

    private fun deadline(seconds: Int?): Long? = seconds?.let { requestClockMs() + it * 1000L }

    private fun waiting(request: PendingRequest) =
        task(
            if (request.kind == RequestKind.CONFIRMATION) TaskPhase.WAITING_CONFIRMATION else TaskPhase.WAITING_INPUT,
            status = "Tapping",
            step = 3,
            pending = request,
        )

    val start = scene("start") { voice }

    val voiceStates =
        listOf(
            scene("voice-off") { AgentUiState() },
            scene("voice-connecting") { voice.copy(phase = AgentPhase.CONNECTING) },
            scene("voice-listening") { voice },
            scene("voice-thinking") { voice.copy(phase = AgentPhase.THINKING) },
            scene("voice-speaking") { speaking.copy(captions = "I can’t press things in Settings, so I’ll show you. Tap Text size, inside the yellow box.") },
            scene("voice-speaking-long") {
                speaking.copy(
                    captions =
                        "There are three ways to do this. The first one is in Settings, under Display, where you can make all " +
                            "the letters bigger. The second is in the app itself, in its own menu at the top right. The third " +
                            "is to pinch the page with two fingers, which works in most apps but not in all of them. Which one " +
                            "would you like me to show you first?",
                )
            },
            scene("voice-speaking-muted") { speaking.copy(micMuted = true, captions = "Your message is ready.") },
            scene("voice-reconnecting") { voice.copy(phase = AgentPhase.CONNECTING, voiceLost = true) },
            scene("voice-no-voice") { AgentUiState(phase = AgentPhase.ERROR) },
            scene("voice-no-voice-reason") {
                AgentUiState(phase = AgentPhase.ERROR, lastError = "Google did not accept the API key. Check it in Settings.")
            },
            scene("voice-mic-off") { voice.copy(micMuted = true) },
            scene("voice-mic-off-task-model") { withTasks.copy(micMuted = true) },
        )

    val barStates =
        listOf(
            scene("bar-menu", does = LookScene.Does.OPEN_MENU) { voice },
            scene("bar-moved", does = LookScene.Does.MOVE) { voice },
            scene("bar-folded", does = LookScene.Does.FOLD) { voice },
            scene("bar-folded-mic-off", does = LookScene.Does.FOLD) { voice.copy(micMuted = true) },
            taskScene("bar-folded-task", LookScene.Does.FOLD) { task(TaskPhase.RUNNING, "Writing the message", 4) },
            taskScene("bar-menu-task", LookScene.Does.OPEN_MENU) { task(TaskPhase.RUNNING, "Writing the message", 4) },
        )

    val taskStates =
        listOf(
            taskScene("task-starting") { task(TaskPhase.ACCEPTED, "Starting") },
            taskScene("task-working") { task(TaskPhase.RUNNING, "Writing the message", 4) },
            taskScene("task-paused") { task(TaskPhase.PAUSED, "Paused", 4) },
            taskScene("task-stopping") { task(TaskPhase.STOPPING, "Stopping", 4) },
            taskScene("task-stopped") { task(TaskPhase.STOPPED, "Stopped.", 4) },
            taskScene("task-stopped-unsure") {
                task(TaskPhase.STOPPED, "Stopped. The last action may still have gone through, so please check the screen.", 4)
            },
            taskScene("task-failed") { task(TaskPhase.FAILED, "Send did not respond.", 5) },
            taskScene("task-done") { task(TaskPhase.COMPLETED, "The message is in the chat.", 5, verified = true) },
            taskScene("task-unchecked") { task(TaskPhase.COMPLETED, "", 5) },
            taskScene("task-looked") { task(TaskPhase.COMPLETED, "The bus leaves at 18:40.", 1, mode = TaskMode.LOOK) },
            scene("task-working-speaking") {
                speaking.copy(taskModel = true, captions = "I am writing it now.", task = task(TaskPhase.RUNNING, "Writing the message", 4))
            },
            scene("task-working-voice-lost") {
                withTasks.copy(phase = AgentPhase.CONNECTING, voiceLost = true, task = task(TaskPhase.RUNNING, "Writing the message", 4))
            },
        )

    val cards =
        listOf(
            taskScene("card-approve") { waiting(sending(48)) },
            taskScene("card-approve-not-started") { waiting(sending(null)) },
            taskScene("card-approve-last-seconds") { waiting(sending(7)) },
            // ActionGate cuts texts at 500 characters and ends them with an ellipsis.
            taskScene("card-approve-long-text") { waiting(sending(48, "$MESSAGE ".repeat(20).take(499) + "…")) },
            taskScene("card-approve-no-label") {
                waiting(sending(48).copy(id = "unnamed", target = PendingRequest.NO_LABEL, text = null))
            },
            taskScene("card-approve-long-label") {
                waiting(sending(48).copy(id = "long", prompt = "This may cost money.", target = "Confirm the order and pay 24.90 € now", app = "Reef Shop", text = null))
            },
            taskScene("card-approve-link") {
                waiting(
                    sending(48).copy(
                        id = "link",
                        prompt = "This opens a web address that you did not mention.",
                        app = null,
                        target = "https://example.com/timetable/line-94?day=monday&stop=2210",
                        text = null,
                        action = RequestedAction.OPEN_LINK,
                    ),
                )
            },
            taskScene("card-approve-unknown") {
                waiting(PendingRequest("unknown", RequestKind.CONFIRMATION, "This may change an account.", answerByMs = deadline(48)))
            },
            taskScene("card-question") {
                waiting(PendingRequest("ask", RequestKind.QUESTION, "There are two people called Maria. Which one?", answerByMs = deadline(48)))
            },
            taskScene("card-question-not-started") {
                waiting(PendingRequest("ask-later", RequestKind.QUESTION, "There are two people called Maria. Which one?"))
            },
            taskScene("card-yourself") {
                waiting(
                    PendingRequest(
                        "you",
                        RequestKind.DO_IT_YOURSELF,
                        "This step needs a password or code. Please do it yourself, then tap “I did it”.",
                        app = "Reef Shop",
                        answerByMs = deadline(48),
                    ),
                )
            },
            scene("card-direct") { voice.copy(directRequest = sending(48)) },
            scene("card-direct-with-task") {
                withTasks.copy(task = task(TaskPhase.RUNNING, "Writing the message", 4), directRequest = sending(48))
            },
            scene("card-approve-speaking") {
                speaking.copy(taskModel = true, captions = "May I send this message to Maria?", task = waiting(sending(null)))
            },
        )

    val drawings =
        listOf(
            scene("ink-box", listOf(LookTargets.row)) { voice },
            scene("ink-box-label", listOf(LookTargets.rowWithLabel)) { voice },
            scene("ink-circle", listOf(LookTargets.switch)) { voice },
            scene("ink-circle-label", listOf(LookTargets.switchWithLabel)) { voice },
            scene("ink-arrow", listOf(LookTargets.arrow)) { voice },
            scene("ink-arrow-label", listOf(LookTargets.arrowWithLabel)) { voice },
            scene("ink-label", listOf(LookTargets.label)) { voice },
            scene("ink-label-long", listOf(LookTargets.longLabel)) { voice },
            scene("ink-tap", listOf(LookTargets.tap)) { voice },
            scene("ink-long-press", listOf(LookTargets.longPress)) { voice },
        )

    val all = voiceStates + barStates + taskStates + cards + drawings

    fun named(name: String): LookScene = all.first { it.name == name }
}
