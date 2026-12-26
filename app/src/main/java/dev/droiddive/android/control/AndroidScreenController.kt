package dev.droiddive.android.control

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import dev.droiddive.android.overlay.InkShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import kotlin.math.roundToInt

/**
 * W08: production [ScreenController] backed by [AgentAccessibilityService], [SafetyPolicy],
 * [AppLauncher] and the overlay [AnnotationSink].
 *
 * Decisions / assumptions:
 * - Coordinates are normalized 0..1000 and clamped; pixel conversion uses the current
 *   [screenGeometry] (WindowMetrics bounds on API 30+ from a non-Activity context, default-display
 *   real metrics below, then resources.displayMetrics), matching
 *   [AgentAccessibilityService.displaySize]. tap/longPress snap to real accessibility controls via
 *   [AgentAccessibilityService.smartTap] and report actual normalized coordinates + target.
 * - Ink coordinates follow the shared contract: InkShape x/y/w/h/radius are normalized
 *   0..1000 floats, so ripples are added as clamped 0..1000 floats (not 0..1 fractions).
 * - Input actions and getUiTree first run safety.checkForeground on the live window list, using
 *   the ScreenController method name as the action string. Back and Home are the exception
 *   (safety.checkKey). Coordinate actions also check the app under each point. Text input
 *   additionally runs safety.checkTextInput(pkg, text, isPassword)
 *   where isPassword is read from the focused AccessibilityNodeInfo (FOCUS_INPUT).
 * - Password detection prefers the service helper and falls back to the standard
 *   AccessibilityService.findFocus(FOCUS_INPUT) API, defaulting to false when unavailable.
 * - tapElement finds an element of an earlier getUiTree again and refuses when it is gone or
 *   cannot be told apart, instead of using old coordinates.
 * - typeText uses setTextOnFocusedNode, falls back to clipboard + pasteIntoFocusedNode on
 *   failure (never for password fields), and submits/enters via the service's
 *   performImeEnter() helper (with a direct ACTION_IME_ENTER fallback on API 30+). Password
 *   detection uses isFocusedNodePassword() with a standard findFocus(FOCUS_INPUT) fallback.
 * - "scroll" direction is the direction the CONTENT moves (equivalently, the finger swipe):
 *   "up" swipes finger from lower to upper, "down" upper to lower, "left" right to left,
 *   "right" left to right. Distance is the total swipe length in normalized units around the
 *   anchor (default screen center), clamped 100..900; duration is 300 ms.
 * - Unexpected exceptions are converted into failed ToolResults; coroutine cancellation is
 *   rethrown. Control actions must never throw.
 *
 * W09 contract: InkShape.Box/Circle/Arrow/TextLabel/Ripple normalized 0..1000 floats.
 * W13 contract: SafetyPolicy.Decision.Deny(reason).
 */
class AndroidScreenController(
    private val context: Context,
    private val accessibility: () -> AgentAccessibilityService? = { AgentAccessibilityService.instance() },
    private val annotations: AnnotationSink? = null,
    private val safety: SafetyPolicy = SafetyPolicy(),
    private val launcher: AppLauncher = AppLauncher(context),
) : ScreenController, UiChangeSource, ScreenReader {

    private val observations = ObservationStore()
    private val noService = UiChangeTracker(SystemClock::elapsedRealtime)

    override fun mark(): UiChangeMark {
        val service = connectedService() ?: return noService.mark()
        service.listenForContentChanges()
        return service.uiChanges.mark()
    }

    /** Without a connected service this still waits, then reports UNKNOWN. */
    override suspend fun awaitSettled(since: UiChangeMark, quietMs: Long, maxMs: Long): SettleResult =
        (connectedService()?.uiChanges ?: noService).awaitSettled(since, quietMs, maxMs)

    override val ownPackage: String get() = context.packageName

    override suspend fun read(): ScreenFacts? {
        val service = connectedService() ?: return null
        val windows = service.windowEntries()
        val snapshot = service.captureUi { safety.isBlockedPackage(it) }?.use { it.snapshot }
        val geometry = screenGeometry()
        return ScreenFacts(
            foreground = service.foreground(windows),
            windows = windows,
            snapshot = snapshot ?: UiSnapshot(emptyList(), geometry.widthPx, geometry.heightPx),
            geometry = geometry,
            tapTolerancePx = snapTolerancePx(geometry, TapSnapper.NEAR_TOLERANCE_DP),
            passwordFocused = isFocusedPassword(service),
        )
    }

    override fun front(): Front? {
        val service = connectedService() ?: return null
        val windows = service.windowEntries()
        return ForegroundResolver.front(windows, service.foreground(windows), ownPackage)
    }

    override fun signature(observationId: String, elementId: String): ElementSignature? =
        observations.elements(observationId)?.get(elementId.trim())

    override fun appName(packageName: String): String =
        try {
            val manager = context.packageManager
            manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString().ifBlank { packageName }
        } catch (_: Exception) {
            packageName
        }

    /**
     * Full-display geometry in physical pixels. Uses WindowManager.currentWindowMetrics from a
     * non-Activity (application) context so split-screen Activity bounds do not shrink it, then
     * falls back to the default display's real metrics and finally resources.displayMetrics.
     */
    @Suppress("DEPRECATION")
    override fun screenGeometry(): ScreenController.ScreenGeometry {
        return try {
            val metrics = context.resources.displayMetrics
            val densityDpi = metrics.densityDpi
            val appContext = context.applicationContext ?: context
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = try {
                    (appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
                        ?.currentWindowMetrics
                        ?.bounds
                } catch (_: Throwable) {
                    null
                }
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return ScreenController.ScreenGeometry(bounds.width(), bounds.height(), densityDpi)
                }
            }
            try {
                val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
                if (display != null) {
                    val real = DisplayMetrics()
                    display.getRealMetrics(real)
                    if (real.widthPixels > 0 && real.heightPixels > 0) {
                        val dpi = if (real.densityDpi > 0) real.densityDpi else densityDpi
                        return ScreenController.ScreenGeometry(real.widthPixels, real.heightPixels, dpi)
                    }
                }
            } catch (_: Throwable) {
            }
            ScreenController.ScreenGeometry(
                widthPx = metrics.widthPixels.coerceAtLeast(1),
                heightPx = metrics.heightPixels.coerceAtLeast(1),
                densityDpi = densityDpi,
            )
        } catch (_: Throwable) {
            ScreenController.ScreenGeometry(1080, 1920, 420)
        }
    }

    override suspend fun tap(x: Int, y: Int): ToolResult = guard {
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val denied = pointDenied(service, "tap", x to y)
        if (denied != null) return@guard denied

        val nx = x.coerceIn(0, 1000)
        val ny = y.coerceIn(0, 1000)
        val geometry = screenGeometry()
        val outcome = service.smartTap(
            xPx = toPixel(nx, geometry.widthPx).toFloat(),
            yPx = toPixel(ny, geometry.heightPx).toFloat(),
            tolerancePx = snapTolerancePx(geometry, TapSnapper.NEAR_TOLERANCE_DP).toFloat(),
            longPress = false,
        )
        val actualNormX = toNormalized(outcome.actualX, geometry.widthPx)
        val actualNormY = toNormalized(outcome.actualY, geometry.heightPx)
        val data = tapOutcomeData(outcome, nx, ny, actualNormX, actualNormY)
        if (outcome.ok) {
            addRipple(actualNormX, actualNormY, longPress = false)
            val message = if (outcome.snapped) {
                val name = targetDisplayName(outcome)
                if (name != null) {
                    "Tapped $name (snapped to control center)."
                } else {
                    "Tapped control (snapped to control center)."
                }
            } else {
                "Tapped ($nx, $ny)."
            }
            ToolResult.ok(message, data)
        } else {
            val name = targetDisplayName(outcome) ?: "the snapped control"
            val action = if (outcome.snapped) "Tap on $name" else "Tap at ($nx, $ny)"
            gestureFailure(action, outcome.mayHaveActed, data)
        }
    }

    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ToolResult = guard {
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val denied = pointDenied(service, "longPress", x to y)
        if (denied != null) return@guard denied

        val nx = x.coerceIn(0, 1000)
        val ny = y.coerceIn(0, 1000)
        val duration = durationMs.coerceIn(MIN_LONG_PRESS_MS, MAX_LONG_PRESS_MS)
        val geometry = screenGeometry()
        val outcome = service.smartTap(
            xPx = toPixel(nx, geometry.widthPx).toFloat(),
            yPx = toPixel(ny, geometry.heightPx).toFloat(),
            tolerancePx = snapTolerancePx(geometry, LONG_PRESS_TOLERANCE_DP).toFloat(),
            longPress = true,
            durationMs = duration,
        )
        val actualNormX = toNormalized(outcome.actualX, geometry.widthPx)
        val actualNormY = toNormalized(outcome.actualY, geometry.heightPx)
        val data = tapOutcomeData(outcome, nx, ny, actualNormX, actualNormY, durationMs = duration)
        if (outcome.ok) {
            addRipple(actualNormX, actualNormY, longPress = true)
            val message = if (outcome.snapped) {
                val name = targetDisplayName(outcome)
                if (name != null) {
                    "Long-pressed $name (snapped to control center)."
                } else {
                    "Long-pressed control (snapped to control center)."
                }
            } else {
                "Long-pressed ($nx, $ny)."
            }
            ToolResult.ok(message, data)
        } else {
            val name = targetDisplayName(outcome) ?: "the snapped control"
            val action = if (outcome.snapped) "Long press on $name" else "Long press at ($nx, $ny)"
            gestureFailure(action, outcome.mayHaveActed, data)
        }
    }

    override suspend fun swipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
    ): ToolResult = guard {
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val denied = pointDenied(service, "swipe", x1 to y1, x2 to y2)
        if (denied != null) return@guard denied

        val nx1 = x1.coerceIn(0, 1000)
        val ny1 = y1.coerceIn(0, 1000)
        val nx2 = x2.coerceIn(0, 1000)
        val ny2 = y2.coerceIn(0, 1000)
        if (nx1 == nx2 && ny1 == ny2) {
            return@guard ToolResult.failure("Swipe start and end points are identical.")
        }
        val duration = durationMs.coerceIn(MIN_SWIPE_MS, MAX_SWIPE_MS)
        val geometry = screenGeometry()
        val gesture = service.swipe(
            toPixel(nx1, geometry.widthPx).toFloat(),
            toPixel(ny1, geometry.heightPx).toFloat(),
            toPixel(nx2, geometry.widthPx).toFloat(),
            toPixel(ny2, geometry.heightPx).toFloat(),
            duration,
        )
        if (gesture == GestureResult.DONE) {
            ToolResult.ok("Swiped from ($nx1, $ny1) to ($nx2, $ny2).")
        } else {
            gestureFailure("Swipe from ($nx1, $ny1) to ($nx2, $ny2)", gesture == GestureResult.UNCONFIRMED)
        }
    }

    override suspend fun scroll(
        direction: String,
        distance: Int,
        x: Int?,
        y: Int?,
    ): ToolResult = guard {
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val dir = direction.trim().lowercase(Locale.ROOT)
        if (dir !in SCROLL_DIRECTIONS) {
            return@guard ToolResult.failure(
                "Unsupported scroll direction \"$direction\". Use up, down, left, or right."
            )
        }
        val dist = distance.coerceIn(MIN_SCROLL_DISTANCE, MAX_SCROLL_DISTANCE)
        val half = dist / 2
        val anchorX = (x ?: 500).coerceIn(0, 1000)
        // The HUD is at the top, and under it are often headings. A finger that moves down must start below them.
        val anchorY = (y ?: if (dir == "down") 650 else 500).coerceIn(0, 1000)
        var startX = anchorX
        var startY = anchorY
        var endX = anchorX
        var endY = anchorY
        when (dir) {
            // Content moves up: finger swipes from lower (larger y) to upper (smaller y).
            "up" -> {
                startY = (anchorY + half).coerceAtMost(1000)
                endY = (anchorY - half).coerceAtLeast(0)
            }
            // Content moves down: finger swipes from upper to lower.
            "down" -> {
                startY = (anchorY - half).coerceAtLeast(0)
                endY = (anchorY + half).coerceAtMost(1000)
            }
            // Content moves left: finger swipes from right to left.
            "left" -> {
                startX = (anchorX + half).coerceAtMost(1000)
                endX = (anchorX - half).coerceAtLeast(0)
            }
            // Content moves right: finger swipes from left to right.
            else -> {
                startX = (anchorX - half).coerceAtLeast(0)
                endX = (anchorX + half).coerceAtMost(1000)
            }
        }
        if (startX == endX && startY == endY) {
            return@guard ToolResult.failure("Scroll cannot be performed at that screen edge.")
        }

        val denied = pointDenied(service, "scroll", startX to startY, endX to endY)
        if (denied != null) return@guard denied

        val geometry = screenGeometry()
        val end = toPixel(endX, geometry.widthPx) to toPixel(endY, geometry.heightPx)
        // A long scroll, or one in a list near the top, could otherwise start on the HUD and be refused.
        val start = ForegroundResolver.freeStart(
            service.windowEntries(),
            context.packageName,
            toPixel(startX, geometry.widthPx) to toPixel(startY, geometry.heightPx),
            end,
            geometry.widthPx,
            geometry.heightPx,
        ) ?: return@guard ToolResult.failure("DroidDive's own panel covers that place. Scroll somewhere else.")
        val gesture = service.swipe(
            start.first.toFloat(),
            start.second.toFloat(),
            end.first.toFloat(),
            end.second.toFloat(),
            SCROLL_DURATION_MS,
        )
        if (gesture != GestureResult.DONE) {
            return@guard gestureFailure("Scroll $dir", gesture == GestureResult.UNCONFIRMED)
        }
        if (x != null || y != null) {
            addRipple(anchorX, anchorY, longPress = false)
        }
        ToolResult.ok(
            "Scrolled $dir.",
            buildJsonObject {
                put("direction", dir)
                put("distance", dist)
            },
        )
    }

    /**
     * Types [text] into the focused field: after its present text, or instead of it when
     * [clearExisting] is set. Falls back to the clipboard when the app refuses direct text.
     */
    override suspend fun typeText(text: String, submit: Boolean, clearExisting: Boolean): ToolResult = guard {
        if (text.isEmpty()) {
            return@guard ToolResult.failure("No text was provided to type.")
        }
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val foreground = service.foreground()
        val denied = foregroundDenied(foreground, "typeText")
        if (denied != null) return@guard denied

        // Password text never reaches the clipboard: a password field is denied here.
        val isPasswordField = isFocusedPassword(service)
        val textDecision = safety.checkTextInput(foreground.surfacePackage, text, isPasswordField)
        if (textDecision is SafetyPolicy.Decision.Deny) {
            return@guard ToolResult.failure(textDecision.reason)
        }

        val field = service.focusedField()
            ?: return@guard ToolResult.failure("Could not type text: no editable field has focus. Tap the field first.")
        if (field.hidesText && !clearExisting) {
            return@guard ToolResult.failure(
                "Nothing was typed: this field does not show DroidDive its present text, so adding to it " +
                    "could erase it. Use clear_existing only if the user wants the text replaced.",
                buildJsonObject { put("error_code", "FIELD_TEXT_HIDDEN") },
            )
        }
        val existing = field.text
        val send = effectSender()
        send.touching(TouchTarget(field.text.ifEmpty { null }, field.className, field.viewId))
        val finalText = if (clearExisting) text else existing + text
        val combined = safety.checkCombinedText(if (clearExisting) "" else existing, finalText)
        if (combined is SafetyPolicy.Decision.Deny) return@guard ToolResult.failure(combined.reason)

        val setOk = service.setTextOnFocusedNode(finalText, if (clearExisting) null else existing, send)
        val viaPaste = !setOk
        if (viaPaste) {
            // The field may have changed or lost focus meanwhile; typing blindly could mix texts.
            // Replacing hidden text needs a selection we cannot make.
            if (field.hidesText || service.focusedField() != field) {
                return@guard unconfirmed("Could not type text: the field did not accept it or changed meanwhile. Look again.")
            }
            if (!copyToClipboard(text, send)) {
                return@guard unconfirmed("Could not type text: the field refused it and the clipboard was unavailable.")
            }
            if (!service.pasteIntoFocusedNode(replace = clearExisting, send)) {
                return@guard unconfirmed("Could not type text: the focused field did not accept it.")
            }
        }

        var submitted = false
        if (submit) {
            // The app may have moved the focus while we typed; Enter must not land elsewhere.
            val now = service.focusedField()
            val sameField = now != null && now.windowId == field.windowId &&
                now.viewId == field.viewId && now.className == field.className
            submitted = sameField && performEnter(service, send)
            if (!submitted) {
                return@guard ToolResult.failure(
                    "Text was entered, but submitting (IME enter) failed.",
                    buildJsonObject {
                        put("entered", true)
                        put("submitted", false)
                        put("viaPaste", viaPaste)
                        put("replaced", clearExisting)
                    },
                )
            }
        }

        ToolResult.ok(
            buildString {
                append(if (clearExisting) "Replaced the field's text" else "Added text to the field")
                if (viaPaste) append(" via paste")
                if (submit) append(" and submitted")
                append(".")
            },
            buildJsonObject {
                put("submitted", submitted)
                put("viaPaste", viaPaste)
                put("replaced", clearExisting)
            },
        )
    }

    override suspend fun pressKey(key: String): ToolResult = guard {
        val normalized = key.trim()
            .lowercase(Locale.ROOT)
            .replace(WHITESPACE_REGEX, "_")
            .replace('-', '_')
        if (normalized.isEmpty()) {
            return@guard ToolResult.failure("No key was provided.")
        }
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val keyDecision = safety.checkKey(service.foreground(), normalized)
        if (keyDecision is SafetyPolicy.Decision.Deny) return@guard ToolResult.failure(keyDecision.reason)

        val globalAction: Int? = when (normalized) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents", "recent_apps", "overview" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications", "notification" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "quicksettings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> null
        }
        if (globalAction != null) {
            val performed = effectSender()() { service.globalAction(globalAction) }
            return@guard if (performed) {
                ToolResult.ok("Pressed $normalized.", buildJsonObject { put("key", normalized) })
            } else {
                unconfirmed("Could not perform global action \"$normalized\".")
            }
        }

        if (normalized == "enter" || normalized == "ime_enter") {
            val ok = performEnter(service, effectSender())
            return@guard if (ok) {
                ToolResult.ok("Pressed enter.", buildJsonObject { put("key", "enter") })
            } else {
                unconfirmed("Could not press enter: no focused text field accepted the IME action.")
            }
        }

        ToolResult.failure(
            "Unsupported key \"$key\". Supported keys: back, home, recents, notifications, " +
                "quick_settings, enter."
        )
    }

    /**
     * Opens an installed app. Opening a protected/blocked app is permitted (the user may have
     * asked for it), but the result notes that actions inside it will be blocked by safety.
     */
    override suspend fun openApp(query: String): ToolResult = guard {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) {
            return@guard ToolResult.failure("No app name was provided.")
        }
        val outcome = launcher.openApp(cleaned, effectSender())
        if (!outcome.ok) {
            val data = buildJsonObject {
                outcome.packageName?.let { put("package", it) }
            }
            return@guard ToolResult.failure(outcome.message, data)
        }
        val pkg = outcome.packageName
        val blocked = pkg != null && safety.isBlockedPackage(pkg)
        val message = if (blocked) {
            "${outcome.message} This app is protected; actions inside it will be blocked."
        } else {
            outcome.message
        }
        ToolResult.ok(
            message,
            buildJsonObject {
                if (pkg != null) put("package", pkg)
                put("blocked", blocked)
            },
        )
    }

    override suspend fun openUrl(url: String): ToolResult = guard {
        val cleaned = url.trim()
        if (cleaned.isEmpty()) {
            return@guard ToolResult.failure("No URL was provided.")
        }
        val outcome = launcher.openUrl(cleaned, effectSender())
        if (!outcome.ok) {
            return@guard ToolResult.failure(outcome.message)
        }
        ToolResult.ok(
            outcome.message,
            buildJsonObject {
                put("url", cleaned)
                outcome.packageName?.let { put("package", it) }
            },
        )
    }

    override suspend fun waitMillis(ms: Long): ToolResult = guard {
        val waited = ms.coerceIn(0L, MAX_WAIT_MS)
        delay(waited)
        ToolResult.ok(
            "Waited $waited ms.",
            buildJsonObject { put("waitedMs", waited) },
        )
    }

    override suspend fun getUiTree(maxElements: Int, interactiveOnly: Boolean): ToolResult = guard {
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val limit = maxElements.coerceIn(MIN_TREE_ELEMENTS, MAX_TREE_ELEMENTS)
        val denied = foregroundDenied(service.foreground(), "getUiTree")
        if (denied != null) return@guard denied
        service.listenForContentChanges()
        val capture = service.captureUi { safety.isBlockedPackage(it) }
            ?: return@guard ToolResult.failure("No active window is available to inspect.")
        val selection = capture.use { it.snapshot.select(limit, interactiveOnly) }
        val observationId = observations.add(selection.signatures)
        val message = if (selection.truncated) {
            "Captured ${selection.nodes.size} UI nodes; the list is cut."
        } else {
            "Captured ${selection.nodes.size} UI nodes."
        }
        ToolResult.ok(
            message,
            buildJsonObject {
                put("observation_id", observationId)
                put("package", capture.snapshot.raw.firstOrNull()?.packageName.orEmpty())
                put("truncated", selection.truncated)
                put("total", selection.total)
                put("nodes", UiTree.toJson(selection.nodes))
            },
        )
    }

    override suspend fun tapElement(observationId: String, elementId: String, longPress: Boolean): ToolResult = guard {
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val action = if (longPress) "longPress" else "tap"
        val elements = observations.elements(observationId)
            ?: return@guard elementFailure("STALE_OBSERVATION", "Observation \"$observationId\" is unknown or too old. Look again.")
        val target = elements[elementId.trim()]
            ?: return@guard elementFailure("UNKNOWN_ELEMENT", "There is no element \"$elementId\" in that observation.")
        val denied = foregroundDenied(service.foreground(), action)
        if (denied != null) return@guard denied

        val capture = service.captureUi { safety.isBlockedPackage(it) }
            ?: return@guard ToolResult.failure("No active window is available.")
        capture.use {
            val index = when (val match = ElementMatcher.find(target, it.snapshot)) {
                is ElementMatch.Found -> match.index
                ElementMatch.Gone -> return@guard elementFailure("ELEMENT_GONE", "That element is no longer on screen. Look again.")
                ElementMatch.Ambiguous -> return@guard elementFailure(
                    "ELEMENT_AMBIGUOUS",
                    "Several elements now look like that one, so nothing was tapped. Look again.",
                )
            }
            val element = it.snapshot.raw[index]
            if (!element.enabled) {
                return@guard elementFailure("ELEMENT_DISABLED", "That element is disabled.")
            }
            // Pressing keys one by one would get around the password rule of type_text.
            if (element.window == WindowKind.KEYBOARD && isFocusedPassword(service)) {
                return@guard ToolResult.failure("DroidDive won't type into password fields. Please enter it yourself.")
            }
            val outcome = service.tapElementNode(it.infos[index], element, it.snapshot.label(index), longPress) { x, y ->
                val top = ForegroundResolver.windowAt(service.windowEntries(), x, y)
                top == null || top.id == element.windowId
            }
            if (outcome.method == AgentAccessibilityService.METHOD_COVERED) {
                return@guard elementFailure("ELEMENT_COVERED", "Something covers that element. Look again.")
            }
            val geometry = screenGeometry()
            val hasPoint = outcome.actualX >= 0 && outcome.actualY >= 0
            val x = if (hasPoint) toNormalized(outcome.actualX, geometry.widthPx) else null
            val y = if (hasPoint) toNormalized(outcome.actualY, geometry.heightPx) else null
            val data = buildJsonObject {
                put("element", elementId.trim())
                if (x != null) put("actual_x", x)
                if (y != null) put("actual_y", y)
                targetJson(outcome)?.let { json -> put("target", json) }
                put("method", outcome.method)
            }
            val name = targetDisplayName(outcome) ?: "the element"
            if (!outcome.ok) return@guard gestureFailure(if (longPress) "Long press on $name" else "Tap on $name", outcome.mayHaveActed, data)
            if (x != null && y != null) addRipple(x, y, longPress)
            ToolResult.ok(if (longPress) "Long-pressed $name." else "Tapped $name.", data)
        }
    }

    private fun elementFailure(code: String, message: String): ToolResult =
        ToolResult.failure(message, buildJsonObject { put("error_code", code) })

    override suspend fun tapText(text: String, exact: Boolean, index: Int): ToolResult = guard {
        val target = text.trim()
        if (target.isEmpty()) {
            return@guard ToolResult.failure("No text was provided to tap.")
        }
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val denied = foregroundDenied(service.foreground(), "tapText")
        if (denied != null) return@guard denied

        val safeIndex = index.coerceAtLeast(0)
        val outcome = service.tapByTextOutcome(target, exact, safeIndex)
        if (outcome == null) {
            return@guard ToolResult.failure(
                "No tappable element with text \"$target\" was found" +
                    (if (safeIndex > 0) " at index $safeIndex." else ".")
            )
        }
        val geometry = screenGeometry()
        val hasActual = outcome.actualX >= 0 && outcome.actualY >= 0
        val actualNormX = if (hasActual) toNormalized(outcome.actualX, geometry.widthPx) else null
        val actualNormY = if (hasActual) toNormalized(outcome.actualY, geometry.heightPx) else null
        if (actualNormX != null && actualNormY != null) {
            addRipple(actualNormX, actualNormY, longPress = false)
        }
        val data = buildJsonObject {
            put("index", safeIndex)
            if (actualNormX != null) put("actual_x", actualNormX)
            if (actualNormY != null) put("actual_y", actualNormY)
            put("snapped", outcome.snapped)
            targetJson(outcome)?.let { put("target", it) }
            put("method", outcome.method)
        }
        if (outcome.ok) {
            ToolResult.ok("Tapped \"$target\".", data)
        } else {
            gestureFailure("Tap on \"$target\"", outcome.mayHaveActed, data)
        }
    }

    override suspend fun drawAnnotation(
        kind: String,
        x: Int,
        y: Int,
        x2: Int?,
        y2: Int?,
        w: Int?,
        h: Int?,
        label: String?,
    ): ToolResult = guard {
        val normalizedKind = kind.trim().uppercase(Locale.ROOT)
        if (normalizedKind !in ANNOTATION_KINDS) {
            return@guard ToolResult.failure(
                "Unsupported annotation kind \"$kind\". Use BOX, CIRCLE, ARROW, or TEXT."
            )
        }
        val sink = annotations ?: return@guard ToolResult.failure(MSG_OVERLAY_UNAVAILABLE)

        val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_LABEL_CHARS)
        val nx = x.coerceIn(0, 1000)
        val ny = y.coerceIn(0, 1000)

        val shape: InkShape = when (normalizedKind) {
            "BOX" -> {
                val bw = (w ?: DEFAULT_BOX_W).coerceIn(MIN_SHAPE_SIZE, 1000)
                val bh = (h ?: DEFAULT_BOX_H).coerceIn(MIN_SHAPE_SIZE, 1000)
                InkShape.Box(nx.toFloat(), ny.toFloat(), bw.toFloat(), bh.toFloat(), cleanLabel)
            }
            "CIRCLE" -> {
                // Tool schema defines w as the circle's diameter (default 200); InkShape.Circle
                // takes a radius, so halve it here.
                val diameter = (w ?: DEFAULT_CIRCLE_DIAMETER).coerceIn(MIN_SHAPE_SIZE, MAX_CIRCLE_DIAMETER)
                InkShape.Circle(nx.toFloat(), ny.toFloat(), diameter / 2f, cleanLabel)
            }
            "ARROW" -> {
                var ex = clampArrowEnd(x2, nx)
                val ey = clampArrowEnd(y2, ny)
                if (ex == nx && ey == ny) {
                    ex = nudgeArrowEnd(nx)
                }
                InkShape.Arrow(nx.toFloat(), ny.toFloat(), ex.toFloat(), ey.toFloat(), cleanLabel)
            }
            else -> { // TEXT
                if (cleanLabel == null) {
                    return@guard ToolResult.failure(
                        "A non-empty label is required for TEXT annotations."
                    )
                }
                InkShape.TextLabel(nx.toFloat(), ny.toFloat(), cleanLabel)
            }
        }
        sink.addInk(shape)
        ToolResult.ok("Added $normalizedKind annotation.")
    }

    override suspend fun clearAnnotations(): ToolResult = guard {
        val sink = annotations ?: return@guard ToolResult.failure(MSG_OVERLAY_UNAVAILABLE)
        sink.clearInk()
        ToolResult.ok("Cleared annotations.")
    }

    // ---------------------------------------------------------------------------------------
    // Internal helpers
    // ---------------------------------------------------------------------------------------

    private suspend fun guard(block: suspend () -> ToolResult): ToolResult =
        try {
            block()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            // May have been thrown after the effect, so callers must not read this as "nothing happened".
            ToolResult.failure(
                "Unexpected error: ${t.message ?: t.javaClass.simpleName}",
                buildJsonObject { put("error_code", "INTERNAL_ERROR") },
            )
        }

    /** A gesture that Android refused did nothing; one it took but did not confirm may have worked. */
    private fun gestureFailure(
        action: String,
        mayHaveActed: Boolean,
        data: JsonObject = buildJsonObject { },
    ): ToolResult =
        if (mayHaveActed) {
            unconfirmed("$action was sent but not confirmed. It may have worked. Check the screen before repeating it.", data)
        } else {
            ToolResult.failure("$action could not be dispatched.", data)
        }

    /**
     * Failure after an action was handed to Android. An action can report false after a timeout,
     * so the screen may have changed all the same.
     */
    private fun unconfirmed(message: String, data: JsonObject = buildJsonObject { }): ToolResult =
        ToolResult.failure(message, JsonObject(data + ("may_have_executed" to JsonPrimitive(true))))

    /** Returns the accessibility service only when a bound instance exists and is connected. */
    private fun connectedService(): AgentAccessibilityService? {
        val service = try {
            accessibility()
        } catch (_: Throwable) {
            null
        } ?: return null
        val connected = try {
            AgentAccessibilityService.isConnected()
        } catch (_: Throwable) {
            false
        }
        return if (connected) service else null
    }

    /** Returns a failure result when safety denies [action] in what is in front, or null. */
    private fun foregroundDenied(foreground: ForegroundState, action: String): ToolResult? {
        val decision = safety.checkForeground(foreground, action)
        return if (decision is SafetyPolicy.Decision.Deny) ToolResult.failure(decision.reason) else null
    }

    /**
     * [foregroundDenied] plus the app under each normalized point, because in split screen a
     * gesture can land in a protected app that is visible but not active.
     */
    private fun pointDenied(
        service: AgentAccessibilityService,
        action: String,
        vararg points: Pair<Int, Int>,
    ): ToolResult? {
        val entries = service.windowEntries()
        foregroundDenied(service.foreground(entries), action)?.let { return it }
        val geometry = screenGeometry()
        for ((x, y) in points) {
            val under = ForegroundResolver.windowAt(
                entries,
                toPixel(x, geometry.widthPx),
                toPixel(y, geometry.heightPx),
            )
            val decision = safety.checkAction(under?.packageName, action)
            if (decision is SafetyPolicy.Decision.Deny) return ToolResult.failure(decision.reason)
        }
        return null
    }

    private fun toPixel(norm: Int, sizePx: Int): Int {
        val safeSize = sizePx.coerceAtLeast(1)
        val scaled = ((norm.coerceIn(0, 1000) / 1000.0) * safeSize).roundToInt()
        return scaled.coerceIn(0, safeSize - 1)
    }

    private fun toNormalized(px: Int, sizePx: Int): Int {
        val safeSize = sizePx.coerceAtLeast(1)
        val scaled = (px.toDouble() / safeSize.toDouble()) * 1000.0
        return scaled.roundToInt().coerceIn(0, 1000)
    }

    /** Converts a dp snapping tolerance to pixels using resources density, clamped 24..96px. */
    private fun snapTolerancePx(geometry: ScreenController.ScreenGeometry, dp: Float): Int {
        val density = try {
            val d = context.resources.displayMetrics.density
            if (d.isFinite() && d > 0f) d else geometry.densityDpi / 160f
        } catch (_: Throwable) {
            geometry.densityDpi / 160f
        }
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val raw = safeDensity * dp
        val rounded = if (raw.isFinite()) raw.roundToInt() else DEFAULT_SNAP_TOLERANCE_PX
        return rounded.coerceIn(MIN_SNAP_TOLERANCE_PX, MAX_SNAP_TOLERANCE_PX)
    }

    private fun tapOutcomeData(
        outcome: TapOutcome,
        requestedNormX: Int,
        requestedNormY: Int,
        actualNormX: Int,
        actualNormY: Int,
        durationMs: Long? = null,
    ): JsonObject = buildJsonObject {
        // Keep requested x/y for backwards compatibility and also report requested_*/actual_*.
        put("x", requestedNormX)
        put("y", requestedNormY)
        put("requested_x", requestedNormX)
        put("requested_y", requestedNormY)
        put("actual_x", actualNormX)
        put("actual_y", actualNormY)
        put("snapped", outcome.snapped)
        targetJson(outcome)?.let { put("target", it) }
        put("method", outcome.method)
        if (durationMs != null) put("durationMs", durationMs)
    }

    /** Model-facing label/class of the snapped target, e.g. `'Send'` or `Button`. */
    private fun targetDisplayName(outcome: TapOutcome): String? {
        val label = UiTree.capLabel(outcome.label, MAX_TARGET_LABEL_CHARS).ifBlank { null }
        if (label != null) return "'$label'"
        return simpleClass(outcome)?.let { UiTree.capLabel(it, MAX_TARGET_LABEL_CHARS) }
    }

    private fun simpleClass(outcome: TapOutcome): String? =
        outcome.className?.substringAfterLast('.')?.takeIf { it.isNotBlank() }

    /** Structured target `{label, class}` with masked/capped text and a simple class name. */
    private fun targetJson(outcome: TapOutcome): JsonObject? {
        if (!outcome.snapped) return null
        val label = UiTree.capLabel(outcome.label, MAX_TARGET_LABEL_CHARS).ifBlank { null }
        val cls = simpleClass(outcome)?.let { UiTree.capLabel(it, MAX_TARGET_LABEL_CHARS) }
        if (label == null && cls == null) return null
        return buildJsonObject {
            put("label", label ?: "")
            put("class", cls ?: "")
        }
    }

    /** Adds a tap/long-press ripple using 0..1000 normalized floats per the InkShape contract. */
    private fun addRipple(xNorm: Int, yNorm: Int, longPress: Boolean) {
        val sink = annotations ?: return
        try {
            sink.addInk(
                InkShape.Ripple(
                    xNorm.coerceIn(0, 1000).toFloat(),
                    yNorm.coerceIn(0, 1000).toFloat(),
                    longPress,
                )
            )
        } catch (_: Exception) {
            // Overlay failures must never break a control action.
        }
    }

    private fun isFocusedPassword(service: AgentAccessibilityService): Boolean {
        try {
            if (service.isFocusedNodePassword()) return true
        } catch (_: Throwable) {
            // Fall back to standard API inspection below.
        }
        val focused = findFocusedInputNode(service) ?: return false
        return try {
            focused.isPassword
        } catch (_: Throwable) {
            false
        } finally {
            recycleQuietly(focused)
        }
    }

    /** Presses IME enter on the focused input node (API 30+); caller owns nothing. */
    private fun performEnter(service: AgentAccessibilityService, send: EffectSender): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        try {
            if (service.performImeEnter(send)) return true
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            // Fall back to direct node action below.
        }
        val focused = findFocusedInputNode(service) ?: return false
        return try {
            send { focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            false
        } finally {
            recycleQuietly(focused)
        }
    }

    /** Finds the focused input node; the caller owns (and should recycle) the returned node. */
    private fun findFocusedInputNode(service: AgentAccessibilityService): AccessibilityNodeInfo? {
        try {
            val direct = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (direct != null) return direct
        } catch (_: Throwable) {
            // Fall through to root-based lookup.
        }
        try {
            val fromRoot = service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (fromRoot != null) return fromRoot
        } catch (_: Throwable) {
            // Fall through to refreshRoot().
        }
        var freshRoot: AccessibilityNodeInfo? = null
        return try {
            freshRoot = service.refreshRoot()
            freshRoot?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: Throwable) {
            null
        } finally {
            recycleQuietly(freshRoot)
        }
    }

    @Suppress("DEPRECATION")
    private fun recycleQuietly(node: AccessibilityNodeInfo?) {
        if (node == null) return
        try {
            node.recycle()
        } catch (_: Throwable) {
        }
    }

    private suspend fun copyToClipboard(text: String, send: EffectSender): Boolean =
        withContext(Dispatchers.Main.immediate) {
            try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (clipboard == null) {
                    false
                } else {
                    // Reaches no app; the paste after it is checked.
                    send.handOver { clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text)) }
                    true
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                false
            }
        }

    private fun clampArrowEnd(value: Int?, start: Int): Int {
        val raw = value ?: if (start <= 850) start + 150 else start - 150
        return raw.coerceIn(0, 1000)
    }

    private fun nudgeArrowEnd(value: Int): Int =
        if (value <= 500) (value + 150).coerceAtMost(1000) else (value - 150).coerceAtLeast(0)

    companion object {
        const val MSG_ACCESSIBILITY_DISABLED =
            "Accessibility service is not enabled. Ask the user to enable DroidDive in " +
                "Settings > Accessibility."
        const val MSG_OVERLAY_UNAVAILABLE = "Overlay not available"

        private const val CLIP_LABEL = "droiddive"
        private const val MAX_WAIT_MS = 5000L
        // Aligned with AgentAccessibilityService gesture clamping so responses report reality.
        private const val MIN_LONG_PRESS_MS = 300L
        private const val MAX_LONG_PRESS_MS = 2000L
        private const val LONG_PRESS_TOLERANCE_DP = 24f
        private const val MIN_SNAP_TOLERANCE_PX = 24
        private const val MAX_SNAP_TOLERANCE_PX = 96
        private const val DEFAULT_SNAP_TOLERANCE_PX = 28
        private const val MAX_TARGET_LABEL_CHARS = 80
        private const val MIN_SWIPE_MS = 80L
        private const val MAX_SWIPE_MS = 2000L
        private const val SCROLL_DURATION_MS = 300L
        private const val MIN_SCROLL_DISTANCE = 100
        private const val MAX_SCROLL_DISTANCE = 900
        private const val MIN_TREE_ELEMENTS = 5
        private const val MAX_TREE_ELEMENTS = 80
        private const val MIN_SHAPE_SIZE = 10
        private const val MAX_CIRCLE_DIAMETER = 1000
        private const val DEFAULT_BOX_W = 200
        private const val DEFAULT_BOX_H = 120
        private const val DEFAULT_CIRCLE_DIAMETER = 200
        private const val MAX_LABEL_CHARS = 200

        private val SCROLL_DIRECTIONS = setOf("up", "down", "left", "right")
        private val ANNOTATION_KINDS = setOf("BOX", "CIRCLE", "ARROW", "TEXT")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
