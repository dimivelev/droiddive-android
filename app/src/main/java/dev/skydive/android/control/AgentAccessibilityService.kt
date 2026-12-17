package dev.skydive.android.control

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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Skydive's accessibility service: the only component that can observe and operate other apps.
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

    /**
     * Package of the most recent foreground window, tracked from accessibility events with
     * `rootInActiveWindow` as a fallback. Read by the screen controller for safety checks.
     */
    @Volatile
    var foregroundPackage: String? = null
        private set

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        current = this
        try {
            val info = serviceInfo ?: AccessibilityServiceInfo()
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED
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
        if (!rootPkg.isNullOrBlank()) foregroundPackage = rootPkg
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                val pkg = try {
                    event.packageName?.toString()
                } catch (_: Throwable) {
                    null
                }
                if (!pkg.isNullOrBlank()) {
                    foregroundPackage = pkg
                } else {
                    val rootPkg = readRootPackage()
                    if (!rootPkg.isNullOrBlank()) foregroundPackage = rootPkg
                }
            }
        }
    }

    override fun onInterrupt() {
        // Gesture cancellations are reported through GestureResultCallback.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (current === this) current = null
        foregroundPackage = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (current === this) current = null
        foregroundPackage = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------------------------------------
    // Gestures
    // ---------------------------------------------------------------------------------------------

    /** Taps at pixel coordinates. Returns true once the gesture completed. */
    suspend fun tap(xPx: Float, yPx: Float): Boolean {
        val point = clampPoint(xPx, yPx) ?: return false
        return dispatchStroke(singlePointPath(point.x, point.y), TAP_DURATION_MS)
    }

    /** Long-presses at pixel coordinates. Duration is clamped to 300..2000 ms. */
    suspend fun longPress(xPx: Float, yPx: Float, durationMs: Long = 700L): Boolean {
        val point = clampPoint(xPx, yPx) ?: return false
        val duration = durationMs.coerceIn(300L, 2000L)
        return dispatchStroke(singlePointPath(point.x, point.y), duration)
    }

    /** Swipes between two pixel points. Duration is clamped to 80..2000 ms. */
    suspend fun swipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 350L,
    ): Boolean {
        val start = clampPoint(x1, y1) ?: return false
        val end = clampPoint(x2, y2) ?: return false
        val duration = durationMs.coerceIn(80L, 2000L)
        val path = Path().apply {
            moveTo(start.x, start.y)
            if (start.x != end.x || start.y != end.y) lineTo(end.x, end.y)
        }
        return dispatchStroke(path, duration)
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

    private fun screenSize(): Point? {
        return try {
            val dm = resources.displayMetrics
            if (dm.widthPixels > 0 && dm.heightPixels > 0) Point(dm.widthPixels, dm.heightPixels) else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun clampPoint(x: Float, y: Float): PointF? {
        if (!x.isFinite() || !y.isFinite()) return null
        val size = screenSize() ?: return null
        val maxX = (size.x - 1).coerceAtLeast(0).toFloat()
        val maxY = (size.y - 1).coerceAtLeast(0).toFloat()
        return PointF(x.coerceIn(0f, maxX), y.coerceIn(0f, maxY))
    }

    private suspend fun dispatchStroke(path: Path, durationMs: Long): Boolean {
        if (current !== this) return false
        val safeDuration = durationMs.coerceAtLeast(1L)
        return suspendCancellableCoroutine { continuation ->
            val resumed = AtomicBoolean(false)
            var timeoutRunnable: Runnable? = null

            fun finish(result: Boolean) {
                if (resumed.compareAndSet(false, true)) {
                    timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (continuation.isActive) continuation.resume(result)
                }
            }

            val dispatchRunnable = Runnable {
                if (current !== this) {
                    finish(false)
                    return@Runnable
                }
                val dispatched = try {
                    val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
                    val gesture = GestureDescription.Builder().addStroke(stroke).build()
                    dispatchGesture(
                        gesture,
                        object : AccessibilityService.GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                finish(true)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                finish(false)
                            }
                        },
                        mainHandler,
                    )
                } catch (_: Throwable) {
                    false
                }
                if (!dispatched) finish(false)
            }

            val timeout = Runnable { finish(false) }
            timeoutRunnable = timeout
            mainHandler.postDelayed(timeout, safeDuration + GESTURE_TIMEOUT_GRACE_MS)
            if (Looper.myLooper() == Looper.getMainLooper()) {
                dispatchRunnable.run()
            } else {
                mainHandler.post(dispatchRunnable)
            }
            continuation.invokeOnCancellation {
                resumed.set(true)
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

    /** Package of the active root window, falling back to the last tracked foreground package. */
    fun rootPackage(): String? {
        if (current !== this) return null
        val roots = activeRoots()
        var result: String? = null
        for (root in roots) {
            val pkg = try {
                root.packageName?.toString()
            } catch (_: Throwable) {
                null
            }
            recycleQuietly(root)
            if (result == null && !pkg.isNullOrBlank()) result = pkg
        }
        return result ?: foregroundPackage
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
    fun clickNode(node: AccessibilityNodeInfo): Boolean {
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
                        currentCandidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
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
        if (clickNode(node)) return true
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
    suspend fun tapByText(text: String, exact: Boolean = false, index: Int = 0): Boolean {
        val node = findNodeByText(text, exact, index) ?: return false
        return try {
            tapNode(node)
        } finally {
            recycleQuietly(node)
        }
    }

    /**
     * Sets text on the currently focused editable node. Returns false when no editable node has
     * input focus, when the node is a password field, or when the action is rejected.
     */
    fun setTextOnFocusedNode(text: String): Boolean {
        if (current !== this) return false
        val node = findFocusedEditableNode() ?: return false
        try {
            val editable = try {
                node.isEditable
            } catch (_: Throwable) {
                false
            }
            if (!editable || isPasswordNode(node)) return false
            try {
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            } catch (_: Throwable) {
                // Focus is best-effort; ACTION_SET_TEXT can still succeed.
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = try {
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            } catch (_: Throwable) {
                false
            }
            if (ok) return true
            // Retry once in case the explicit focus action perturbed state.
            return try {
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            } catch (_: Throwable) {
                false
            }
        } finally {
            recycleQuietly(node)
        }
    }

    /**
     * Pastes the current clipboard into the focused editable node via ACTION_PASTE.
     * Callers set the clipboard beforehand and should not read it back.
     */
    fun pasteIntoFocusedNode(): Boolean {
        if (current !== this) return false
        val node = findFocusedEditableNode() ?: return false
        try {
            val editable = try {
                node.isEditable
            } catch (_: Throwable) {
                false
            }
            if (!editable || isPasswordNode(node)) return false
            try {
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            } catch (_: Throwable) {
            }
            return try {
                node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } catch (_: Throwable) {
                false
            }
        } finally {
            recycleQuietly(node)
        }
    }

    /**
     * Presses the IME enter/action key on the focused editable node via ACTION_IME_ENTER.
     * Requires API 30+; returns false on older versions or when no editable node is focused.
     */
    fun performImeEnter(): Boolean {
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
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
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
        private const val MAX_BFS_NODES = 1500
        private const val MAX_BFS_DEPTH = 30
        private const val MAX_CHILDREN_PER_NODE = 200
        private const val MAX_PARENT_DEPTH = 16

        @Volatile
        private var current: AgentAccessibilityService? = null

        /** True once the system has bound this service instance. */
        fun isConnected(): Boolean = current != null

        /** Bound service instance, or null when accessibility is off/disconnected. */
        fun instance(): AgentAccessibilityService? = current

        /**
         * True when Skydive's accessibility service is enabled, checked against both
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
