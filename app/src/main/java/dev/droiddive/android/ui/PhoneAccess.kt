package dev.droiddive.android.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import dev.droiddive.android.control.AgentAccessibilityService
import dev.droiddive.android.runtime.AgentPhase

/** True when the runtime RECORD_AUDIO permission is granted. */
fun hasMicPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

/** True on API < 33 (not a runtime permission) or when POST_NOTIFICATIONS is granted. */
fun hasNotificationPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
}

/** True when the app may draw overlays ("Display over other apps"). */
fun hasOverlayPermission(context: Context): Boolean =
    runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

/** True when DroidDive's accessibility service is enabled in system settings. */
fun hasAccessibilityEnabled(context: Context): Boolean =
    runCatching { AgentAccessibilityService.isEnabled(context) }.getOrDefault(false)

/** True while a live session is running or being established. */
fun AgentPhase.isSessionActive(): Boolean =
    this == AgentPhase.CONNECTING ||
        this == AgentPhase.LIVE ||
        this == AgentPhase.THINKING ||
        this == AgentPhase.SPEAKING
