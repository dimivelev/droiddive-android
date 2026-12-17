package dev.droiddive.android.control

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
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
 * - Mutating actions (tap, longPress, swipe, scroll, typeText, pressKey, tapText) run
 *   safety.checkAction(currentPackage, action) using the ScreenController method name as
 *   the action string; text input additionally runs safety.checkTextInput(pkg, text, isPassword)
 *   where isPassword is read from the focused AccessibilityNodeInfo (FOCUS_INPUT).
 * - Password detection prefers the service helper and falls back to the standard
 *   AccessibilityService.findFocus(FOCUS_INPUT) API, defaulting to false when unavailable.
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
 * W07 API used (verified against AgentAccessibilityService.kt / UiTree.kt):
 *   foregroundPackage (property), rootPackage(): String?, refreshRoot(): AccessibilityNodeInfo?,
 *   tap(Float, Float): Boolean, longPress(Float, Float, Long): Boolean,
 *   swipe(Float, Float, Float, Float, Long): Boolean, globalAction(Int): Boolean,
 *   setTextOnFocusedNode(String): Boolean, pasteIntoFocusedNode(): Boolean,
 *   performImeEnter(): Boolean, isFocusedNodePassword(): Boolean,
 *   smartTap(Float, Float, Float, Boolean, Long): TapOutcome,
 *   tapByTextOutcome(String, Boolean, Int): TapOutcome?,
 *   UiTree.collect(root, maxElements, interactiveOnly, screenWidth, screenHeight)
 *   (takes ownership of root) and UiTree.toJson(nodes): JsonArray.
 * W09 contract: InkShape.Box/Circle/Arrow/TextLabel/Ripple normalized 0..1000 floats.
 * W13 contract: SafetyPolicy.Decision.Deny(reason).
 */
class AndroidScreenController(
    private val context: Context,
    private val accessibility: () -> AgentAccessibilityService? = { AgentAccessibilityService.instance() },
    private val annotations: AnnotationSink? = null,
    private val safety: SafetyPolicy = SafetyPolicy(),
    private val launcher: AppLauncher = AppLauncher(context),
) : ScreenController {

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
        val denied = actionDenied(currentPackage(service), "tap")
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
            val message = if (outcome.snapped) {
                val name = targetDisplayName(outcome)
                if (name != null) {
                    "Tap on $name could not be dispatched."
                } else {
                    "Tap on the snapped control could not be dispatched."
                }
            } else {
                "Tap at ($nx, $ny) could not be dispatched."
            }
            ToolResult.failure(message, data)
        }
    }

    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ToolResult = guard {
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val denied = actionDenied(currentPackage(service), "longPress")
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
            val message = if (outcome.snapped) {
                val name = targetDisplayName(outcome)
                if (name != null) {
                    "Long press on $name could not be dispatched."
                } else {
                    "Long press on the snapped control could not be dispatched."
                }
            } else {
                "Long press at ($nx, $ny) could not be dispatched."
            }
            ToolResult.failure(message, data)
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
        val denied = actionDenied(currentPackage(service), "swipe")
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
        val ok = service.swipe(
            toPixel(nx1, geometry.widthPx).toFloat(),
            toPixel(ny1, geometry.heightPx).toFloat(),
            toPixel(nx2, geometry.widthPx).toFloat(),
            toPixel(ny2, geometry.heightPx).toFloat(),
            duration,
        )
        if (ok) {
            ToolResult.ok("Swiped from ($nx1, $ny1) to ($nx2, $ny2).")
        } else {
            ToolResult.failure("Swipe from ($nx1, $ny1) to ($nx2, $ny2) could not be dispatched.")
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
        val denied = actionDenied(currentPackage(service), "scroll")
        if (denied != null) return@guard denied

        val dist = distance.coerceIn(MIN_SCROLL_DISTANCE, MAX_SCROLL_DISTANCE)
        val half = dist / 2
        val anchorX = (x ?: 500).coerceIn(0, 1000)
        val anchorY = (y ?: 500).coerceIn(0, 1000)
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

        val geometry = screenGeometry()
        val ok = service.swipe(
            toPixel(startX, geometry.widthPx).toFloat(),
            toPixel(startY, geometry.heightPx).toFloat(),
            toPixel(endX, geometry.widthPx).toFloat(),
            toPixel(endY, geometry.heightPx).toFloat(),
            SCROLL_DURATION_MS,
        )
        if (!ok) {
            return@guard ToolResult.failure("Scroll $dir could not be dispatched.")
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
     * Types [text] into the focused editable node. [clearExisting] is accepted for API parity:
     * ACTION_SET_TEXT replaces existing field content regardless, so no extra clearing is needed.
     */
    override suspend fun typeText(text: String, submit: Boolean, clearExisting: Boolean): ToolResult = guard {
        if (text.isEmpty()) {
            return@guard ToolResult.failure("No text was provided to type.")
        }
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val pkg = currentPackage(service)
        val denied = actionDenied(pkg, "typeText")
        if (denied != null) return@guard denied

        val isPasswordField = isFocusedPassword(service)
        val textDecision = safety.checkTextInput(pkg, text, isPasswordField)
        if (textDecision is SafetyPolicy.Decision.Deny) {
            return@guard ToolResult.failure(textDecision.reason)
        }

        val setOk = try {
            service.setTextOnFocusedNode(text)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            false
        }

        val viaPaste: Boolean
        val entered: Boolean
        if (setOk) {
            viaPaste = false
            entered = true
        } else if (isPasswordField) {
            // Never stage text for a password field on the clipboard: the service refuses
            // password nodes anyway, and staging would leak the secret to the clipboard.
            return@guard ToolResult.failure(
                "Could not type text: password fields are not supported by the accessibility service."
            )
        } else {
            viaPaste = true
            if (!copyToClipboard(text)) {
                return@guard ToolResult.failure(
                    "Could not type text: no focused editable field and clipboard was unavailable."
                )
            }
            entered = try {
                service.pasteIntoFocusedNode()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                false
            }
        }
        if (!entered) {
            return@guard ToolResult.failure(
                "Could not type text: no focused editable field accepted the input."
            )
        }

        var submitted = false
        if (submit) {
            submitted = performEnter(service)
            if (!submitted) {
                return@guard ToolResult.failure(
                    "Text was entered, but submitting (IME enter) failed.",
                    buildJsonObject {
                        put("entered", true)
                        put("submitted", false)
                        put("viaPaste", viaPaste)
                    },
                )
            }
        }

        ToolResult.ok(
            buildString {
                append("Typed text")
                if (viaPaste) append(" via paste")
                if (submit) append(" and submitted")
                append(".")
            },
            buildJsonObject {
                put("submitted", submitted)
                put("viaPaste", viaPaste)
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
        val denied = actionDenied(currentPackage(service), "pressKey")
        if (denied != null) return@guard denied

        val globalAction: Int? = when (normalized) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents", "recent_apps", "overview" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications", "notification" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "quicksettings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> null
        }
        if (globalAction != null) {
            val performed = service.globalAction(globalAction)
            return@guard if (performed) {
                ToolResult.ok("Pressed $normalized.", buildJsonObject { put("key", normalized) })
            } else {
                ToolResult.failure("Could not perform global action \"$normalized\".")
            }
        }

        if (normalized == "enter" || normalized == "ime_enter") {
            val ok = performEnter(service)
            return@guard if (ok) {
                ToolResult.ok("Pressed enter.", buildJsonObject { put("key", "enter") })
            } else {
                ToolResult.failure("Could not press enter: no focused text field accepted the IME action.")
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
        val outcome = launcher.openApp(cleaned)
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
        val outcome = launcher.openUrl(cleaned)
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
        // refreshRoot() returns a fresh copy owned by the caller; UiTree.collect recycles it.
        val root = service.refreshRoot()
            ?: return@guard ToolResult.failure("No active window is available to inspect.")
        val rootPkg = try {
            root.packageName?.toString()
        } catch (_: Throwable) {
            null
        }
        val pkg = rootPkg ?: currentPackage(service) ?: ""
        val denied = actionDenied(pkg, "getUiTree")
        if (denied != null) {
            // UiTree.collect would normally take ownership and recycle the root; do it here too.
            runCatching { root.recycle() }
            return@guard denied
        }
        val geometry = screenGeometry()
        val nodes = UiTree.collect(
            root,
            limit,
            interactiveOnly,
            screenWidth = geometry.widthPx,
            screenHeight = geometry.heightPx,
        )
        val nodesJson = UiTree.toJson(nodes)
        ToolResult.ok(
            "Captured ${nodes.size} UI nodes.",
            buildJsonObject {
                put("package", pkg)
                put("nodes", nodesJson)
            },
        )
    }

    override suspend fun tapText(text: String, exact: Boolean, index: Int): ToolResult = guard {
        val target = text.trim()
        if (target.isEmpty()) {
            return@guard ToolResult.failure("No text was provided to tap.")
        }
        val service = connectedService() ?: return@guard ToolResult.failure(MSG_ACCESSIBILITY_DISABLED)
        val denied = actionDenied(currentPackage(service), "tapText")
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
            ToolResult.failure("Element with text \"$target\" was found but could not be tapped.", data)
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
            ToolResult.failure("Unexpected error: ${t.message ?: t.javaClass.simpleName}")
        }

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

    private fun currentPackage(service: AgentAccessibilityService): String? =
        try {
            service.foregroundPackage ?: service.rootPackage()
        } catch (_: Throwable) {
            null
        }

    /** Returns a failure result when safety denies [action], or null when allowed. */
    private fun actionDenied(packageName: String?, action: String): ToolResult? {
        if (safety.strict && packageName.isNullOrBlank()) {
            return ToolResult.failure(
                "DroidDive couldn't verify which app is on screen, so it won't $action. " +
                    "Bring the app to the foreground and try again.",
            )
        }
        val decision = safety.checkAction(packageName, action)
        return if (decision is SafetyPolicy.Decision.Deny) ToolResult.failure(decision.reason) else null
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
    private fun performEnter(service: AgentAccessibilityService): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        try {
            if (service.performImeEnter()) return true
        } catch (_: Throwable) {
            // Fall back to direct node action below.
        }
        val focused = findFocusedInputNode(service) ?: return false
        return try {
            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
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

    private suspend fun copyToClipboard(text: String): Boolean =
        withContext(Dispatchers.Main.immediate) {
            try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (clipboard == null) {
                    false
                } else {
                    clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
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
