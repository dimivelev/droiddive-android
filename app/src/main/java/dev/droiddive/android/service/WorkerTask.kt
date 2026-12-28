package dev.droiddive.android.service

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import dev.droiddive.android.agent.AgentToolExecutor
import dev.droiddive.android.capture.CapturePolicy
import dev.droiddive.android.capture.DeviceScreen
import dev.droiddive.android.capture.WorkerScreenReader
import dev.droiddive.android.control.ActionGate
import dev.droiddive.android.control.AgentAccessibilityService
import dev.droiddive.android.control.AndroidScreenController
import dev.droiddive.android.control.ForegroundResolver
import dev.droiddive.android.control.SafetyPolicy
import dev.droiddive.android.overlay.OverlayController
import dev.droiddive.android.runtime.AgentRuntime
import dev.droiddive.android.runtime.TranscriptRole
import dev.droiddive.android.runtime.isActive
import dev.droiddive.android.task.StartResult
import dev.droiddive.android.task.TaskControls
import dev.droiddive.android.task.TaskCoordinator
import dev.droiddive.android.task.TaskState
import dev.droiddive.android.voice.VoiceLink
import dev.droiddive.android.voice.VoiceTasks
import dev.droiddive.android.worker.model.WorkerReadiness
import dev.droiddive.android.worker.model.WorkerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Builds the worker for one session and shows its state. */
class WorkerTask(
    private val context: Context,
    private val overlay: OverlayController,
    private val worker: WorkerSettings,
    screen: DeviceScreen,
    /** Also tells the voice session when the screen changed; the gate does not. */
    val controller: AndroidScreenController,
    safety: SafetyPolicy,
    parentScope: CoroutineScope,
    /** Stops the voice model's running action. */
    yieldPhone: () -> Unit,
) : TaskTier {
    private val scope = CoroutineScope(SupervisorJob(parentScope.coroutineContext[Job]) + Dispatchers.Default)

    private val confirmations =
        DirectConfirmations(
            show = { request ->
                AgentRuntime.setDirectRequest(request)
                render()
            },
            canShow = { overlay.isHudVisible },
        )

    /** The voice model's phone tools go through this; the worker uses the same one. */
    val gate = ActionGate(controller, controller, safety, confirmations::ask, ::userText)

    /** Asks in a notification where the HUD with its card is hidden. */
    private val notice = ApprovalNotice(context, ::isPanelHidden)

    private val coordinator =
        TaskCoordinator(
            scope = scope,
            model = worker.model,
            // Reads past the gate, which refuses reads by the voice model during a task.
            screen = WorkerScreenReader(controller, screen.camera, ::isOwnAppInFront, { screen.protectedBy()?.let(::nameOfProtected) }) {
                controller.getUiTree(MAX_CONTROLS, interactiveOnly = false)
            },
            gate = gate,
            allowControlsOnly = worker.allowControlsOnly,
        )

    val host =
        TaskHost(
            controls = coordinator,
            scope = scope,
            startProblem = ::startProblem,
            onStarting = yieldPhone,
            stopReason = ::stopReason,
            say = { message ->
                AgentRuntime.addNote(message)
                render()
            },
        )

    /** What voice may do: the same as the app, with the same checks before the phone is used. */
    private val voiceControls =
        object : TaskControls by coordinator {
            override fun resume(taskId: String): Boolean = host.resumeTask(taskId).also { if (it) uncoverPhone() }
        }

    init {
        gate.cardRemovalMs = notice::removalMs
        scope.launch { notice.follow(AgentRuntime.state) }
        scope.launch {
            coordinator.state.collect { state ->
                AgentRuntime.setTask(state?.let { redacted(it) })
                render()
                if (!state.isActive()) overlay.makeHudRecordable()
            }
        }
    }

    /** An answer from the notification. A press that came too early, or for an old request, does nothing. */
    fun respondFromNotice(requestId: String, approved: Boolean) {
        if (!notice.accepts(requestId)) return
        notice.hide()
        // Otherwise an open notification shade would be in front of the app that the action is for.
        AgentAccessibilityService.instance()?.closeNotificationShade()
        respond(requestId, approved)
    }

    /** Resolves the open card, whichever model caused it. Ignores a request that is no longer open. */
    fun respond(requestId: String, approved: Boolean) {
        if (!confirmations.respond(requestId, approved)) host.respond(requestId, approved)
    }

    override suspend fun problem(): String? = startProblem()

    override fun connect(scope: CoroutineScope, link: VoiceLink): VoiceTasks =
        VoiceTasks(
            scope = scope,
            controls = voiceControls,
            start = { goal, mode ->
                host.startTask(goal, mode).also { if (it is StartResult.Accepted) uncoverPhone() }
            },
            phone = AgentToolExecutor(gate)::execute,
            link = link,
            redact = worker::redact,
            nowMs = SystemClock::elapsedRealtime,
            ended = coordinator.ended,
        )

    /** This app's own screen is hidden from the worker, which would wait behind it. */
    private fun uncoverPhone() {
        if (isOwnAppInFront()) AgentRuntime.setLeaveApp(true)
    }

    fun close() {
        host.close()
        scope.cancel()
        notice.hide()
        AgentRuntime.setDirectRequest(null)
    }

    private fun nameOfProtected(packageName: String): String =
        if (packageName == CapturePolicy.SYSTEM_UI) "The notification panel or lock screen" else controller.appName(packageName)

    private fun render() = overlay.render(AgentRuntime.state.value)

    private fun isOwnAppInFront(): Boolean =
        AgentAccessibilityService.instance()?.foregroundPackage == context.packageName

    /** Some screens, such as the contact editor of Android, hide the panels of all other apps. */
    private fun isPanelHidden(): Boolean {
        val service = AgentAccessibilityService.instance() ?: return false
        // On DroidDive's own page the bar stands aside by itself, before Android reports the new app in front.
        if (AgentRuntime.state.value.pageInFront) return false
        return !isOwnAppInFront() && !ForegroundResolver.ownPanelShown(service.windowEntries(), context.packageName)
    }

    private suspend fun startProblem(): String? =
        withContext(Dispatchers.IO) {
            when {
                // Without the HUD there is no Stop task button and no approval card.
                !overlay.isHudVisible -> "allow DroidDive to display over other apps"
                worker.readiness() != WorkerReadiness.READY ->
                    worker.readinessMessage() ?: "set up the task model in Settings"
                !worker.hasConsent() -> "agree to the task notice in the app"
                else -> null
            }
        }

    private fun stopReason(): String? {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return when {
            !AgentAccessibilityService.isConnected() -> "DroidDive's accessibility service is off"
            power?.isInteractive == false -> "the screen is off"
            keyguard?.isKeyguardLocked == true -> "the screen is locked"
            else -> null
        }
    }

    private suspend fun redacted(state: TaskState): TaskState =
        withContext(Dispatchers.IO) {
            state.copy(
                goal = worker.redact(state.goal),
                status = worker.redact(state.status),
                pending = state.pending?.let { it.copy(prompt = worker.redact(it.prompt)) },
            )
        }

    private fun userText(): String =
        AgentRuntime.state.value.transcripts
            .filter { it.role == TranscriptRole.USER }
            .joinToString("\n") { it.text }

    private companion object {
        /** The most the control list allows. Plain text is included, because results are checked against it. */
        const val MAX_CONTROLS = 80
    }
}
