package dev.droiddive.android.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.math.roundToInt
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Result of a smart tap/long-press attempt. Coordinates are full-display pixels.
 * [actualX]/[actualY] are the real hit point (snapped control center or clamped requested point);
 * [method] is one of click_node, long_click_node, gesture_center, gesture_raw (or a failure tag).
 */
data class TapOutcome(
    val ok: Boolean,
    val actualX: Int,
    val actualY: Int,
    val requestedX: Int,
    val requestedY: Int,
    val snapped: Boolean,
    val label: String?,
    val className: String?,
    val viewId: String?,
    val method: String,
    /** Not [ok], but Android had taken the gesture, so it may have had an effect. */
    val mayHaveActed: Boolean = false,
)

/** [hidesText] means the field looks empty but something inside it has text. */
data class FocusedField(
    val text: String,
    val hidesText: Boolean,
    val windowId: Int,
    val className: String?,
    val viewId: String?,
)

/**
 * DroidDive's accessibility service: the only component that can observe and operate other apps.
 *
 * Threading: gesture dispatch is posted to the main looper and awaited with
 * [suspendCancellableCoroutine]. Node traversal runs on the calling thread and never caches
 * [AccessibilityNodeInfo] instances.
 *
 * Ownership: nodes returned by [findNodeByText] and [refreshRoot] are owned by the caller and
 * should be recycled on API < 33 when no longer needed. Nodes passed *into* the service are never
 * recycled by the service. Internal traversals recycle every node they own.
 */
class AgentAccessibilityService : AccessibilityService() {

    /** Owner of the last window event. A toast or keyboard can set it, so it is only a fallback. */
    @Volatile
    private var lastEventPackage: String? = null

    /**
     * Package that currently takes input, read from the live window list. This makes calls to the
     * system, so do not read it on the main thread.
     */
    val foregroundPackage: String?
        get() = foreground().let { it.surfacePackage ?: it.appPackage }

    /** UI change events seen by this service. */
    internal val uiChanges = UiChangeTracker(SystemClock::elapsedRealtime)

    @Volatile
    private var keyboardPackage: String? = null
    private val stopContentEvents = Runnable { setContentEvents(false) }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val safetyPolicy = SafetyPolicy()

    override fun onServiceConnected() {
        super.onServiceConnected()
        current = this
        contentEventsOn = false
        try {
            val info = serviceInfo ?: AccessibilityServiceInfo()
            info.eventTypes = BASE_EVENTS
            info.flags = info.flags or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            info.notificationTimeout = 100L
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            serviceInfo = info
        } catch (_: Throwable) {
            // Keep the XML-configured service info if the update fails.
        }
        val rootPkg = readRootPackage()
        if (!rootPkg.isNullOrBlank()) lastEventPackage = rootPkg
    }

    /** Runs on the main thread for every event: only reads fields of the event, no system calls. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (pkg != null) lastEventPackage = pkg
                if (pkg != packageName) uiChanges.record(newWindow = pkg != keyboardPackage)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                // Android sends no package here, so our own HUD coming or going counts too.
                if (pkg != null) lastEventPackage = pkg
                if (isRealWindowChange(event)) uiChanges.record(newWindow = false)
            }
            // The clock and our own captions change all the time and say nothing about an action.
            else -> if (pkg != packageName && pkg != SYSTEM_UI_PACKAGE) uiChanges.record(newWindow = false)
        }
    }

    private fun isRealWindowChange(event: AccessibilityEvent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return true
        val real = AccessibilityEvent.WINDOWS_CHANGE_ADDED or
            AccessibilityEvent.WINDOWS_CHANGE_REMOVED or
            AccessibilityEvent.WINDOWS_CHANGE_ACTIVE
        return event.windowChanges and real != 0
    }

    /**
     * Turns on content-change events for the next minute; repeated calls extend the time. A live
     * session marks every frame, so they stay on for the session and go off after it ends.
     */
    internal fun listenForContentChanges() {
        if (current !== this) return
        mainHandler.removeCallbacks(stopContentEvents)
        mainHandler.postDelayed(stopContentEvents, CONTENT_EVENTS_LEASE_MS)
        setContentEvents(true)
    }

    @Synchronized
    private fun setContentEvents(on: Boolean) {
        if (on == contentEventsOn) return
        val ok = try {
            val info = serviceInfo
            if (info == null) {
                false
            } else {
                info.eventTypes = if (on) BASE_EVENTS or CONTENT_EVENTS else BASE_EVENTS
                serviceInfo = info
                true
            }
        } catch (_: Exception) {
            false
        }
        if (!ok) return
        contentEventsOn = on
        uiChanges.setListening(on)
        if (on) keyboardPackage = readKeyboardPackage()
    }

    private var contentEventsOn = false

    private fun readKeyboardPackage(): String? =
        try {
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.let { ComponentName.unflattenFromString(it)?.packageName }
        } catch (_: Exception) {
            null
        }

    override fun onInterrupt() {
        // Gesture cancellations are reported through GestureResultCallback.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (current === this) current = null
        lastEventPackage = null
        mainHandler.removeCallbacks(stopContentEvents)
        uiChanges.setListening(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (current === this) current = null
        lastEventPackage = null
        mainHandler.removeCallbacks(stopContentEvents)
        uiChanges.setListening(false)
        super.onDestroy()
    }

    // ---------------------------------------------------------------------------------------------
    // Gestures
    // ---------------------------------------------------------------------------------------------

    /** Taps at pixel coordinates. Returns true once the gesture completed. */
    suspend fun tap(xPx: Float, yPx: Float): Boolean {
        val point = clampPoint(xPx, yPx) ?: return false
        return dispatchStroke(point.x, point.y, singlePointPath(point.x, point.y), TAP_DURATION_MS) == GestureResult.DONE
    }

    /** Long-presses at pixel coordinates. Duration is clamped to 300..2000 ms. */
    suspend fun longPress(xPx: Float, yPx: Float, durationMs: Long = 700L): Boolean {
        val point = clampPoint(xPx, yPx) ?: return false
        val duration = durationMs.coerceIn(300L, 2000L)
        return dispatchStroke(point.x, point.y, singlePointPath(point.x, point.y), duration) == GestureResult.DONE
    }

    /** Swipes between two pixel points. Duration is clamped to 80..2000 ms. */
    suspend fun swipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 350L,
    ): GestureResult {
        val start = clampPoint(x1, y1) ?: return GestureResult.REFUSED
        val end = clampPoint(x2, y2) ?: return GestureResult.REFUSED
        val duration = durationMs.coerceIn(80L, 2000L)
        val path = Path().apply {
            moveTo(start.x, start.y)
            if (start.x != end.x || start.y != end.y) lineTo(end.x, end.y)
        }
        return dispatchStroke(start.x, start.y, path, duration)
    }

    // ---------------------------------------------------------------------------------------------
    // Smart tap (accessibility-aware snapping)
    // ---------------------------------------------------------------------------------------------

    private data class Candidate(val info: AccessibilityNodeInfo, val snap: SnapNode)

    /**
     * Taps or long-presses near (xPx, yPx), snapping to the best interactive accessibility control
     * within [tolerancePx] when one is available.
     *
     * - Tap: a clickable target uses ACTION_CLICK (`click_node`), falling back to a gesture at the
     *   target's visible-rect center (`gesture_center`). Checkable/editable-only targets go straight
     *   to the center gesture. ACTION_CLICK on an editable focuses it; if the action fails, the
     *   center gesture still focuses it. Never taps elsewhere after a snap.
     * - Long press: dispatches a gesture at the target center for the requested duration
     *   (`gesture_center`); only if Android refuses that gesture and the target is long-clickable does it try
     *   ACTION_LONG_CLICK (`long_click_node`), because ACTION_LONG_CLICK ignores duration.
     * - No candidate: raw gesture at the clamped request (`gesture_raw`, `snapped=false`).
     *
     * Never throws (except coroutine cancellation) and recycles all collected nodes.
     */
    suspend fun smartTap(
        xPx: Float,
        yPx: Float,
        tolerancePx: Float,
        longPress: Boolean = false,
        durationMs: Long = 700L,
    ): TapOutcome {
        val send = effectSender()
        val safeDuration = durationMs.coerceIn(MIN_LONG_PRESS_MS, MAX_LONG_PRESS_MS)
        val requested = clampIntPoint(xPx, yPx)
            ?: return TapOutcome(
                ok = false,
                actualX = 0,
                actualY = 0,
                requestedX = 0,
                requestedY = 0,
                snapped = false,
                label = null,
                className = null,
                viewId = null,
                method = METHOD_INVALID,
            )
        if (current !== this) {
            return TapOutcome(
                ok = false,
                actualX = requested.x,
                actualY = requested.y,
                requestedX = requested.x,
                requestedY = requested.y,
                snapped = false,
                label = null,
                className = null,
                viewId = null,
                method = METHOD_UNAVAILABLE,
            )
        }

        var candidates: List<Candidate> = emptyList()
        try {
            candidates = try {
                collectSmartTapCandidates()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                emptyList()
            }
            val tolerance = if (tolerancePx.isFinite()) {
                tolerancePx.roundToInt().coerceAtLeast(0)
            } else {
                0
            }
            val choice = try {
                TapSnapper.chooseTarget(
                    xPx = requested.x,
                    yPx = requested.y,
                    nodes = candidates.map { it.snap },
                    tolerancePx = tolerance,
                    longPress = longPress,
                )
            } catch (_: Throwable) {
                null
            }

            val candidate = choice?.let { candidates.getOrNull(it.node.index) }
            if (choice != null && candidate != null) {
                val center = clampIntPoint(choice.centerX.toFloat(), choice.centerY.toFloat())
                    ?: Point(choice.centerX, choice.centerY)
                val label = choice.node.label
                val className = choice.node.className
                val viewId = choice.node.viewId
                send.touching(TouchTarget(label, className, viewId))

                if (!longPress) {
                    val clicked = try {
                        tryClickChosen(candidate.info, send)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        false
                    }
                    if (clicked) {
                        return TapOutcome(
                            ok = true,
                            actualX = center.x,
                            actualY = center.y,
                            requestedX = requested.x,
                            requestedY = requested.y,
                            snapped = true,
                            label = label,
                            className = className,
                            viewId = viewId,
                            method = METHOD_CLICK_NODE,
                        )
                    }
                    val gesture = try {
                        dispatchStroke(
                            center.x.toFloat(),
                            center.y.toFloat(),
                            singlePointPath(center.x.toFloat(), center.y.toFloat()),
                            TAP_DURATION_MS,
                        )
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        GestureResult.REFUSED
                    }
                    return TapOutcome(
                        ok = gesture == GestureResult.DONE,
                        actualX = center.x,
                        actualY = center.y,
                        requestedX = requested.x,
                        requestedY = requested.y,
                        snapped = true,
                        label = label,
                        className = className,
                        viewId = viewId,
                        method = METHOD_GESTURE_CENTER,
                        mayHaveActed = gesture == GestureResult.UNCONFIRMED,
                    )
                }

                // Long press: honor duration with a center gesture first; ACTION_LONG_CLICK is
                // duration-less and only used as a fallback when the gesture is refused.
                val gesture = try {
                    dispatchStroke(
                        center.x.toFloat(),
                        center.y.toFloat(),
                        singlePointPath(center.x.toFloat(), center.y.toFloat()),
                        safeDuration,
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    GestureResult.REFUSED
                }
                // A gesture that may have worked must not be followed by a second long press.
                if (gesture != GestureResult.REFUSED) {
                    return TapOutcome(
                        ok = gesture == GestureResult.DONE,
                        actualX = center.x,
                        actualY = center.y,
                        requestedX = requested.x,
                        requestedY = requested.y,
                        snapped = true,
                        label = label,
                        className = className,
                        viewId = viewId,
                        method = METHOD_GESTURE_CENTER,
                        mayHaveActed = gesture == GestureResult.UNCONFIRMED,
                    )
                }
                val longClicked = try {
                    tryLongClickChosen(candidate.info, send)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    false
                }
                if (longClicked) {
                    return TapOutcome(
                        ok = true,
                        actualX = center.x,
                        actualY = center.y,
                        requestedX = requested.x,
                        requestedY = requested.y,
                        snapped = true,
                        label = label,
                        className = className,
                        viewId = viewId,
                        method = METHOD_LONG_CLICK_NODE,
                    )
                }
                return TapOutcome(
                    ok = false,
                    actualX = center.x,
                    actualY = center.y,
                    requestedX = requested.x,
                    requestedY = requested.y,
                    snapped = true,
                    label = label,
                    className = className,
                    viewId = viewId,
                    method = METHOD_GESTURE_CENTER,
                )
            }

            val gesture = try {
                dispatchStroke(
                    requested.x.toFloat(),
                    requested.y.toFloat(),
                    singlePointPath(requested.x.toFloat(), requested.y.toFloat()),
                    if (longPress) safeDuration else TAP_DURATION_MS,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                GestureResult.REFUSED
            }
            return TapOutcome(
                ok = gesture == GestureResult.DONE,
                actualX = requested.x,
                actualY = requested.y,
                requestedX = requested.x,
                requestedY = requested.y,
                snapped = false,
                label = null,
                className = null,
                viewId = null,
                method = METHOD_GESTURE_RAW,
                mayHaveActed = gesture == GestureResult.UNCONFIRMED,
            )
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            return TapOutcome(
                ok = false,
                actualX = requested.x,
                actualY = requested.y,
                requestedX = requested.x,
                requestedY = requested.y,
                snapped = false,
                label = null,
                className = null,
                viewId = null,
                method = METHOD_ERROR,
            )
        } finally {
            for (candidate in candidates) recycleQuietly(candidate.info)
        }
    }

    /** Thin wrapper around [performGlobalAction]; callers pass `GLOBAL_ACTION_*` constants. */
    fun globalAction(action: Int): Boolean {
        if (current !== this) return false
        return try {
            performGlobalAction(action)
        } catch (_: Throwable) {
            false
        }
    }

    private fun singlePointPath(x: Float, y: Float): Path = Path().apply { moveTo(x, y) }

    /**
     * Full-display size in pixels, unified with [AndroidScreenController.screenGeometry]:
     * WindowManager.currentWindowMetrics bounds on API 30+ (from the non-Activity service context),
     * then real-display metrics, then resources.displayMetrics.
     */
    @Suppress("DEPRECATION")
    fun displaySize(): Point {
        val appContext = applicationContext ?: this
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                val bounds = wm?.currentWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return Point(bounds.width(), bounds.height())
                }
            } catch (_: Throwable) {
            }
        }
        try {
            val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            if (display != null) {
                val real = DisplayMetrics()
                display.getRealMetrics(real)
                if (real.widthPixels > 0 && real.heightPixels > 0) {
                    return Point(real.widthPixels, real.heightPixels)
                }
            }
        } catch (_: Throwable) {
        }
        return try {
            val metrics = resources.displayMetrics
            if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                Point(metrics.widthPixels, metrics.heightPixels)
            } else {
                Point(0, 0)
            }
        } catch (_: Throwable) {
            Point(0, 0)
        }
    }

    private fun displayDensity(): Float = try {
        val density = resources.displayMetrics.density
        if (density.isFinite() && density > 0f) density else 1f
    } catch (_: Throwable) {
        1f
    }

    private fun screenSize(): Point? {
        val size = try {
            displaySize()
        } catch (_: Throwable) {
            Point(0, 0)
        }
        return if (size.x > 0 && size.y > 0) size else null
    }

    private fun clampPoint(x: Float, y: Float): PointF? {
        if (!x.isFinite() || !y.isFinite()) return null
        val size = screenSize() ?: return null
        val maxX = (size.x - 1).coerceAtLeast(0).toFloat()
        val maxY = (size.y - 1).coerceAtLeast(0).toFloat()
        return PointF(x.coerceIn(0f, maxX), y.coerceIn(0f, maxY))
    }

    private fun clampIntPoint(x: Float, y: Float): Point? {
        if (!x.isFinite() || !y.isFinite()) return null
        val size = screenSize() ?: return null
        val maxX = (size.x - 1).coerceAtLeast(0)
        val maxY = (size.y - 1).coerceAtLeast(0)
        val clampedX = x.coerceIn(0f, maxX.toFloat()).roundToInt().coerceIn(0, maxX)
        val clampedY = y.coerceIn(0f, maxY.toFloat()).roundToInt().coerceIn(0, maxY)
        return Point(clampedX, clampedY)
    }

    /** Sends one stroke that starts at ([startX], [startY]), unless our own HUD would take it. */
    private suspend fun dispatchStroke(startX: Float, startY: Float, path: Path, durationMs: Long): GestureResult {
        val send = effectSender()
        if (current !== this) return GestureResult.REFUSED
        val size = screenSize() ?: return GestureResult.REFUSED
        if (ForegroundResolver.ownPanelAt(windowEntries(), packageName, startX.toInt(), startY.toInt(), size.x, size.y)) {
            return GestureResult.REFUSED
        }
        val safeDuration = durationMs.coerceAtLeast(1L)
        send.onScreen()
        return suspendCancellableCoroutine { continuation ->
            var timeoutRunnable: Runnable? = null
            val watch = GestureWatch { result ->
                timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                if (continuation.isActive) continuation.resume(result)
            }

            val dispatchRunnable = Runnable {
                // Cancelled after this was posted but before the main thread got to it.
                if (watch.isFinished || !continuation.isActive) return@Runnable
                if (current !== this) {
                    watch.refused()
                    return@Runnable
                }
                try {
                    val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
                    val gesture = GestureDescription.Builder().addStroke(stroke).build()
                    val callback = object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) = watch.completed()

                        override fun onCancelled(gestureDescription: GestureDescription?) = watch.stopped()
                    }
                    // Only the hand-off is covered by the lock; waiting for the result is not.
                    val accepted = send.handOver {
                        watch.handingOver()
                        dispatchGesture(gesture, callback, mainHandler)
                    }
                    if (!accepted) watch.refused()
                } catch (withdrawn: CancellationException) {
                    watch.abandon()
                    timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (continuation.isActive) continuation.resumeWithException(withdrawn)
                } catch (_: Throwable) {
                    watch.stopped()
                }
            }

            val timeout = Runnable { watch.stopped() }
            timeoutRunnable = timeout
            mainHandler.postDelayed(timeout, safeDuration + GESTURE_TIMEOUT_GRACE_MS)
            if (Looper.myLooper() == Looper.getMainLooper()) {
                dispatchRunnable.run()
            } else {
                mainHandler.post(dispatchRunnable)
            }
            continuation.invokeOnCancellation {
                watch.abandon()
                mainHandler.removeCallbacks(dispatchRunnable)
                mainHandler.removeCallbacks(timeout)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Node lookup and actions
    // ---------------------------------------------------------------------------------------------

    /** Returns a fresh copy of the active window root; caller owns the returned node. */
    fun refreshRoot(): AccessibilityNodeInfo? {
        if (current !== this) return null
        return try {
            val roots = activeRoots()
            val first = roots.firstOrNull()
            for (i in 1 until roots.size) recycleQuietly(roots[i])
            first
        } catch (_: Throwable) {
            null
        }
    }

    /** What is in front right now, from the live window list. */
    /** Before Android 12 there is no such action; Back could reach the app instead. */
    fun closeNotificationShade() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
    }

    fun foreground(): ForegroundState = foreground(windowEntries())

    fun foreground(entries: List<WindowEntry>): ForegroundState {
        // Without a window list, the active root is still better evidence than the last event.
        val fallback = if (entries.isEmpty()) readRootPackage() ?: lastEventPackage else lastEventPackage
        return ForegroundResolver.resolve(entries, packageName, fallback)
    }

    /** Copies the current window list. Empty when the service is not connected. */
    fun windowEntries(): List<WindowEntry> {
        if (current !== this) return emptyList()
        val list = try {
            windows
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        val rect = Rect()
        val entries = ArrayList<WindowEntry>(list.size)
        for (window in list) {
            try {
                rect.setEmpty()
                window.getBoundsInScreen(rect)
                val root = window.root
                val pkg = root?.packageName?.toString()
                recycleQuietly(root)
                entries.add(
                    WindowEntry(
                        id = window.id,
                        kind = windowKind(window.type),
                        layer = window.layer,
                        active = window.isActive,
                        focused = window.isFocused,
                        packageName = pkg,
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom,
                    ),
                )
            } catch (_: Exception) {
                // The window closed while we were reading it.
            } finally {
                recycleWindowQuietly(window)
            }
        }
        return entries
    }

    private fun windowKind(type: Int): WindowKind =
        when (type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> WindowKind.APP
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> WindowKind.KEYBOARD
            AccessibilityWindowInfo.TYPE_SYSTEM -> WindowKind.SYSTEM
            else -> WindowKind.OTHER
        }

    /**
     * Copies the elements of the active window, then other app windows from the top down, then the
     * keyboard. Our own windows and those whose package [isExcluded] are left out. Null when nothing can be read.
     */
    fun captureUi(isExcluded: (String?) -> Boolean): UiCapture? {
        if (current !== this) return null
        val size = screenSize() ?: return null
        val kinds = HashMap<Int, WindowKind>()
        val others = ArrayList<Pair<WindowRoot, Int>>()
        val active = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        val activeId = active?.windowId ?: -1
        val list = try {
            windows
        } catch (_: Exception) {
            null
        }.orEmpty()
        for (window in list) {
            try {
                val kind = windowKind(window.type)
                kinds[window.id] = kind
                if (window.id == activeId) continue
                if (kind != WindowKind.APP && kind != WindowKind.KEYBOARD) continue
                val root = window.root ?: continue
                val pkg = root.packageName?.toString()
                if (pkg == packageName || isExcluded(pkg)) {
                    recycleQuietly(root)
                } else {
                    others.add(WindowRoot(root, kind, window.id) to window.layer)
                }
            } catch (_: Exception) {
                // The window closed while we were reading it.
            } finally {
                recycleWindowQuietly(window)
            }
        }
        val ordered = ArrayList<WindowRoot>(others.size + 1)
        if (active != null) {
            val activePackage = active.packageName?.toString()
            if (activePackage == packageName || isExcluded(activePackage)) {
                recycleQuietly(active)
            } else {
                ordered.add(WindowRoot(active, kinds[activeId] ?: WindowKind.APP, activeId))
            }
        }
        ordered.addAll(
            others
                .sortedWith(compareBy<Pair<WindowRoot, Int>> { it.first.kind == WindowKind.KEYBOARD }.thenByDescending { it.second })
                .map { it.first },
        )
        if (ordered.isEmpty()) return null
        return UiTree.capture(ordered, size.x, size.y)
    }

    /**
     * Taps or long-presses one captured element: its own click action (or that of a clickable
     * parent) first, then a gesture at its centre. Nothing is sent unless [isOnTop] says that the
     * element's window is the top one at that point.
     */
    suspend fun tapElementNode(
        node: AccessibilityNodeInfo,
        element: RawUiNode,
        label: String?,
        longPress: Boolean,
        isOnTop: (x: Int, y: Int) -> Boolean,
    ): TapOutcome {
        val size = screenSize()
        val rect = Rect(element.left, element.top, element.right, element.bottom)
        val visible = size != null && rect.intersect(0, 0, size.x, size.y)
        val x = if (visible) rect.centerX() else -1
        val y = if (visible) rect.centerY() else -1
        fun outcome(ok: Boolean, method: String) =
            TapOutcome(ok, x, y, x, y, snapped = true, label, element.className, element.viewId, method)

        if (current !== this) return outcome(false, METHOD_UNAVAILABLE)
        if (!visible || !isOnTop(x, y)) return outcome(false, METHOD_COVERED)
        val send = effectSender()
        send.touching(TouchTarget(label, element.className, element.viewId))
        if (!longPress && clickNode(node, send)) return outcome(true, METHOD_CLICK_NODE)
        val duration = if (longPress) DEFAULT_LONG_PRESS_MS else TAP_DURATION_MS
        when (dispatchStroke(x.toFloat(), y.toFloat(), singlePointPath(x.toFloat(), y.toFloat()), duration)) {
            GestureResult.DONE -> return outcome(true, METHOD_GESTURE_CENTER)
            GestureResult.UNCONFIRMED -> return outcome(false, METHOD_GESTURE_CENTER).copy(mayHaveActed = true)
            GestureResult.REFUSED -> Unit
        }
        if (longPress && tryLongClickChosen(node, send)) return outcome(true, METHOD_LONG_CLICK_NODE)
        return outcome(false, METHOD_GESTURE_CENTER)
    }

    /**
     * Breadth-first search for a visible node whose text or contentDescription matches [text].
     * [index] is zero-based among matches. Password node text is ignored for matching.
     * The returned node is owned by the caller.
     */
    fun findNodeByText(text: String, exact: Boolean = false, index: Int = 0): AccessibilityNodeInfo? {
        if (current !== this) return null
        if (text.isBlank() || index < 0) return null
        val roots = activeRoots()
        if (roots.isEmpty()) return null
        var matchIndex = 0
        return bfsFind(roots) { node ->
            val isPassword = isPasswordNode(node)
            val nodeText = if (isPassword) {
                null
            } else {
                try {
                    node.text?.toString()
                } catch (_: Throwable) {
                    null
                }
            }
            val nodeDesc = try {
                node.contentDescription?.toString()
            } catch (_: Throwable) {
                null
            }
            val matches = UiTree.matches(nodeText, text, exact) || UiTree.matches(nodeDesc, text, exact)
            if (!matches) {
                false
            } else if (matchIndex == index) {
                true
            } else {
                matchIndex++
                false
            }
        }
    }

    /**
     * Performs ACTION_CLICK on [node] if clickable, otherwise on its nearest clickable ancestor.
     * Never falls back to a gesture; use [tapNode] for that.
     */
    fun clickNode(node: AccessibilityNodeInfo, send: EffectSender): Boolean {
        if (current !== this) return false
        val initialVisible = try {
            node.isVisibleToUser
        } catch (_: Throwable) {
            false
        }
        if (!initialVisible) return false

        var candidate: AccessibilityNodeInfo? = node
        var owned = false
        var depth = 0
        try {
            while (candidate != null && depth <= MAX_PARENT_DEPTH) {
                val currentCandidate = candidate
                val clickable = try {
                    currentCandidate.isClickable
                } catch (_: Throwable) {
                    false
                }
                val enabled = try {
                    currentCandidate.isEnabled
                } catch (_: Throwable) {
                    true
                }
                val visible = try {
                    currentCandidate.isVisibleToUser
                } catch (_: Throwable) {
                    false
                }
                if (clickable && enabled && visible) {
                    val performed = try {
                        send { currentCandidate.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        false
                    }
                    if (performed) return true
                }
                val parent = try {
                    currentCandidate.parent
                } catch (_: Throwable) {
                    null
                }
                if (owned) recycleQuietly(currentCandidate)
                candidate = parent
                owned = true
                depth++
            }
            return false
        } finally {
            if (owned) recycleQuietly(candidate)
        }
    }

    /**
     * Tries [clickNode] and, when no clickable node/ancestor succeeds, dispatches a tap gesture
     * at the center of the node's bounds. Does not recycle [node].
     */
    suspend fun tapNode(node: AccessibilityNodeInfo): Boolean {
        if (current !== this) return false
        val visible = try {
            node.isVisibleToUser
        } catch (_: Throwable) {
            false
        }
        if (!visible) return false
        if (clickNode(node, effectSender())) return true
        val rect = Rect()
        val hasBounds = try {
            node.getBoundsInScreen(rect)
            !rect.isEmpty
        } catch (_: Throwable) {
            false
        }
        if (!hasBounds) return false
        return tap(rect.exactCenterX(), rect.exactCenterY())
    }

    /** Finds a node by text and taps it (ACTION_CLICK or center tap fallback). */
    suspend fun tapByText(text: String, exact: Boolean = false, index: Int = 0): Boolean =
        tapByTextOutcome(text, exact, index)?.ok == true

    /**
     * Finds a node by text and taps it, returning a [TapOutcome] with the actual center pixel
     * coordinates, masked label and action method so the caller can ripple the real hit point.
     * Returns null when no matching visible node exists.
     */
    suspend fun tapByTextOutcome(
        text: String,
        exact: Boolean = false,
        index: Int = 0,
    ): TapOutcome? {
        val node = findNodeByText(text, exact, index) ?: return null
        try {
            val visible = try {
                node.isVisibleToUser
            } catch (_: Throwable) {
                false
            }
            val isPassword = isPasswordNode(node)
            val rawText = try {
                node.text?.toString()
            } catch (_: Throwable) {
                null
            }
            val rawDesc = try {
                node.contentDescription?.toString()
            } catch (_: Throwable) {
                null
            }
            val label = if (isPassword) {
                "[password]"
            } else {
                UiTree.capLabel(rawText?.takeIf { it.isNotBlank() } ?: rawDesc).ifBlank { null }
            }
            val className = try {
                node.className?.toString()
            } catch (_: Throwable) {
                null
            }
            val viewId = try {
                node.viewIdResourceName
            } catch (_: Throwable) {
                null
            }
            if (!visible) {
                return TapOutcome(
                    ok = false,
                    actualX = -1,
                    actualY = -1,
                    requestedX = -1,
                    requestedY = -1,
                    snapped = true,
                    label = label,
                    className = className,
                    viewId = viewId,
                    method = METHOD_GESTURE_CENTER,
                )
            }
            val rect = Rect()
            val hasBounds = try {
                node.getBoundsInScreen(rect)
                rect.right > rect.left && rect.bottom > rect.top
            } catch (_: Throwable) {
                false
            }
            val center = if (hasBounds) {
                val snap = SnapNode(left = rect.left, top = rect.top, right = rect.right, bottom = rect.bottom)
                clampIntPoint(TapSnapper.centerX(snap).toFloat(), TapSnapper.centerY(snap).toFloat())
            } else {
                null
            }
            if (center == null) {
                return TapOutcome(
                    ok = false,
                    actualX = -1,
                    actualY = -1,
                    requestedX = -1,
                    requestedY = -1,
                    snapped = true,
                    label = label,
                    className = className,
                    viewId = viewId,
                    method = METHOD_GESTURE_CENTER,
                )
            }
            effectSender().touching(TouchTarget(label, className, viewId))
            val clicked = try {
                clickNode(node, effectSender())
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                false
            }
            if (clicked) {
                return TapOutcome(
                    ok = true,
                    actualX = center.x,
                    actualY = center.y,
                    requestedX = center.x,
                    requestedY = center.y,
                    snapped = true,
                    label = label,
                    className = className,
                    viewId = viewId,
                    method = METHOD_CLICK_NODE,
                )
            }
            val gesture = try {
                dispatchStroke(
                    center.x.toFloat(),
                    center.y.toFloat(),
                    singlePointPath(center.x.toFloat(), center.y.toFloat()),
                    TAP_DURATION_MS,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                GestureResult.REFUSED
            }
            return TapOutcome(
                ok = gesture == GestureResult.DONE,
                actualX = center.x,
                actualY = center.y,
                requestedX = center.x,
                requestedY = center.y,
                snapped = true,
                label = label,
                className = className,
                viewId = viewId,
                method = METHOD_GESTURE_CENTER,
                mayHaveActed = gesture == GestureResult.UNCONFIRMED,
            )
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            return TapOutcome(
                ok = false,
                actualX = -1,
                actualY = -1,
                requestedX = -1,
                requestedY = -1,
                snapped = true,
                label = null,
                className = null,
                viewId = null,
                method = METHOD_GESTURE_CENTER,
            )
        } finally {
            recycleQuietly(node)
        }
    }

    /** The focused editable field, or null when there is none or it is a password field. */
    fun focusedField(): FocusedField? {
        if (current !== this) return null
        val node = findFocusedEditableNode() ?: return null
        return try {
            val text = fieldText(node)
            FocusedField(
                text = text,
                hidesText = text.isEmpty() && !node.isShowingHintText && hasTextBelow(node),
                windowId = node.windowId,
                className = node.className?.toString(),
                viewId = node.viewIdResourceName,
            )
        } catch (_: Exception) {
            null
        } finally {
            recycleQuietly(node)
        }
    }

    private fun fieldText(node: AccessibilityNodeInfo): String =
        if (node.isShowingHintText) "" else node.text?.toString().orEmpty()

    /** Some web editors keep their text in child nodes only. When unsure, assume there is text. */
    private fun hasTextBelow(field: AccessibilityNodeInfo): Boolean {
        val children = ArrayList<AccessibilityNodeInfo>()
        for (i in 0 until field.childCount) field.getChild(i)?.let { children.add(it) }
        if (children.isEmpty()) return field.childCount > 0
        val match = bfsFind(children) { !it.text.isNullOrBlank() || !it.contentDescription.isNullOrBlank() }
        recycleQuietly(match)
        return match != null
    }

    /**
     * Sets the focused field to exactly [text]. Returns false when no editable field has focus,
     * when it is a password field, when its content is no longer [expected], or when the app
     * refuses.
     */
    fun setTextOnFocusedNode(text: String, expected: String?, send: EffectSender): Boolean =
        onFocusedField { node ->
            if (expected != null && fieldText(node) != expected) return@onFocusedField false
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            // Retry once in case the explicit focus action perturbed state.
            val ok = send { node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) } ||
                send { node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }
            if (ok) select(node, text.length, text.length)
            ok
        }

    /**
     * Pastes the clipboard into the focused field, over all of its text when [replace] is set and
     * after it otherwise. Callers set the clipboard first and should not read it back.
     */
    fun pasteIntoFocusedNode(replace: Boolean, send: EffectSender): Boolean =
        onFocusedField { node ->
            val length = fieldText(node).length
            val placed = length == 0 || send { select(node, if (replace) 0 else length, length) }
            // Pasting at an unknown cursor position would mix old and new text.
            if (!placed) return@onFocusedField false
            send { node.performAction(AccessibilityNodeInfo.ACTION_PASTE) }
        }

    private fun select(node: AccessibilityNodeInfo, start: Int, end: Int): Boolean {
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
    }

    private inline fun onFocusedField(block: (AccessibilityNodeInfo) -> Boolean): Boolean {
        if (current !== this) return false
        val node = findFocusedEditableNode() ?: return false
        return try {
            if (!node.isEditable || isPasswordNode(node)) {
                false
            } else {
                // Focus is best effort; the action itself can still succeed.
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                block(node)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            false
        } finally {
            recycleQuietly(node)
        }
    }

    /**
     * Presses the IME enter/action key on the focused editable node via ACTION_IME_ENTER.
     * Requires API 30+; returns false on older versions or when no editable node is focused.
     */
    fun performImeEnter(send: EffectSender): Boolean {
        if (current !== this) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val node = findFocusedNode(allowPassword = true) ?: return false
        return try {
            val editable = try {
                node.isEditable
            } catch (_: Throwable) {
                false
            }
            if (!editable) return false
            send { node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            false
        } finally {
            recycleQuietly(node)
        }
    }

    /** True when the currently focused editable node is a password field. */
    fun isFocusedNodePassword(): Boolean {
        if (current !== this) return false
        val node = findFocusedNode(allowPassword = true) ?: return false
        return try {
            isPasswordNode(node)
        } finally {
            recycleQuietly(node)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Internal traversal helpers
    // ---------------------------------------------------------------------------------------------

    /**
     * Returns the active window root, or roots of all interactive windows when the active root
     * is unavailable. Returned roots are owned by the caller.
     */
    private fun activeRoots(): List<AccessibilityNodeInfo> {
        val roots = ArrayList<AccessibilityNodeInfo>(2)
        try {
            val root = rootInActiveWindow
            if (root != null) {
                roots.add(root)
                return roots
            }
        } catch (_: Throwable) {
        }
        try {
            val windowList = windows
            if (windowList != null) {
                for (window in windowList) {
                    try {
                        val root = window.root
                        if (root != null) roots.add(root)
                    } catch (_: Throwable) {
                    } finally {
                        recycleWindowQuietly(window)
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return roots
    }

    private fun findFocusedEditableNode(): AccessibilityNodeInfo? = findFocusedNode(allowPassword = false)

    /**
     * Finds the focused editable node. When [allowPassword] is false, password fields are treated
     * as not found (used by text-setting paths for safety).
     */
    private fun findFocusedNode(allowPassword: Boolean): AccessibilityNodeInfo? {
        val roots = activeRoots()
        if (roots.isEmpty()) return null
        for (root in roots) {
            val focus = try {
                root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            } catch (_: Throwable) {
                null
            }
            if (focus != null) {
                for (r in roots) {
                    if (r !== focus) recycleQuietly(r)
                }
                val editable = try {
                    focus.isEditable
                } catch (_: Throwable) {
                    false
                }
                if (!editable || (!allowPassword && isPasswordNode(focus))) {
                    recycleQuietly(focus)
                    return null
                }
                return focus
            }
        }
        // Fallback: some apps do not report findFocus(FOCUS_INPUT); scan for a focused editor.
        return bfsFind(roots) { node ->
            val focused = try {
                node.isFocused
            } catch (_: Throwable) {
                false
            }
            if (!focused) {
                false
            } else {
                val editable = try {
                    node.isEditable
                } catch (_: Throwable) {
                    false
                }
                editable && (allowPassword || !isPasswordNode(node))
            }
        }
    }

    /**
     * Bounded BFS over [initialRoots]. Takes ownership of all roots and every visited node,
     * recycling everything except the returned match (if any).
     */
    private fun bfsFind(
        initialRoots: List<AccessibilityNodeInfo>,
        maxNodes: Int = MAX_BFS_NODES,
        maxDepth: Int = MAX_BFS_DEPTH,
        isMatch: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (initialRoots.isEmpty()) return null
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        for (root in initialRoots) queue.add(root to 0)
        var visited = 0
        try {
            while (queue.isNotEmpty() && visited < maxNodes) {
                val (node, depth) = queue.removeFirst()
                visited++
                val visible = try {
                    node.isVisibleToUser
                } catch (_: Throwable) {
                    false
                }
                if (!visible) {
                    recycleQuietly(node)
                    continue
                }
                val matched = try {
                    isMatch(node)
                } catch (_: Throwable) {
                    false
                }
                if (matched) return node
                if (depth < maxDepth) {
                    var childCount = 0
                    try {
                        childCount = node.childCount
                    } catch (_: Throwable) {
                        childCount = 0
                    }
                    val limit = minOf(childCount, MAX_CHILDREN_PER_NODE)
                    for (i in 0 until limit) {
                        if (visited + queue.size >= maxNodes) break
                        val child = try {
                            node.getChild(i)
                        } catch (_: Throwable) {
                            null
                        }
                        if (child != null) queue.add(child to depth + 1)
                    }
                }
                recycleQuietly(node)
            }
        } finally {
            while (queue.isNotEmpty()) recycleQuietly(queue.removeFirst().first)
        }
        return null
    }

    private fun isPasswordNode(node: AccessibilityNodeInfo): Boolean {
        return try {
            node.isPassword
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Performs ACTION_CLICK only on the chosen node itself when it is clickable. Checkable or
     * editable controls that are not clickable are intentionally left to a center gesture so we
     * never activate a different parent control.
     */
    private fun tryClickChosen(node: AccessibilityNodeInfo, send: EffectSender): Boolean {
        if (current !== this) return false
        return try {
            val visible = node.isVisibleToUser
            val enabled = node.isEnabled
            val clickable = node.isClickable
            if (!visible || !enabled || !clickable) {
                false
            } else {
                send { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            false
        }
    }

    /** Performs ACTION_LONG_CLICK on the chosen node only when it is enabled/long-clickable. */
    private fun tryLongClickChosen(node: AccessibilityNodeInfo, send: EffectSender): Boolean {
        if (current !== this) return false
        return try {
            val visible = node.isVisibleToUser
            val enabled = node.isEnabled
            val longClickable = node.isLongClickable
            if (!visible || !enabled || !longClickable) {
                false
            } else {
                send { node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            false
        }
    }

    private fun isExcludedPackage(pkg: String?, ownPackage: String): Boolean {
        if (pkg.isNullOrBlank()) return false
        if (pkg == ownPackage) return true
        return try {
            safetyPolicy.isBlockedPackage(pkg)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Collects owned roots for smart tapping: the active root first, plus roots of application
     * and input-method windows (split-screen, dialogs, IME). Accessibility overlays, system
     * windows and split-screen dividers are skipped, as are our own package and packages blocked
     * by [SafetyPolicy]. Roots are returned owned by the caller.
     */
    private fun collectSmartTapRoots(): List<AccessibilityNodeInfo> {
        val roots = ArrayList<AccessibilityNodeInfo>(3)
        val seenWindowIds = HashSet<Int>()
        val ownPackage = packageName
        try {
            val root = rootInActiveWindow
            if (root != null) {
                val pkg = try {
                    root.packageName?.toString()
                } catch (_: Throwable) {
                    null
                }
                if (isExcludedPackage(pkg, ownPackage)) {
                    recycleQuietly(root)
                } else {
                    roots.add(root)
                    val windowId = try {
                        root.windowId
                    } catch (_: Throwable) {
                        -1
                    }
                    if (windowId >= 0) seenWindowIds.add(windowId)
                }
            }
        } catch (_: Throwable) {
        }
        try {
            val windowList = windows
            if (windowList != null) {
                for (window in windowList) {
                    try {
                        val type = try {
                            window.type
                        } catch (_: Throwable) {
                            -1
                        }
                        if (type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                            type != AccessibilityWindowInfo.TYPE_INPUT_METHOD
                        ) {
                            continue
                        }
                        val windowId = try {
                            window.id
                        } catch (_: Throwable) {
                            -1
                        }
                        if (windowId >= 0 && !seenWindowIds.add(windowId)) continue
                        val root = try {
                            window.root
                        } catch (_: Throwable) {
                            null
                        } ?: continue
                        val pkg = try {
                            root.packageName?.toString()
                        } catch (_: Throwable) {
                            null
                        }
                        if (isExcludedPackage(pkg, ownPackage)) {
                            recycleQuietly(root)
                        } else {
                            roots.add(root)
                        }
                    } catch (_: Throwable) {
                    } finally {
                        recycleWindowQuietly(window)
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return roots
    }

    /**
     * Bounded BFS over eligible windows (<=1500 visited nodes, depth <=30), owning and recycling
     * every node except those kept as candidates (recycled by the caller after the action).
     * Candidates must be visible, enabled, interactive and have a non-empty visible rect
     * (bounds ∩ full display) with area between ~4dp² (at least 16px²) and 35% of display area.
     * Password labels are masked as "[password]".
     */
    private fun collectSmartTapCandidates(): List<Candidate> {
        val display = displaySize()
        if (display.x <= 0 || display.y <= 0) return emptyList()
        val roots = collectSmartTapRoots()
        if (roots.isEmpty()) return emptyList()
        val displayArea = display.x.toLong() * display.y.toLong()
        val maxArea = (displayArea.toDouble() * MAX_CANDIDATE_AREA_FRACTION).toLong()
        val density = displayDensity().toDouble()
        val minArea = maxOf(
            MIN_CANDIDATE_AREA_PX,
            (MIN_CANDIDATE_SIDE_DP * MIN_CANDIDATE_SIDE_DP * density * density).toLong(),
        )
        val candidateBudget = MAX_SMART_TAP_CANDIDATES
        val visitedBudget = MAX_BFS_NODES
        val ownPackage = packageName
        val candidates = ArrayList<Candidate>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        for (root in roots) queue.add(root to 0)
        var visited = 0
        val rect = Rect()

        try {
            while (queue.isNotEmpty() && visited < visitedBudget && candidates.size < candidateBudget) {
                val (node, depth) = queue.removeFirst()
                visited++
                var keep = false
                try {
                    val visible = try {
                        node.isVisibleToUser
                    } catch (_: Throwable) {
                        false
                    }
                    if (!visible) continue

                    val clickable = try { node.isClickable } catch (_: Throwable) { false }
                    val longClickable = try { node.isLongClickable } catch (_: Throwable) { false }
                    val editable = try { node.isEditable } catch (_: Throwable) { false }
                    val checkable = try { node.isCheckable } catch (_: Throwable) { false }
                    val interactive = clickable || longClickable || editable || checkable
                    val enabled = try { node.isEnabled } catch (_: Throwable) { false }
                    val pkg = try { node.packageName?.toString() } catch (_: Throwable) { null }

                    if (interactive && enabled && !isExcludedPackage(pkg, ownPackage)) {
                        rect.setEmpty()
                        val hasBounds = try {
                            node.getBoundsInScreen(rect)
                            rect.intersect(0, 0, display.x, display.y)
                        } catch (_: Throwable) {
                            false
                        }
                        if (hasBounds) {
                            val width = rect.right.toLong() - rect.left.toLong()
                            val height = rect.bottom.toLong() - rect.top.toLong()
                            val area = width * height
                            if (width > 0 && height > 0 && area >= minArea && area <= maxArea) {
                                val isPassword = isPasswordNode(node)
                                val rawText = try { node.text?.toString() } catch (_: Throwable) { null }
                                val rawDesc = try { node.contentDescription?.toString() } catch (_: Throwable) { null }
                                val label = if (isPassword) {
                                    "[password]"
                                } else {
                                    UiTree.capLabel(
                                        rawText?.takeIf { it.isNotBlank() } ?: rawDesc,
                                    ).ifBlank { null }
                                }
                                val className = try { node.className?.toString() } catch (_: Throwable) { null }
                                val viewId = try { node.viewIdResourceName } catch (_: Throwable) { null }
                                val index = candidates.size
                                val snap = SnapNode(
                                    left = rect.left,
                                    top = rect.top,
                                    right = rect.right,
                                    bottom = rect.bottom,
                                    label = label,
                                    className = className,
                                    viewId = viewId,
                                    clickable = clickable,
                                    longClickable = longClickable,
                                    editable = editable,
                                    checkable = checkable,
                                    enabled = enabled,
                                    visible = visible,
                                    index = index,
                                )
                                candidates.add(Candidate(node, snap))
                                keep = true
                            }
                        }
                    }

                    if (depth < MAX_BFS_DEPTH && candidates.size < candidateBudget) {
                        var childCount = 0
                        try {
                            childCount = node.childCount
                        } catch (_: Throwable) {
                            childCount = 0
                        }
                        val limit = minOf(childCount, MAX_CHILDREN_PER_NODE)
                        for (i in 0 until limit) {
                            if (visited + queue.size >= visitedBudget ||
                                candidates.size >= candidateBudget
                            ) {
                                break
                            }
                            val child = try {
                                node.getChild(i)
                            } catch (_: Throwable) {
                                null
                            }
                            if (child != null) queue.add(child to depth + 1)
                        }
                    }
                } finally {
                    if (!keep) recycleQuietly(node)
                }
            }
        } catch (t: Throwable) {
            for (candidate in candidates) recycleQuietly(candidate.info)
            while (queue.isNotEmpty()) recycleQuietly(queue.removeFirst().first)
            throw t
        } finally {
            while (queue.isNotEmpty()) recycleQuietly(queue.removeFirst().first)
        }
        return candidates
    }

    private fun readRootPackage(): String? {
        return try {
            val root = rootInActiveWindow
            if (root == null) {
                null
            } else {
                val pkg = try {
                    root.packageName?.toString()
                } catch (_: Throwable) {
                    null
                }
                recycleQuietly(root)
                pkg?.takeIf { it.isNotBlank() }
            }
        } catch (_: Throwable) {
            null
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

    @Suppress("DEPRECATION")
    private fun recycleWindowQuietly(window: AccessibilityWindowInfo?) {
        if (window == null) return
        try {
            window.recycle()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAP_DURATION_MS = 60L
        private const val GESTURE_TIMEOUT_GRACE_MS = 1200L
        private const val MIN_LONG_PRESS_MS = 300L
        private const val MAX_LONG_PRESS_MS = 2000L
        private const val MAX_BFS_NODES = 1500
        private const val MAX_BFS_DEPTH = 30
        private const val MAX_CHILDREN_PER_NODE = 200
        private const val MAX_PARENT_DEPTH = 16
        private const val MAX_SMART_TAP_CANDIDATES = 400
        private const val MIN_CANDIDATE_AREA_PX = 16L
        private const val MIN_CANDIDATE_SIDE_DP = 4.0
        private const val MAX_CANDIDATE_AREA_FRACTION = 0.35
        private const val METHOD_CLICK_NODE = "click_node"
        private const val METHOD_LONG_CLICK_NODE = "long_click_node"
        private const val METHOD_GESTURE_CENTER = "gesture_center"
        private const val METHOD_GESTURE_RAW = "gesture_raw"
        private const val METHOD_INVALID = "invalid"
        private const val METHOD_UNAVAILABLE = "unavailable"
        private const val METHOD_ERROR = "error"
        internal const val METHOD_COVERED = "covered"
        private const val DEFAULT_LONG_PRESS_MS = 700L
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val CONTENT_EVENTS_LEASE_MS = 60_000L
        private const val BASE_EVENTS =
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED
        private const val CONTENT_EVENTS =
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED or
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED

        @Volatile
        private var current: AgentAccessibilityService? = null

        /** True once the system has bound this service instance. */
        fun isConnected(): Boolean = current != null

        /** Bound service instance, or null when accessibility is off/disconnected. */
        fun instance(): AgentAccessibilityService? = current

        /**
         * True when DroidDive's accessibility service is enabled, checked against both
         * [AccessibilityManager.getEnabledAccessibilityServiceList] and the
         * [Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES] setting.
         */
        fun isEnabled(context: Context): Boolean {
            val appContext = context.applicationContext ?: context
            return try {
                val expected = ComponentName(appContext.packageName, AgentAccessibilityService::class.java.name)
                val manager = appContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                val enabledServices: List<AccessibilityServiceInfo>? =
                    manager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                if (enabledServices != null && enabledServices.any { matchesServiceId(it.id, expected) }) {
                    return true
                }
                val raw = Settings.Secure.getString(
                    appContext.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
                if (!raw.isNullOrBlank()) {
                    for (entry in raw.split(':')) {
                        val trimmed = entry.trim()
                        if (trimmed.isNotEmpty() && matchesServiceId(trimmed, expected)) return true
                    }
                }
                false
            } catch (_: Throwable) {
                false
            }
        }

        private fun matchesServiceId(id: String?, expected: ComponentName): Boolean {
            if (id.isNullOrBlank()) return false
            val trimmed = id.trim()
            if (trimmed.equals(expected.flattenToString(), ignoreCase = true)) return true
            if (trimmed.equals(expected.flattenToShortString(), ignoreCase = true)) return true
            val component = ComponentName.unflattenFromString(trimmed) ?: return false
            return component.packageName == expected.packageName && component.className == expected.className
        }
    }
}
