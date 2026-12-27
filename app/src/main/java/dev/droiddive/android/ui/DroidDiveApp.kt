package dev.droiddive.android.ui

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.droiddive.android.data.SettingsStore
import dev.droiddive.android.data.SettingsValidation
import dev.droiddive.android.runtime.AgentRuntime
import dev.droiddive.android.runtime.hasConversation
import dev.droiddive.android.runtime.isActive
import dev.droiddive.android.service.AgentForegroundService
import dev.droiddive.android.ui.design.Ground
import dev.droiddive.android.ui.design.LocalCalmMotion
import dev.droiddive.android.worker.model.WorkerConsent
import dev.droiddive.android.worker.model.WorkerReadiness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Root composable for the single-activity app.
 *
 * Owns the page <-> Settings navigation, settings/API-key state, all Android permission and
 * consent launchers, and the start of a session:
 *
 *  1. No API key -> open Settings.
 *  2. Microphone not granted -> request RECORD_AUDIO (+ POST_NOTIFICATIONS on API 33+), remember
 *     that a start is pending, and continue automatically once the mic is granted.
 *  3. Notifications not granted (API 33+) -> ask once, then continue regardless of the answer
 *     (the foreground service still runs without the notification permission).
 *  4. Verify API key + overlay + accessibility. If anything is missing, highlight the checklist
 *     rows and show plain-language guidance instead of launching anything.
 *  5. Launch the system screen-capture consent via StartActivityForResult; on RESULT_OK
 *     re-verify and hand resultCode/data to [AgentForegroundService.start].
 *
 * Permission state is re-read on every ON_RESUME (via a resume tick) and whenever Settings
 * closes, so grants made in system Settings are picked up immediately.
 */
@Composable
fun DroidDiveApp() {
    val context = LocalContext.current
    val store = remember(context) { SettingsStore(context) }

    var showSettings by rememberSaveable { mutableStateOf(false) }
    var settings by remember { mutableStateOf(store.load()) }
    var hasApiKey by remember { mutableStateOf(store.hasApiKey()) }

    var hasMic by remember { mutableStateOf(hasMicPermission(context)) }
    var hasNotifications by remember { mutableStateOf(hasNotificationPermission(context)) }
    var hasOverlay by remember { mutableStateOf(hasOverlayPermission(context)) }
    var hasAccessibility by remember { mutableStateOf(hasAccessibilityEnabled(context)) }

    var resumeTick by remember { mutableStateOf(0) }
    var pendingStart by remember { mutableStateOf(false) }
    var guidance by remember { mutableStateOf<String?>(null) }

    val agentState by AgentRuntime.state.collectAsStateWithLifecycle()

    val scope = rememberCoroutineScope()
    var taskDraft by rememberSaveable { mutableStateOf("") }
    var consent by remember { mutableStateOf<WorkerConsent?>(null) }
    var needsTaskModel by remember { mutableStateOf(false) }
    var taskModelReady by remember { mutableStateOf(false) }
    /** Set when the user started a task or answered it here, so the phone should go back to work. */
    var leaveWhenRunning by remember { mutableStateOf(false) }

    fun startTask() {
        val goal = taskDraft.trim()
        if (goal.isEmpty()) return
        scope.launch {
            val worker = store.worker
            val (readiness, problem, ask) = withContext(Dispatchers.IO) {
                val readiness = worker.readiness()
                val message = if (readiness == WorkerReadiness.READY) null else worker.readinessMessage()
                Triple(readiness, message, if (message == null && !worker.hasConsent()) worker.consent() else null)
            }
            when {
                readiness == WorkerReadiness.NO_KEY -> needsTaskModel = true
                problem != null -> guidance = problem
                ask != null -> consent = ask
                else -> {
                    guidance = null
                    leaveWhenRunning = true
                    AgentForegroundService.startTask(context, goal)
                }
            }
        }
    }

    // DroidDive's own screen is hidden from the worker, so uncover the app the task is about.
    val task = agentState.task
    LaunchedEffect(task?.taskId, task?.phase, leaveWhenRunning) {
        if (leaveWhenRunning && task.isActive() && task?.pending == null) {
            leaveWhenRunning = false
            taskDraft = ""
            (context as? Activity)?.moveTaskToBack(true)
        }
    }
    // Voice started or continued a task while this screen was in front.
    LaunchedEffect(agentState.leaveApp) {
        if (agentState.leaveApp) {
            AgentRuntime.setLeaveApp(false)
            (context as? Activity)?.moveTaskToBack(true)
        }
    }
    // Must be in place before the user leaves, because a task can start or open Recents later.
    val hasConversation = agentState.hasConversation()
    LaunchedEffect(hasConversation) {
        (context as? Activity)?.let { hideFromRecents(it, hasConversation) }
    }

    fun refreshPermissions() {
        hasMic = hasMicPermission(context)
        hasNotifications = hasNotificationPermission(context)
        hasOverlay = hasOverlayPermission(context)
        hasAccessibility = hasAccessibilityEnabled(context)
        hasApiKey = store.hasApiKey()
    }

    fun refreshAll() {
        refreshPermissions()
        settings = store.load()
    }

    // Re-check permissions and settings every time the activity resumes (e.g. returning from
    // system Settings, the screen-capture dialog or the API key screen).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick += 1
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(resumeTick, showSettings) {
        refreshAll()
        taskModelReady = withContext(Dispatchers.IO) { store.worker.readiness() == WorkerReadiness.READY }
    }

    val allReady = hasApiKey && hasMic && hasOverlay && hasAccessibility
    LaunchedEffect(allReady) {
        if (allReady) {
            guidance = null
        }
    }

    // Screen-capture consent: Android requires a fresh resultCode/Intent pair for every session.
    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            // Re-verify immediately before handing control to the foreground service: the key or
            // a permission may have changed while the system dialog was showing.
            refreshPermissions()
            val missing = guidanceFor(
                apiKeyOk = store.hasApiKey(),
                overlayOk = hasOverlayPermission(context),
                accessibilityOk = hasAccessibilityEnabled(context),
            )
            if (missing == null) {
                guidance = null
                try {
                    AgentForegroundService.start(context, result.resultCode, data)
                } catch (e: Exception) {
                    guidance = "Couldn't start the live session: ${e.message ?: "unknown error"}"
                }
            } else {
                guidance = missing
            }
        } else {
            // User dismissed or declined the system screen-sharing dialog.
            guidance = "Screen sharing is needed so DroidDive can see what you're working on. Tap Start talking when you're ready."
        }
    }

    fun verifyAndLaunchProjection() {
        refreshPermissions()
        val missing = guidanceFor(
            apiKeyOk = store.hasApiKey(),
            overlayOk = hasOverlayPermission(context),
            accessibilityOk = hasAccessibilityEnabled(context),
        )
        if (missing != null) {
            guidance = missing
            return
        }
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (manager == null) {
            guidance = "Screen capture isn't available on this device."
            return
        }
        guidance = null
        try {
            projectionLauncher.launch(screenCaptureIntent(manager))
        } catch (e: Exception) {
            guidance = "Couldn't open the screen-sharing dialog: ${e.message ?: "unknown error"}"
        }
    }

    // Runtime permissions: RECORD_AUDIO (+ POST_NOTIFICATIONS on Android 13+).
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        refreshPermissions()
        if (pendingStart) {
            pendingStart = false
            if (hasMicPermission(context)) {
                verifyAndLaunchProjection()
            } else {
                guidance = "DroidDive needs the microphone to hear you. Allow it, then start again."
            }
        }
    }

    fun goLive() {
        if (!store.hasApiKey()) {
            hasApiKey = false
            showSettings = true
            return
        }
        if (!hasMicPermission(context)) {
            pendingStart = true
            permissionLauncher.launch(requestedPermissions(context))
            return
        }
        // Surface incomplete overlay/accessibility setup before asking for optional notifications.
        val missing = guidanceFor(
            apiKeyOk = true,
            overlayOk = hasOverlayPermission(context),
            accessibilityOk = hasAccessibilityEnabled(context),
        )
        if (missing != null) {
            refreshPermissions()
            guidance = missing
            return
        }
        if (!hasNotificationPermission(context)) {
            // Ask once on Android 13+; the session still starts if notifications are declined.
            pendingStart = true
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            return
        }
        verifyAndLaunchProjection()
    }

    fun grantMic() {
        if (hasMicPermission(context)) {
            refreshPermissions()
            return
        }
        pendingStart = false
        permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
    }

    fun openOverlaySettings() {
        val packageUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri),
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return
            } catch (_: Exception) {
                // Fall through to the next, less specific settings destination.
            }
        }
        guidance = "Couldn't open overlay settings. Open Settings › Apps › DroidDive › Display over other apps."
    }

    fun openAccessibilitySettings() {
        try {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        } catch (_: Exception) {
            // Fall back to the top-level Settings app below.
        }
        try {
            context.startActivity(Intent(Settings.ACTION_SETTINGS))
        } catch (_: Exception) {
            guidance = "Couldn't open Accessibility settings. Open Settings › Accessibility › DroidDive manually."
        }
    }

    consent?.let { asked ->
        TaskConsentSheet(
            title = asked.title,
            text = asked.text,
            onAgree = {
                consent = null
                scope.launch {
                    val given = withContext(Dispatchers.IO) { store.worker.giveConsent(asked.token) }
                    // If the settings changed meanwhile, startTask asks again with the new text.
                    if (!given) guidance = "The task model changed. Please read the new notice."
                    startTask()
                }
            },
            onDismiss = { consent = null },
        )
    }

    if (needsTaskModel) {
        NeedsTaskModelSheet(
            onSetUp = {
                needsTaskModel = false
                showSettings = true
            },
            onDismiss = { needsTaskModel = false },
        )
    }

    if (showSettings) {
        BackHandler { showSettings = false }
        SettingsScreen(
            settings = settings,
            hasApiKey = hasApiKey,
            onSave = { newSettings, newKey ->
                store.save(SettingsValidation.normalize(newSettings))
                if (newKey != null && newKey.isNotBlank()) {
                    try {
                        store.saveApiKey(newKey.trim())
                    } catch (e: Exception) {
                        // Never crash on a Keystore failure; keep settings and explain on Home.
                        guidance = "Couldn't save the API key securely on this device. Please try again."
                    }
                }
                settings = store.load()
                hasApiKey = store.hasApiKey()
                showSettings = false
            },
            onClearApiKey = {
                store.clearApiKey()
                hasApiKey = false
            },
            onBack = { showSettings = false },
        )
    } else {
        PageInFront()
        val setup = buildList {
            if (!hasApiKey) add(SetupStep("Gemini key", "DroidDive talks through Gemini, with your own key.", "Add the key") { showSettings = true })
            if (!hasMic) add(SetupStep("Microphone", "So that DroidDive can hear you.", "Allow the microphone") { grantMic() })
            if (!hasAccessibility) {
                add(SetupStep("Accessibility", "So that it can tap, scroll and type for you.", "Turn it on") { openAccessibilitySettings() })
            }
            if (!hasOverlay) add(SetupStep("Display over other apps", "For the floating bar and its drawings.", "Allow it") { openOverlaySettings() })
        }
        CompositionLocalProvider(LocalCalmMotion provides remember(resumeTick) { !ValueAnimator.areAnimatorsEnabled() }) {
            TalkScreen(
                state = agentState,
                draft = taskDraft,
                onDraftChange = { taskDraft = it },
                taskModelReady = taskModelReady,
                setup = setup,
                notice = guidance,
                actions = TalkActions(
                    onStart = { goLive() },
                    onEnd = { AgentForegroundService.stop(context) },
                    onToggleMute = { AgentForegroundService.toggleMute(context) },
                    onSend = { text -> AgentForegroundService.sendText(context, text) },
                    onStartTask = { startTask() },
                    onStopTask = { AgentForegroundService.stopTask(context) },
                    onContinueTask = {
                        leaveWhenRunning = true
                        AgentForegroundService.continueTask(context)
                    },
                    onAnswer = { id, text ->
                        leaveWhenRunning = true
                        AgentForegroundService.answerTask(context, id, text)
                    },
                    onLeave = { (context as? Activity)?.moveTaskToBack(true) },
                    onOpenSettings = { showSettings = true },
                    onDismissError = { AgentRuntime.dismissError() },
                ),
            )
        }
    }
}

/** While the page is in front, the floating bar stands aside and the system bars fit its color. */
@Composable
private fun PageInFront() {
    val activity = LocalActivity.current ?: return
    LifecycleResumeEffect(Unit) {
        AgentRuntime.setPageInFront(true)
        onPauseOrDispose { AgentRuntime.setPageInFront(false) }
    }
    val state by AgentRuntime.state.collectAsStateWithLifecycle()
    val ground = pageGround(state)
    val view = LocalView.current
    DisposableEffect(ground) {
        val bars = WindowCompat.getInsetsController(activity.window, view)
        val dark = ground == Ground.WHITE || ground == Ground.YELLOW
        bars.isAppearanceLightStatusBars = dark
        bars.isAppearanceLightNavigationBars = dark
        onDispose {
            // Settings are still dark.
            bars.isAppearanceLightStatusBars = false
            bars.isAppearanceLightNavigationBars = false
        }
    }
}

/**
 * The Recents screen shows a picture of this app, with the conversation in it. A task may open
 * Recents, and its model must not see that. From Android 13 the picture is always off; before, the
 * only way also blocks screenshots of the app, so it is limited to when there is a conversation.
 */
private fun hideFromRecents(activity: Activity, hasConversation: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        activity.setRecentsScreenshotEnabled(false)
    } else if (hasConversation) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

/** Permissions requested together the first time voice input is needed. */
private fun requestedPermissions(context: Context): Array<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !hasNotificationPermission(context)
    ) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}.toTypedArray()

/** Whole-display capture on Android 14+ (user may still choose a single app); default below. */
private fun screenCaptureIntent(manager: MediaProjectionManager): Intent =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
    } else {
        manager.createScreenCaptureIntent()
    }

/** Plain-language guidance for the prerequisites checked immediately before screen capture. */
private fun guidanceFor(
    apiKeyOk: Boolean,
    overlayOk: Boolean,
    accessibilityOk: Boolean,
): String? {
    val missing = buildList {
        if (!apiKeyOk) add("Gemini API key")
        if (!overlayOk) add("Display over other apps")
        if (!accessibilityOk) add("Accessibility service")
    }
    return when {
        missing.isEmpty() -> null
        missing.size == 1 -> "One step left before you can talk: ${missing[0]}."
        else -> "Before you can talk, set up: ${missing.dropLast(1).joinToString(", ")} and ${missing.last()}."
    }
}
