package dev.droiddive.android.capture

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import dev.droiddive.android.control.AgentAccessibilityService
import dev.droiddive.android.control.SafetyPolicy
import dev.droiddive.android.control.UiChangeSource
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.overlay.OverlayController
import kotlinx.coroutines.CancellationException

/**
 * The only owner of screen capture in a session. Uses the window screenshots of Android 14+ when
 * possible, otherwise MediaProjection, and refuses while a protected app or panel is visible.
 */
class DeviceScreen(
    context: Context,
    private val overlay: OverlayController,
    private val settings: AppSettings,
    private val safety: SafetyPolicy,
    changes: UiChangeSource?,
) {
    private val projection = ScreenCaptureManager(context)
    private val windows =
        AccessibilityWindowCapturer(
            context = context,
            isBlockedPackage = { pkg -> settings.strictSafety && pkg != null && safety.isBlockedPackage(pkg) },
        )

    @Volatile
    private var windowCooldownUntil = 0L

    val camera =
        ScreenCamera(
            grab = ::grab,
            mayCapture = ::mayCapture,
            sequence = { runCatching { changes?.mark()?.sequence }.getOrNull() },
            hideConversation = overlay::makeHudUnrecordable,
        )

    fun start(resultCode: Int, data: Intent): Boolean =
        projection.start(resultCode, data, settings.maxFrameLongSide, settings.jpegQuality)

    fun stop() {
        runCatching { projection.stop() }
    }

    /**
     * No image of banking, payment, password or system-settings screens. Actions and control lists
     * are denied by SafetyPolicy as well; this keeps a model from *seeing* a blocked app while the
     * user handles it.
     */
    fun mayCapture(): Boolean = protectedBy() == null

    /** The package of the screen that must not be seen now, or null. */
    fun protectedBy(): String? {
        if (!settings.strictSafety) return null
        val foreground = runCatching { AgentAccessibilityService.instance()?.foregroundPackage }.getOrNull()
        if (foreground != null && safety.isBlockedPackage(foreground)) return foreground
        val visible = windows.visibleWindows() ?: return null
        return CapturePolicy.blocker(visible, safety::isBlockedPackage)
    }

    private suspend fun grab(): ScreenCamera.Grab? {
        if (SystemClock.elapsedRealtime() >= windowCooldownUntil && orNull { windows.isAvailable() } == true) {
            // Leaves out this app's own windows, so no HUD and no card.
            orNull { windows.captureFrame(settings.maxFrameLongSide, settings.jpegQuality) }
                ?.let { return ScreenCamera.Grab(it, showsConversation = false) }
            // MediaProjection covers the time after a rate limit or failure.
            windowCooldownUntil = SystemClock.elapsedRealtime() + WINDOW_CAPTURE_COOLDOWN_MS
        }
        // This path records the whole display. The HUD stays visible to the user, or it would blink
        // once per frame; during a task Android blanks it in the recording.
        val hudHidden = overlay.isHudUnrecordable
        val frame = orNull { overlay.withInkHiddenIfNeeded { projection.captureFrame() } } ?: return null
        return ScreenCamera.Grab(frame, showsConversation = !(hudHidden && overlay.isHudUnrecordable))
    }

    private suspend fun <T : Any> orNull(block: suspend () -> T?): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    private companion object {
        const val WINDOW_CAPTURE_COOLDOWN_MS = 5_000L
    }
}
