package dev.droiddive.android.ui

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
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
import androidx.compose.runtime.saveable.listSaver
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
import dev.droiddive.android.runtime.AgentPhase
import dev.droiddive.android.runtime.AgentRuntime
import dev.droiddive.android.runtime.TranscriptRole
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
 *  1. Something of [Blank] missing -> show [SetupPage] at that step instead of starting.
 *  2. Notifications not granted (API 33+) -> ask once, then continue regardless of the answer
 *     (the foreground service still runs without the notification permission).
 *  3. Launch the system screen-capture consent via StartActivityForResult; on RESULT_OK
 *     re-verify and hand resultCode/data to [AgentForegroundService.start].
 *
 * Permission state is re-read on every ON_RESUME (via a resume tick) and whenever Settings
 * closes, so grants made in system Settings are picked up immediately.
 */
@Composable
fun DroidDiveApp() {
    val context = LocalContext.current
    val store = remember(context) { SettingsStore(context) }

    /** The page of the settings to open, or null while they are closed. */
    var settingsAt by rememberSaveable { mutableStateOf<SettingsPlace?>(null) }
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
    var taskModelReady by remember { mutableStateOf(false) }

    fun facts() =
        SetupFacts(
            filled = buildSet {
                if (hasApiKey) add(Blank.KEY)
                if (hasMic) add(Blank.MIC)
                if (hasAccessibility) add(Blank.ACCESSIBILITY)
                if (hasOverlay) add(Blank.OVERLAY)
            },
            taskModelReady = taskModelReady,
            canBeRestricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        )

    fun openedSetup() = SetupState.opening(facts(), store.setupStarted, store.firstRunDone)

    var setup by rememberSaveable(stateSaver = SetupStateSaver) {
        // Whoever has everything already used DroidDive before there was a first run.
        if (facts().complete && !store.setupStarted) store.firstRunDone = true
        mutableStateOf(openedSetup())
    }

    val scope = rememberCoroutineScope()
    var taskDraft by rememberSaveable { mutableStateOf("") }
    var consent by remember { mutableStateOf<WorkerConsent?>(null) }
    var needsTaskModel by remember { mutableStateOf(false) }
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
    LaunchedEffect(resumeTick, settingsAt) {
        refreshAll()
        taskModelReady = withContext(Dispatchers.IO) { store.worker.readiness() == WorkerReadiness.READY }
        val current = AgentRuntime.state.value
        // Something was switched off while the app was away. Words that are still on the page stay there.
        val idle = !current.phase.isSessionActive() && current.lastError == null && current.transcripts.isEmpty()
        setup = if (!setup.isOpen && idle) openedSetup() else setup.check(facts(), store.firstRunDone)
    }

    // The first run ends with the first answer. A start that failed, or that nobody spoke in, does not count.
    val active = agentState.phase.isSessionActive()
    val answered = agentState.transcripts.any { it.role == TranscriptRole.AGENT }
    var wasActive by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(active, answered) {
        if (setup.stage == SetupStage.FIRST_REQUEST) {
            val failed = agentState.phase == AgentPhase.ERROR || agentState.lastError != null
            if (active && answered) store.firstRunDone = true
            if (wasActive && !active) {
                setup =
                    when {
                        store.firstRunDone && failed -> setup.copy(stage = SetupStage.CLOSED)
                        store.firstRunDone -> setup.copy(stage = SetupStage.DONE, issue = null)
                        failed -> setup.copy(issue = null)
                        else -> setup.copy(issue = SetupIssue.ENDED)
                    }
            }
        }
        wasActive = active
    }

    /** Shows the first step that is missing. */
    fun openSetup() {
        guidance = null
        AgentRuntime.dismissError()
        setup = openedSetup()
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
            if (facts().complete) {
                guidance = null
                try {
                    AgentForegroundService.start(context, result.resultCode, data)
                } catch (e: Exception) {
                    guidance = "Couldn't start the live session: ${e.message ?: "unknown error"}"
                }
            } else {
                openSetup()
            }
        } else {
            // User dismissed or declined the system screen-sharing dialog.
            if (setup.stage == SetupStage.FIRST_REQUEST) {
                setup = setup.copy(issue = SetupIssue.NOT_SHARED)
                return@rememberLauncherForActivityResult
            }
            guidance = "Screen sharing is needed so DroidDive can see what you're working on. Tap Start talking when you're ready."
        }
    }

    fun verifyAndLaunchProjection() {
        refreshPermissions()
        if (!facts().complete) {
            openSetup()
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

    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        refreshPermissions()
        if (pendingStart) {
            pendingStart = false
            verifyAndLaunchProjection()
        }
    }

    fun micReason() = (context as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == true
    var reasonBefore by rememberSaveable { mutableStateOf(false) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        refreshPermissions()
        setup = if (hasMic) setup.forward(facts(), store.firstRunDone) else setup.micRefused(reasonBefore, micReason())
    }

    fun goLive() {
        refreshPermissions()
        if (!facts().complete) {
            openSetup()
            return
        }
        if (!hasNotificationPermission(context)) {
            // Ask once on Android 13+; the session still starts if notifications are declined.
            pendingStart = true
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        verifyAndLaunchProjection()
    }

    fun pasteKey() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val pasted = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        val issue = keyIssue(pasted)
        if (issue != null) {
            setup = setup.copy(issue = issue, cameBack = false)
            return
        }
        scope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { store.saveApiKey(pasted!!.trim()) }.isSuccess }
            refreshPermissions()
            setup = if (saved && hasApiKey) setup.forward(facts(), store.firstRunDone) else setup.copy(issue = SetupIssue.NOT_SAVED, cameBack = false)
        }
    }

    fun openAppInfo() {
        try {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        } catch (_: Exception) {
            guidance = "Couldn't open app info. Open Settings › Apps › DroidDive."
        }
    }

    fun openGoogle() {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AI_STUDIO_URL)))
        } catch (_: Exception) {
            guidance = "No browser opened. Go to aistudio.google.com/apikey on any device."
        }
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

    fun act(act: SetupAct) {
        guidance = null
        when (act) {
            SetupAct.BEGIN -> {
                store.setupStarted = true
                refreshPermissions()
                setup = setup.forward(facts(), store.firstRunDone)
            }
            SetupAct.OPEN_GOOGLE -> {
                setup = setup.copy(away = true)
                openGoogle()
            }
            SetupAct.PASTE -> pasteKey()
            SetupAct.ASK_MIC -> {
                reasonBefore = micReason()
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            SetupAct.OPEN_APP_INFO -> {
                setup = setup.copy(away = true)
                openAppInfo()
            }
            SetupAct.OPEN_ACCESSIBILITY -> {
                setup = setup.copy(away = true)
                openAccessibilitySettings()
            }
            SetupAct.SAY_BLOCKED -> setup = setup.copy(issue = SetupIssue.RESTRICTED)
            SetupAct.OPEN_OVERLAY -> {
                setup = setup.copy(away = true)
                openOverlaySettings()
            }
            SetupAct.START -> goLive()
            SetupAct.LATER -> setup = setup.copy(stage = if (facts().complete) SetupStage.CLOSED else SetupStage.PAUSED, issue = null)
            SetupAct.CLOSE -> setup = setup.copy(stage = SetupStage.CLOSED)
            SetupAct.SETTINGS -> settingsAt = SettingsPlace.HOME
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
                settingsAt = SettingsPlace.TASKS
            },
            onDismiss = { needsTaskModel = false },
        )
    }

    CompositionLocalProvider(LocalCalmMotion provides remember(resumeTick) { !ValueAnimator.areAnimatorsEnabled() }) {
        settingsAt?.let { start ->
            PageInFront(Ground.WHITE)
            SettingsPages(
                settings = settings,
                hasGeminiKey = hasApiKey,
                tasks = rememberSaveable(saver = TaskAiState.saver(store.worker)) { TaskAiState(store.worker) },
                notice = guidance,
                start = start,
                actions = SettingsActions(
                    onChange = { changed ->
                        store.save(changed)
                        settings = SettingsValidation.normalize(changed)
                    },
                    onSaveKey = { key ->
                        guidance = null
                        val saved = withContext(Dispatchers.IO) { runCatching { store.saveApiKey(key) }.isSuccess }
                        hasApiKey = store.hasApiKey()
                        saved && hasApiKey
                    },
                    onRemoveKey = {
                        store.clearApiKey()
                        hasApiKey = false
                    },
                    onGetKey = {
                        guidance = null
                        openGoogle()
                    },
                    onClose = {
                        guidance = null
                        settingsAt = null
                    },
                ),
            )
            return@CompositionLocalProvider
        }
        val showSetup = setup.isOpen && !active && agentState.lastError == null && agentState.phase != AgentPhase.ERROR
        PageInFront(if (showSetup) Ground.WHITE else pageGround(agentState))
        if (showSetup) {
            SetupPage(
                state = setup,
                facts = facts(),
                notice = guidance,
                onAct = { act(it) },
                onBlank = { blank ->
                    store.setupStarted = true
                    guidance = null
                    setup = setup.choose(blank, facts(), store.firstRunDone)
                },
                onPick = { setup = setup.copy(pick = it) },
            )
            return@CompositionLocalProvider
        }
        TalkScreen(
            state = agentState,
            draft = taskDraft,
            onDraftChange = { taskDraft = it },
            taskModelReady = taskModelReady,
            firstRequest = if (setup.stage == SetupStage.FIRST_REQUEST) FIRST_REQUESTS[setup.pick] else null,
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
                onOpenSettings = {
                    guidance = null
                    settingsAt = SettingsPlace.HOME
                },
                onFixKey = {
                    guidance = null
                    AgentRuntime.dismissError()
                    setup = if (hasApiKey) SetupState.deadKey() else openedSetup()
                },
                onDismissError = { AgentRuntime.dismissError() },
            ),
        )
    }
}

/** While the page is in front, the floating bar stands aside and the system bars fit its color. */
@Composable
private fun PageInFront(ground: Ground) {
    val activity = LocalActivity.current ?: return
    LifecycleResumeEffect(Unit) {
        AgentRuntime.setPageInFront(true)
        onPauseOrDispose { AgentRuntime.setPageInFront(false) }
    }
    val view = LocalView.current
    DisposableEffect(ground) {
        val bars = WindowCompat.getInsetsController(activity.window, view)
        val dark = ground == Ground.WHITE || ground == Ground.YELLOW
        bars.isAppearanceLightStatusBars = dark
        bars.isAppearanceLightNavigationBars = dark
        onDispose {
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

/** Whole-display capture on Android 14+ (user may still choose a single app); default below. */
private fun screenCaptureIntent(manager: MediaProjectionManager): Intent =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
    } else {
        manager.createScreenCaptureIntent()
    }

private const val AI_STUDIO_URL = "https://aistudio.google.com/apikey"

/** Android may close the app while the user is on one of its settings screens. */
private val SetupStateSaver =
    listSaver<SetupState, Any>(
        save = {
            listOf(it.stage.name, it.focus?.name.orEmpty(), it.issue?.name.orEmpty(), it.sawGoogle, it.away, it.cameBack, it.wasReady, it.refusals, it.pick, it.keyDead)
        },
        restore = { saved ->
            SetupState(
                stage = SetupStage.valueOf(saved[0] as String),
                focus = Blank.entries.firstOrNull { it.name == saved[1] },
                issue = SetupIssue.entries.firstOrNull { it.name == saved[2] },
                sawGoogle = saved[3] as Boolean,
                away = saved[4] as Boolean,
                cameBack = saved[5] as Boolean,
                wasReady = saved[6] as Boolean,
                refusals = saved[7] as Int,
                pick = saved[8] as Int,
                keyDead = saved[9] as Boolean,
            )
        },
    )
