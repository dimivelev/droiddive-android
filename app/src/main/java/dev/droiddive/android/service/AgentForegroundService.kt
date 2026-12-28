package dev.droiddive.android.service

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.droiddive.android.MainActivity
import dev.droiddive.android.capture.DeviceScreen
import dev.droiddive.android.control.AndroidScreenController
import dev.droiddive.android.control.AnnotationSink
import dev.droiddive.android.control.SafetyPolicy
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.SettingsStore
import dev.droiddive.android.overlay.CardAction
import dev.droiddive.android.overlay.InkShape
import dev.droiddive.android.overlay.OverlayController
import dev.droiddive.android.protocol.LiveClient
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentRuntime
import dev.droiddive.android.runtime.AgentUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * W20: foreground service that owns a live DroidDive session.
 *
 * Lifecycle:
 * - `ACTION_START`: enters the foreground immediately with a CONNECTING notification
 *   (`mediaProjection|microphone` on API 29+; ordered before any MediaProjection use on
 *   API 34+), tears down any previous session, validates the consent extras and stored API
 *   key, creates the overlay/screen controller/AgentSession, observes [AgentRuntime.state]
 *   for notification updates, then calls `AgentSession.start(resultCode, data)`.
 * - `ACTION_STOP` / `ACTION_TOGGLE_MUTE` / `ACTION_SEND_TEXT`: forwarded to the active
 *   session. Null/unknown actions on an idle service call `stopSelf()` so no stray started
 *   service lingers.
 * - Session end: tears down the overlay, removes the foreground notification and stops the
 *   service. `onEnded` callbacks carry a session generation so a late callback from a torn
 *   down session can never stop a newer session.
 * - `START_NOT_STICKY`: never auto-restart, because the MediaProjection consent token is
 *   single-use and the user must consent again.
 *
 * Decisions / assumptions:
 * - AgentSession is constructed with the W14 contract:
 *   `AgentSession(context, screenController, overlay, settings, apiKey, scope, onEnded)`
 *   and exposes `start(resultCode, data)`, `stop()`, `toggleMute()`, `sendText(text)`.
 * - OverlayController follows the W09 contract
 *   `OverlayController(context, callbacks)` with nested `OverlayController.Callbacks`
 *   (`onToggleMute`, `onStop`, `onOpenApp`).
 * - [WorkerTask] owns the action gate, which both the voice session and the worker act through.
 * - The service never renders the overlay from state; AgentSession/OverlayController own
 *   rendering. The service only updates the notification.
 * - Error text is redacted through [NotificationHelper.sanitizeNotificationText]; API keys
 *   are never logged or placed in notifications.
 */
class AgentForegroundService : Service() {

    private lateinit var notificationHelper: NotificationHelper
    private var overlayController: OverlayController? = null
    private var agentSession: AgentSession? = null
    private var workerTask: WorkerTask? = null
    private val sessionScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateCollectorJob: Job? = null
    private val mainHandler: Handler = Handler(Looper.getMainLooper())
    private var isForegroundStarted: Boolean = false
    private var destroyed: Boolean = false
    private var sessionGeneration: Int = 0
    private val endHandled: AtomicBoolean = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        notificationHelper = NotificationHelper(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (destroyed) return START_NOT_STICKY
        when (intent?.action) {
            ACTION_START -> {
                if (intent != null) handleStart(intent)
            }

            ACTION_STOP -> stopSessionFromUser()

            ACTION_TOGGLE_MUTE -> {
                if (agentSession == null) {
                    stopSelfSafely()
                } else {
                    toggleSessionMute()
                }
            }

            ACTION_SEND_TEXT -> {
                val session = agentSession
                val text = intent?.getStringExtra(EXTRA_TEXT)
                if (session == null) {
                    stopSelfSafely()
                } else if (!text.isNullOrBlank()) {
                    try {
                        session.sendText(text)
                    } catch (_: RuntimeException) {
                        // Ignore: sendText must never crash the service.
                    }
                }
            }

            ACTION_START_TASK, ACTION_STOP_TASK, ACTION_CONTINUE_TASK, ACTION_ANSWER_TASK -> {
                val host = workerTask?.host
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
                when {
                    host == null -> if (agentSession == null) stopSelfSafely()
                    intent.action == ACTION_START_TASK -> host.start(text)
                    intent.action == ACTION_STOP_TASK -> host.stopTask()
                    intent.action == ACTION_CONTINUE_TASK -> host.continueTask()
                    else -> host.answer(intent.getStringExtra(EXTRA_REQUEST_ID).orEmpty(), text)
                }
            }

            ACTION_RESPOND ->
                when (val task = workerTask) {
                    null -> if (agentSession == null) stopSelfSafely()
                    else ->
                        task.respondFromNotice(
                            intent.getStringExtra(EXTRA_REQUEST_ID).orEmpty(),
                            intent.getBooleanExtra(EXTRA_APPROVED, false),
                        )
                }

            else -> if (agentSession == null) stopSelfSafely()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * If the user swipes the app out of Recents while live, end the session instead of leaving a
     * hot mic / screen capture running in the background. The overlay and notification both stay
     * available until the session's normal teardown completes.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (agentSession != null) {
            stopSessionFromUser()
        } else if (!isForegroundStarted) {
            stopSelfSafely()
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun handleStart(intent: Intent) {
        if (destroyed) return
        if (!ensureForeground()) {
            stopSelfSafely()
            return
        }

        // Tear down any active session/overlay cleanly before validating and starting a new one.
        teardownExistingSession()
        val generation = ++sessionGeneration
        endHandled.set(false)

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val resultData = extractResultData(intent)
        if (resultCode == 0 || resultData == null) {
            failStart(ERROR_NO_CONSENT)
            return
        }

        val settingsStore = SettingsStore(this)
        val apiKey =
            try {
                settingsStore.getApiKey()
            } catch (_: RuntimeException) {
                null
            }
        if (apiKey.isNullOrBlank()) {
            failStart(ERROR_NO_API_KEY)
            return
        }
        val settings =
            try {
                settingsStore.load()
            } catch (_: RuntimeException) {
                AppSettings()
            }

        val overlay =
            try {
                OverlayController(
                    this,
                    object : OverlayController.Callbacks {
                        override fun onToggleMute() {
                            toggleSessionMute()
                        }

                        override fun onStop() {
                            stopSessionFromUser()
                        }

                        override fun onOpenApp() {
                            openMainActivity()
                        }

                        override fun onStopTask() {
                            workerTask?.host?.stopTask()
                        }

                        override fun onContinueTask() {
                            workerTask?.host?.continueTask()
                        }

                        override fun onCardAction(requestId: String, action: CardAction) {
                            when (action) {
                                CardAction.OPEN_APP -> openMainActivity()
                                CardAction.APPROVE, CardAction.DONE -> workerTask?.respond(requestId, true)
                                CardAction.REJECT -> workerTask?.respond(requestId, false)
                            }
                        }
                    },
                ).also { controller ->
                    overlayController = controller
                    controller.showHud()
                    controller.showInk()
                }
            } catch (_: SecurityException) {
                failStart(ERROR_SETUP_FAILED)
                return
            } catch (_: RuntimeException) {
                failStart(ERROR_SETUP_FAILED)
                return
            }

        // Adapter keeps the service decoupled from whether OverlayController declares
        // AnnotationSink itself (W09 contract marks it optional); addInk/clearInk are identical.
        val annotationSink =
            object : AnnotationSink {
                override fun addInk(shape: InkShape) {
                    overlay.addInk(shape)
                }

                override fun clearInk() {
                    overlay.clearInk()
                }
            }

        val safety = SafetyPolicy(settings.strictSafety, settings.askFirst)
        val worker = settingsStore.worker
        val screen: DeviceScreen
        val task: WorkerTask
        try {
            val controller = AndroidScreenController(this, annotations = annotationSink, safety = safety)
            screen = DeviceScreen(this, overlay, settings, safety, changes = controller)
            task =
                WorkerTask(
                    context = this,
                    overlay = overlay,
                    worker = worker,
                    screen = screen,
                    controller = controller,
                    safety = safety,
                    parentScope = sessionScope,
                    yieldPhone = { agentSession?.yieldPhone() },
                )
            workerTask = task
        } catch (_: RuntimeException) {
            failStart(ERROR_SETUP_FAILED)
            return
        }

        try {
            val session =
                AgentSession(
                    context = this,
                    screenController = task.gate,
                    changes = task.controller,
                    overlay = overlay,
                    screen = screen,
                    task = task.host,
                    taskTier = task,
                    redact = worker::redact,
                    settings = settings,
                    apiKey = apiKey,
                    scope = sessionScope,
                    onEnded = { error ->
                        mainHandler.post {
                            if (!destroyed) onSessionEnded(generation, error)
                        }
                    },
                    clientFactory = clientFactoryForTest?.let { create -> { listener -> create(apiKey, listener) } },
                )
            agentSession = session

            // Keep AgentRuntime aligned with the CONNECTING foreground notification, then start
            // observing state for notification updates before the session begins emitting.
            AgentRuntime.beginSession()
            stateCollectorJob?.cancel()
            stateCollectorJob =
                sessionScope.launch {
                    launch {
                        // The page of the app takes the place of the bar, whatever else happens.
                        AgentRuntime.state.map { it.pageInFront }.distinctUntilChanged().collect {
                            if (!destroyed) overlay.setHudStandsAside(it)
                        }
                    }
                    AgentRuntime.state.collect { state ->
                        if (!destroyed) notificationHelper.update(state)
                    }
                }

            session.start(resultCode, resultData)
        } catch (_: SecurityException) {
            failStart(ERROR_SETUP_FAILED)
        } catch (_: IllegalStateException) {
            failStart(ERROR_GENERIC_START)
        } catch (_: RuntimeException) {
            failStart(ERROR_GENERIC_START)
        }
    }

    /** Enters the foreground ASAP (or refreshes the notification if already foreground). */
    private fun ensureForeground(): Boolean {
        notificationHelper.ensureChannel()
        val initialState = AgentUiState(phase = AgentPhase.CONNECTING)
        if (isForegroundStarted) {
            notificationHelper.update(initialState)
            return true
        }

        val notification: Notification =
            try {
                notificationHelper.build(initialState)
            } catch (_: RuntimeException) {
                AgentRuntime.setError(ERROR_GENERIC_START)
                return false
            }

        return try {
            ServiceCompat.startForeground(
                this,
                NotificationHelper.NOTIFICATION_ID,
                notification,
                foregroundServiceTypes(),
            )
            isForegroundStarted = true
            true
        } catch (_: SecurityException) {
            // e.g. API 34+ microphone type without RECORD_AUDIO, or projection type without a
            // valid consent token.
            AgentRuntime.setError(ERROR_FOREGROUND_START)
            false
        } catch (_: IllegalStateException) {
            AgentRuntime.setError(ERROR_FOREGROUND_START)
            false
        } catch (_: RuntimeException) {
            AgentRuntime.setError(ERROR_GENERIC_START)
            false
        }
    }

    private fun foregroundServiceTypes(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }

    private fun extractResultData(intent: Intent): Intent? =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_RESULT_DATA)
            }
        } catch (_: RuntimeException) {
            null
        }

    /** Tears down any active session/overlay without ending the whole service. */
    private fun teardownExistingSession() {
        stateCollectorJob?.cancel()
        stateCollectorJob = null
        val session = agentSession
        agentSession = null
        closeWorkerTask()
        if (session != null) {
            try {
                session.stop()
            } catch (_: RuntimeException) {
                // Best-effort teardown.
            }
        }
        try {
            overlayController?.destroy()
        } catch (_: RuntimeException) {
            // Best-effort teardown.
        }
        overlayController = null
    }

    private fun stopSessionFromUser() {
        val session = agentSession
        if (session == null) {
            onSessionEnded(sessionGeneration, null)
            return
        }
        val generation = sessionGeneration
        try {
            session.stop()
        } catch (_: RuntimeException) {
            onSessionEnded(generation, null)
            return
        }
        // Safety net: if AgentSession.stop() never reports onEnded, shut down anyway.
        mainHandler.postDelayed(
            {
                if (
                    !destroyed &&
                    generation == sessionGeneration &&
                    agentSession === session &&
                    !endHandled.get()
                ) {
                    try {
                        session.stop()
                    } catch (_: RuntimeException) {
                        // Best-effort teardown.
                    }
                    onSessionEnded(generation, null)
                }
            },
            STOP_FALLBACK_DELAY_MS,
        )
    }

    private fun toggleSessionMute() {
        val session = agentSession ?: return
        try {
            session.toggleMute()
        } catch (_: RuntimeException) {
            return
        }
        notificationHelper.update(AgentRuntime.state.value)
    }

    private fun onSessionEnded(generation: Int, error: String?) {
        if (destroyed) return
        if (generation != sessionGeneration) return
        if (!endHandled.compareAndSet(false, true)) return

        stateCollectorJob?.cancel()
        stateCollectorJob = null
        agentSession = null
        closeWorkerTask()
        try {
            overlayController?.destroy()
        } catch (_: RuntimeException) {
            // Best-effort teardown.
        }
        overlayController = null

        if (!error.isNullOrBlank()) {
            val current = AgentRuntime.state.value
            if (current.phase != AgentPhase.ERROR || current.lastError.isNullOrBlank()) {
                val message =
                    NotificationHelper.sanitizeNotificationText(error, MAX_ERROR_CHARS)
                        .ifEmpty { "The live session ended unexpectedly." }
                AgentRuntime.endSession(message)
            }
        }

        stopSelfSafely()
    }

    /** Handles a failed startup after the foreground notification may already be showing. */
    private fun failStart(message: String) {
        endHandled.set(true)
        stateCollectorJob?.cancel()
        stateCollectorJob = null
        val session = agentSession
        agentSession = null
        closeWorkerTask()
        if (session != null) {
            try {
                session.stop()
            } catch (_: RuntimeException) {
                // Best-effort teardown.
            }
        }
        try {
            overlayController?.destroy()
        } catch (_: RuntimeException) {
            // Best-effort teardown.
        }
        overlayController = null
        // End the runtime session with the startup error after teardown so a prior state
        // (screenSharing, captions, active tool) or session.stop()'s IDLE cannot mask the error.
        val safeMessage = NotificationHelper.sanitizeNotificationText(message, MAX_ERROR_CHARS)
            .ifEmpty { "The live session could not start." }
        AgentRuntime.endSession(safeMessage)
        stopSelfSafely()
    }

    private fun closeWorkerTask() {
        try {
            workerTask?.close()
        } catch (_: RuntimeException) {
            // Best-effort teardown.
        }
        workerTask = null
    }

    private fun stopSelfSafely() {
        try {
            if (isForegroundStarted) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
        } catch (_: RuntimeException) {
            // Best-effort.
        } finally {
            isForegroundStarted = false
        }
        stopSelf()
    }

    private fun openMainActivity() {
        try {
            val intent =
                Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    )
                }
            startActivity(intent)
        } catch (_: RuntimeException) {
            // Background activity starts can be blocked; the notification tap still works.
        }
    }

    override fun onDestroy() {
        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        stateCollectorJob?.cancel()
        stateCollectorJob = null
        val session = agentSession
        agentSession = null
        closeWorkerTask()
        if (session != null) {
            try {
                session.stop()
            } catch (_: RuntimeException) {
                // Best-effort teardown.
            }
        }
        try {
            overlayController?.destroy()
        } catch (_: RuntimeException) {
            // Best-effort teardown.
        }
        overlayController = null
        try {
            if (isForegroundStarted) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
        } catch (_: RuntimeException) {
            // Best-effort.
        } finally {
            isForegroundStarted = false
        }
        sessionScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "dev.droiddive.android.action.START"
        const val ACTION_STOP = "dev.droiddive.android.action.STOP"
        const val ACTION_TOGGLE_MUTE = "dev.droiddive.android.action.TOGGLE_MUTE"
        const val ACTION_SEND_TEXT = "dev.droiddive.android.action.SEND_TEXT"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val ACTION_START_TASK = "dev.droiddive.android.action.START_TASK"
        const val ACTION_STOP_TASK = "dev.droiddive.android.action.STOP_TASK"
        const val ACTION_CONTINUE_TASK = "dev.droiddive.android.action.CONTINUE_TASK"
        const val ACTION_ANSWER_TASK = "dev.droiddive.android.action.ANSWER_TASK"
        const val ACTION_RESPOND = "dev.droiddive.android.action.RESPOND"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_APPROVED = "extra_approved"
        const val EXTRA_REQUEST_ID = "extra_request_id"

        /** Lets the emulator tests replace Gemini with a local server. Always null in the app. */
        @VisibleForTesting
        internal var clientFactoryForTest: ((apiKey: String, LiveClient.Listener) -> LiveClient)? = null

        private const val STOP_FALLBACK_DELAY_MS = 2_000L
        private const val MAX_ERROR_CHARS = 200

        private const val ERROR_FOREGROUND_START =
            "Could not start live session. Check microphone and notification permissions, then try again."
        private const val ERROR_SETUP_FAILED =
            "Could not start live session. Check screen capture, microphone, and overlay permissions, then try again."
        private const val ERROR_NO_CONSENT = "Screen capture permission was not granted."
        private const val ERROR_NO_API_KEY = "Add your Gemini API key in Settings first."
        private const val ERROR_GENERIC_START = "Could not start live session. Please try again."
        private const val ERROR_START_BACKGROUND =
            "Could not start live session. Open DroidDive and tap Start talking again."

        /** Starts a live session from a foreground Activity after MediaProjection consent. */
        fun start(context: Context, resultCode: Int, data: Intent) {
            val appContext = context.applicationContext ?: context
            val intent =
                Intent(appContext, AgentForegroundService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_RESULT_CODE, resultCode)
                    .putExtra(EXTRA_RESULT_DATA, data)
            try {
                ContextCompat.startForegroundService(appContext, intent)
            } catch (_: IllegalStateException) {
                // e.g. ForegroundServiceStartNotAllowedException from the background.
                AgentRuntime.setError(ERROR_START_BACKGROUND)
            } catch (_: SecurityException) {
                AgentRuntime.setError(ERROR_FOREGROUND_START)
            }
        }

        /** Requests the active session to stop and the service to shut down. */
        fun stop(context: Context) {
            val appContext = context.applicationContext ?: context
            startServiceSafely(
                appContext,
                Intent(appContext, AgentForegroundService::class.java).setAction(ACTION_STOP),
            )
        }

        /** Toggles microphone mute on the active session (no-op if no session is running). */
        fun toggleMute(context: Context) {
            val appContext = context.applicationContext ?: context
            startServiceSafely(
                appContext,
                Intent(appContext, AgentForegroundService::class.java).setAction(ACTION_TOGGLE_MUTE),
            )
        }

        /** Sends a typed user message to the active session (no-op if blank or idle). */
        fun sendText(context: Context, text: String) {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return
            val appContext = context.applicationContext ?: context
            val intent =
                Intent(appContext, AgentForegroundService::class.java)
                    .setAction(ACTION_SEND_TEXT)
                    .putExtra(EXTRA_TEXT, trimmed)
            startServiceSafely(appContext, intent)
        }

        /** Starts a worker task in the running session (no-op if blank or idle). */
        fun startTask(context: Context, goal: String) {
            startServiceSafely(context, taskIntent(context, ACTION_START_TASK).putExtra(EXTRA_TEXT, goal))
        }

        fun stopTask(context: Context) {
            startServiceSafely(context, taskIntent(context, ACTION_STOP_TASK))
        }

        fun continueTask(context: Context) {
            startServiceSafely(context, taskIntent(context, ACTION_CONTINUE_TASK))
        }

        fun answerTask(context: Context, requestId: String, text: String) {
            startServiceSafely(
                context,
                taskIntent(context, ACTION_ANSWER_TASK)
                    .putExtra(EXTRA_REQUEST_ID, requestId)
                    .putExtra(EXTRA_TEXT, text),
            )
        }

        private fun taskIntent(context: Context, action: String): Intent =
            Intent(context, AgentForegroundService::class.java).setAction(action)

        /**
         * Uses `startService` (not `startForegroundService`) for control actions: if the service
         * is not running there is nothing to do, and a foreground-service start without a
         * matching `startForeground()` call would crash the app.
         */
        private fun startServiceSafely(context: Context, intent: Intent): Boolean =
            try {
                context.startService(intent)
                true
            } catch (_: IllegalStateException) {
                false
            } catch (_: SecurityException) {
                false
            }
    }
}
