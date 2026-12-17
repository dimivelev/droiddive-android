package dev.droiddive.android.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.droiddive.android.data.SettingsStore
import dev.droiddive.android.data.SettingsValidation
import dev.droiddive.android.runtime.AgentRuntime
import dev.droiddive.android.service.AgentForegroundService

/**
 * Root composable for the single-activity app.
 *
 * Owns the Home <-> Settings navigation, settings/API-key state, all Android permission and
 * consent launchers, and the Go Live state machine:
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
    var highlightMissing by remember { mutableStateOf(false) }
    var guidance by remember { mutableStateOf<String?>(null) }

    val agentState by AgentRuntime.state.collectAsStateWithLifecycle()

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
    LaunchedEffect(resumeTick) {
        refreshAll()
    }

    val allReady = hasApiKey && hasMic && hasOverlay && hasAccessibility
    LaunchedEffect(allReady) {
        if (allReady) {
            highlightMissing = false
            guidance = null
        }
    }
    LaunchedEffect(showSettings) {
        if (!showSettings) refreshAll()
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
                highlightMissing = false
                guidance = null
                try {
                    AgentForegroundService.start(context, result.resultCode, data)
                } catch (e: Exception) {
                    guidance = "Couldn't start the live session: ${e.message ?: "unknown error"}"
                }
            } else {
                highlightMissing = true
                guidance = missing
            }
        } else {
            // User dismissed or declined the system screen-sharing dialog.
            guidance = "Screen sharing is needed so DroidDive can see what you're working on. Tap Go Live when you're ready."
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
            highlightMissing = true
            guidance = missing
            return
        }
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (manager == null) {
            guidance = "Screen capture isn't available on this device."
            return
        }
        highlightMissing = false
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
                highlightMissing = true
                guidance = "Microphone access is needed to go live. Tap Grant next to Microphone, then try again."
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
            highlightMissing = true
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
        HomeScreen(
            state = agentState,
            settings = settings,
            hasApiKey = hasApiKey,
            micGranted = hasMic,
            accessibilityEnabled = hasAccessibility,
            overlayGranted = hasOverlay,
            highlightMissing = highlightMissing,
            guidance = guidance,
            onGoLive = { goLive() },
            onStop = { AgentForegroundService.stop(context) },
            onToggleMute = { AgentForegroundService.toggleMute(context) },
            onSendText = { text -> AgentForegroundService.sendText(context, text) },
            onOpenSettings = { showSettings = true },
            onGrantMic = { grantMic() },
            onOpenAccessibilitySettings = { openAccessibilitySettings() },
            onOpenOverlaySettings = { openOverlaySettings() },
            onDismissError = { AgentRuntime.dismissError() },
        )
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
        missing.size == 1 -> "One step left before you go live: ${missing[0]} still needs setup below."
        else -> "Finish setup before you go live: ${missing.dropLast(1).joinToString(", ")} and ${missing.last()}."
    }
}
