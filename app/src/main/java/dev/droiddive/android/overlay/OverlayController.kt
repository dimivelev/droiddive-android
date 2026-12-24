package dev.droiddive.android.overlay

import android.content.Context
import android.content.res.Resources
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import dev.droiddive.android.control.AnnotationSink
import dev.droiddive.android.runtime.AgentUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Owns the two `TYPE_APPLICATION_OVERLAY` windows used by DroidDive:
 *
 * 1. **Ink overlay** (added lazily by [showInk] / [addInk] / [addRipple]): full-screen,
 *    non-touchable, non-focusable canvas that draws annotations and tap ripples. Its window alpha
 *    is capped at **0.79** (Android 12+ blocks touch pass-through for non-touchable overlay windows
 *    with alpha > 0.8), so ink paints are deliberately bright and high-contrast.
 * 2. **HUD** ([showHud]): compact interactive pill window (`WRAP_CONTENT`), draggable within the
 *    system-bar / cutout safe area, always offering Mute, App, Expand and Stop.
 *
 * Threading: every public method may be called from any thread. Window operations run on the main
 * thread, executed synchronously (posted + `CountDownLatch`, executed inline when already on main)
 * so callers observe deterministic ordering.
 *
 * Capture support:
 * - [withInkHiddenIfNeeded] is the MediaProjection fallback: it hides ONLY the ink window, only
 *   when it actually has ink/ripples, runs the capture block on [Dispatchers.IO], and restores ink
 *   on `NonCancellable + Main.immediate`. The HUD is never hidden, so the floating pill never
 *   blinks at 1 Hz while capturing.
 * - [withOverlaysHidden] is kept for compatibility; it temporarily hides both HUD and ink (60ms
 *   settle) and therefore causes visible HUD blanking. Do not use it in the frame loop.
 *
 * Permission: if `Settings.canDrawOverlays` is false, operations no-op gracefully and visibility
 * flags remain false. `BadTokenException` / `SecurityException` / `IllegalStateException` from
 * `WindowManager.addView` are caught the same way.
 */
class OverlayController(
    context: Context,
    private val callbacks: Callbacks,
) : AnnotationSink {

    interface Callbacks {
        fun onToggleMute()

        fun onStop()

        fun onOpenApp()

        /** Must work without any model or network. */
        fun onStopTask()

        /** Goes on with a paused task. */
        fun onContinueTask()

        /** The user pressed a button of the card for [requestId]. */
        fun onCardAction(requestId: String, action: CardAction)
    }

    companion object {
        private const val TAG = "DroidDiveOverlay"

        /** Maximum persistent ink shapes cached by the controller (oldest dropped first). */
        const val MAX_INK_SHAPES: Int = 20

        /** Maximum window alpha for the ink overlay on Android 12+ (touch pass-through cap). */
        const val INK_WINDOW_ALPHA: Float = 0.79f

        /** Time overlays stay invisible before a capture runs (~3-4 frames at 60Hz). */
        const val OVERLAY_HIDE_SETTLE_MS: Long = 60L

        /** Time the ink-only overlay stays invisible before a MediaProjection capture (~2 frames). */
        const val INK_HIDE_SETTLE_MS: Long = 40L

        /** Time until a new image without the HUD has replaced any older one. */
        private const val HUD_SECURE_SETTLE_MS = 300L

        private const val HUD_WIDTH_DP = 336f
        private const val HUD_TOP_OFFSET_DP = 72f
        private const val SCREEN_BOUNDS_TTL_MS = 500L
        private const val MAX_MAIN_WAIT_MS = 2000L
    }

    private val appContext: Context = context.applicationContext ?: context
    private val windowContext: Context = createOverlayContext(appContext)
    private val windowManager: WindowManager = windowContext.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density: Float = appContext.resources.displayMetrics.density
    private val captureGate = Mutex()

    private fun dpInt(value: Float): Int = (value * density + 0.5f).toInt()

    // ---- Main-thread state ----
    private var destroyed: Boolean = false
    @Volatile
    private var hudShown: Boolean = false
    private var overlayAllowed: Boolean = true

    private var hudView: HudOverlayView? = null
    private var hudParams: WindowManager.LayoutParams? = null
    private var hudAdded: Boolean = false
    private var tempHiddenHud: Boolean = false
    private var hudX: Int = 0
    private var hudY: Int = 0
    private var hudWidth: Int = 0
    private var hudHeight: Int = 0
    private var hudHasPosition: Boolean = false
    private var hudUserMoved: Boolean = false

    private var inkView: InkOverlayView? = null
    private var inkParams: WindowManager.LayoutParams? = null
    private var inkAdded: Boolean = false
    private var inkShown: Boolean = false
    private var tempHiddenInk: Boolean = false
    private val inkShapes = ArrayList<InkShape>(MAX_INK_SHAPES)

    private var cachedState: AgentUiState = AgentUiState()

    private var cachedBounds: OverlayScreenBounds? = null
    private var cachedBoundsAtMs: Long = 0L

    // Wraps user callbacks so they always arrive on the main thread and never after destroy.
    private val uiCallbacks = object : Callbacks {
        override fun onToggleMute() = invokeCallback { callbacks.onToggleMute() }

        override fun onStop() = invokeCallback { callbacks.onStop() }

        override fun onOpenApp() = invokeCallback { callbacks.onOpenApp() }

        override fun onStopTask() = invokeCallback { callbacks.onStopTask() }

        override fun onContinueTask() = invokeCallback { callbacks.onContinueTask() }

        override fun onCardAction(requestId: String, action: CardAction) =
            invokeCallback { callbacks.onCardAction(requestId, action) }
    }

    private val hudHost = object : HudWindowHost {
        override fun screenBounds(): OverlayScreenBounds = screenBounds()

        override fun hudX(): Int = hudX

        override fun hudY(): Int = hudY

        override fun moveHudTo(x: Int, y: Int) {
            if (destroyed || !hudAdded) return
            val bounds = screenBounds()
            val (clampedX, clampedY) = clampHudPosition(x, y, bounds)
            if (clampedX == hudX && clampedY == hudY) return
            hudX = clampedX
            hudY = clampedY
            hudUserMoved = true
            val params = hudParams ?: return
            params.x = clampedX
            params.y = clampedY
            try {
                windowManager.updateViewLayout(hudView, params)
            } catch (_: IllegalArgumentException) {
                // View was detached concurrently; next show will re-add it.
            } catch (_: SecurityException) {
                overlayAllowed = false
            }
        }

        override fun onHudSizeChanged(width: Int, height: Int) {
            if (destroyed) return
            mainHandler.post {
                if (!destroyed && hudAdded) handleHudSizeChanged(width, height)
            }
        }

        override fun onHudConfigurationChanged() {
            if (destroyed) return
            mainHandler.post {
                if (!destroyed && hudAdded) handleHudConfigurationChanged()
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Public API — visibility
    // ---------------------------------------------------------------------------------------------

    /** True while the HUD is logically shown (temporary hiding for capture does not change this). */
    val isHudVisible: Boolean
        get() = hudShown

    /** Uptime at which the HUD window became secure; null while it can be recorded. Main thread writes. */
    @Volatile
    private var hudSecureSinceMs: Long? = null

    /**
     * True when Android leaves the HUD, with its captions and cards, out of screen recordings, and
     * images queued before that are gone.
     */
    val isHudUnrecordable: Boolean
        get() = hudSecureSinceMs?.let { SystemClock.uptimeMillis() - it >= HUD_SECURE_SETTLE_MS } ?: false

    /**
     * Blanks the HUD in screen recordings and screenshots, while the user still sees and uses it.
     * Returns once that has taken effect, or false if it is not possible.
     */
    suspend fun makeHudUnrecordable(): Boolean {
        if (isHudUnrecordable) return true
        runOnMain { setHudSecure(true) }
        if (hudSecureSinceMs == null) return false
        delay(HUD_SECURE_SETTLE_MS)
        return isHudUnrecordable
    }

    /** Ends [makeHudUnrecordable], so that the user can take screenshots with the HUD again. */
    fun makeHudRecordable() = runOnMain { setHudSecure(false) }

    private fun setHudSecure(secure: Boolean) {
        if (destroyed || secure == (hudSecureSinceMs != null)) return
        if (!secure) hudSecureSinceMs = null
        val params = hudParams
        if (hudAdded && params != null) {
            params.flags =
                if (secure) {
                    params.flags or WindowManager.LayoutParams.FLAG_SECURE
                } else {
                    params.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
                }
            try {
                windowManager.updateViewLayout(hudView, params)
            } catch (_: IllegalArgumentException) {
                return
            } catch (_: SecurityException) {
                return
            }
        }
        if (secure) hudSecureSinceMs = SystemClock.uptimeMillis()
    }

    /** Adds and shows the HUD window, rendering the most recently cached state. */
    fun showHud() {
        runOnMain {
            if (destroyed) return@runOnMain
            hudShown = true
            presentHudInternal()
        }
    }

    /** Hides the HUD but keeps its window attached (avoids re-add churn); use [removeAll] to detach. */
    fun hideHud() {
        runOnMain {
            hudShown = false
            if (!hudAdded) return@runOnMain
            // If capture is temporarily hiding overlays, the withOverlaysHidden finally block sets GONE.
            if (!tempHiddenHud) hudView?.visibility = View.GONE
        }
    }

    /** Ensures the click-through ink window exists and is visible. */
    fun showInk() {
        runOnMain {
            if (destroyed) return@runOnMain
            ensureInkShownInternal()
        }
    }

    /** Hides the ink window (visibility GONE) while keeping its content; use [removeAll] to detach. */
    fun hideInk() {
        runOnMain {
            inkShown = false
            if (!inkAdded) return@runOnMain
            if (!tempHiddenInk) inkView?.visibility = View.GONE
        }
    }

    /** Removes both overlay windows from the WindowManager and clears ink. Safe to call repeatedly. */
    fun removeAll() {
        runOnMain {
            removeAllInternal()
        }
    }

    /** Tears down all windows, callbacks and animations. The controller is unusable afterwards. */
    fun destroy() {
        runOnMain {
            if (destroyed) return@runOnMain
            removeAllInternal()
            destroyed = true
            hudView?.host = null
            hudView = null
            inkView = null
        }
        mainHandler.removeCallbacksAndMessages(null)
    }

    // ---------------------------------------------------------------------------------------------
    // Public API — content
    // ---------------------------------------------------------------------------------------------

    /**
     * Caches [state] and, if the HUD is currently shown, renders it. Never auto-shows a HUD that
     * was not requested with [showHud] (or that was hidden with [hideHud]).
     */
    fun render(state: AgentUiState) {
        runOnMain {
            cachedState = state
            if (destroyed) return@runOnMain
            if (!hudShown) return@runOnMain
            presentHudInternal()
        }
    }

    /**
     * Adds a persistent ink annotation or plays a transient [InkShape.Ripple]. Lazily adds the ink
     * overlay window if needed. Persistent shapes are capped at [MAX_INK_SHAPES].
     */
    override fun addInk(shape: InkShape) {
        runOnMain {
            if (destroyed) return@runOnMain
            if (shape is InkShape.Ripple) {
                if (!ensureInkShownInternal()) return@runOnMain
                inkView?.addRipple(shape)
                return@runOnMain
            }
            if (inkShapes.size >= MAX_INK_SHAPES) inkShapes.removeAt(0)
            inkShapes.add(shape)
            if (ensureInkShownInternal()) {
                inkView?.setShapes(inkShapes)
            }
        }
    }

    /** Removes all ink annotations and ripples from the ink overlay. */
    override fun clearInk() {
        runOnMain {
            inkShapes.clear()
            inkView?.clearAll()
        }
    }

    /** Plays a tap (or long-press) ripple at normalized coordinates, lazily showing the ink layer. */
    fun addRipple(xNorm: Float, yNorm: Float, longPress: Boolean = false) {
        val shape = InkShape.Ripple(
            x = InkGeometry.clampNorm(xNorm),
            y = InkGeometry.clampNorm(yNorm),
            longPress = longPress,
        )
        runOnMain {
            if (destroyed) return@runOnMain
            if (!ensureInkShownInternal()) return@runOnMain
            inkView?.addRipple(shape)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Public API — capture support
    // ---------------------------------------------------------------------------------------------

    /**
     * Compatibility capture helper: runs [block] on [Dispatchers.IO] while **both** overlay
     * windows (HUD and ink) are temporarily invisible so they cannot appear in MediaProjection
     * frames.
     *
     * The views are set `View.INVISIBLE` on the main thread, we wait [OVERLAY_HIDE_SETTLE_MS]
     * (60ms, ~2-4 frames) if anything was actually hidden, then run [block] on [Dispatchers.IO]
     * (frame conversion + JPEG encoding must never block the main thread), then restore only what
     * this call hid on `NonCancellable + Main.immediate` (user-hidden overlays stay hidden). If an
     * overlay is shown or hidden while [block] runs, the requested logical state wins on restore.
     * Overlapping capture calls are serialized by [captureGate].
     *
     * Prefer [withInkHiddenIfNeeded] for frame capture: hiding the HUD makes the pill visibly
     * blink at 1 Hz. Do not call this (or [withInkHiddenIfNeeded]) from inside [block].
     *
     * Caveat: the 60ms delay is a pragmatic frame-settle heuristic; a very slow device could
     * still produce one frame with stale overlay pixels.
     */
    suspend fun <T> withOverlaysHidden(block: suspend () -> T): T =
        captureGate.withLock {
            var hidHud = false
            var hidInk = false
            try {
                withContext(Dispatchers.Main.immediate) {
                    if (!destroyed) {
                        val hView = hudView
                        if (!tempHiddenHud && hudAdded && hudShown && hView != null && hView.visibility == View.VISIBLE) {
                            tempHiddenHud = true
                            hView.visibility = View.INVISIBLE
                            hidHud = true
                        }
                        val iView = inkView
                        if (!tempHiddenInk && inkAdded && inkShown && iView != null && iView.visibility == View.VISIBLE) {
                            tempHiddenInk = true
                            iView.visibility = View.INVISIBLE
                            hidInk = true
                        }
                        if (hidHud || hidInk) delay(OVERLAY_HIDE_SETTLE_MS)
                    }
                }
                withContext(Dispatchers.IO) { block() }
            } finally {
                if (hidHud || hidInk) {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        if (hidHud) {
                            tempHiddenHud = false
                            hudView?.let { view ->
                                view.visibility = if (!destroyed && hudAdded && hudShown) View.VISIBLE else View.GONE
                            }
                        }
                        if (hidInk) {
                            tempHiddenInk = false
                            inkView?.let { view ->
                                view.visibility = if (!destroyed && inkAdded && inkShown) View.VISIBLE else View.GONE
                            }
                        }
                    }
                }
            }
        }

    /**
     * Frame-capture helper that **never hides the HUD**. Used by the MediaProjection fallback
     * path so the floating pill stays visible in every captured frame (it cannot "blink").
     *
     * Behavior:
     * - Serialized with other capture calls via [captureGate].
     * - Ink is hidden (`View.INVISIBLE` on `Dispatchers.Main.immediate`) **only** when all of:
     *   controller not destroyed, ink window added and shown, not already temporarily hidden,
     *   view currently `VISIBLE`, and [InkOverlayView.hasVisibleContent] reports at least one
     *   persistent shape or non-expired ripple. In that case we wait [INK_HIDE_SETTLE_MS] (40ms,
     *   ~2 frames) so the compositor drops the ink layer before grabbing the frame.
     * - If there is no visible ink/ripple content, [block] runs immediately with no hide and no
     *   settle delay.
     * - [block] always runs on [Dispatchers.IO] (frame conversion + JPEG encoding must not block
     *   the main thread).
     * - When ink was hidden it is restored on `NonCancellable + Dispatchers.Main.immediate` in
     *   `finally`, even on cancellation or failure. If ink was shown/hidden while [block] ran, the
     *   requested logical state wins (visible only if still added + shown).
     *
     * Ripples are transient and keep aging on their wall-clock start timestamps; if one expires
     * while ink is hidden it simply is not drawn when ink returns.
     *
     * Do not call this (or [withOverlaysHidden]) from inside [block]: [captureGate] is a
     * non-reentrant mutex.
     */
    suspend fun <T> withInkHiddenIfNeeded(block: suspend () -> T): T =
        captureGate.withLock {
            var hidInk = false
            try {
                withContext(Dispatchers.Main.immediate) {
                    if (!destroyed) {
                        val view = inkView
                        if (!tempHiddenInk &&
                            inkAdded &&
                            inkShown &&
                            view != null &&
                            view.visibility == View.VISIBLE &&
                            view.hasVisibleContent()
                        ) {
                            tempHiddenInk = true
                            view.visibility = View.INVISIBLE
                            hidInk = true
                            delay(INK_HIDE_SETTLE_MS)
                        }
                    }
                }
                withContext(Dispatchers.IO) { block() }
            } finally {
                if (hidInk) {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        tempHiddenInk = false
                        inkView?.let { view ->
                            view.visibility = if (!destroyed && inkAdded && inkShown) View.VISIBLE else View.GONE
                        }
                    }
                }
            }
        }

    // ---------------------------------------------------------------------------------------------
    // HUD internals (main thread)
    // ---------------------------------------------------------------------------------------------

    private fun ensureHudView(): HudOverlayView {
        hudView?.let { return it }
        val view = HudOverlayView(windowContext, uiCallbacks)
        view.host = hudHost
        hudView = view
        return view
    }

    private fun presentHudInternal() {
        if (destroyed) return
        val view = ensureHudView()
        if (hudAdded) {
            if (!tempHiddenHud && view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
                clampAndApplyHudPosition()
            }
            view.render(cachedState)
            return
        }
        if (!hasOverlayPermission()) {
            hudShown = false
            return
        }
        val bounds = screenBounds(forceRefresh = true)
        val params = buildHudParams(bounds)
        try {
            windowManager.addView(view, params)
        } catch (error: WindowManager.BadTokenException) {
            onOverlayAddFailed("HUD", error)
            hudShown = false
            return
        } catch (error: SecurityException) {
            onOverlayAddFailed("HUD", error)
            hudShown = false
            return
        } catch (error: IllegalStateException) {
            onOverlayAddFailed("HUD", error)
            hudShown = false
            return
        }
        hudParams = params
        hudAdded = true
        hudWidth = 0
        hudHeight = 0
        hudX = params.x
        hudY = params.y
        view.visibility = if (tempHiddenHud) View.INVISIBLE else View.VISIBLE
        view.render(cachedState)
        // Initial centering / clamping happens once the view has been measured.
        view.post { if (!destroyed && hudAdded) handleHudSizeChanged(view.width, view.height) }
    }

    private fun handleHudSizeChanged(width: Int, height: Int) {
        if (!hudAdded) return
        val view = hudView ?: return
        val measuredW = if (width > 0) width else view.width
        val measuredH = if (height > 0) height else view.height
        if (measuredW <= 0 || measuredH <= 0) return
        hudWidth = measuredW
        hudHeight = measuredH
        val bounds = screenBounds()
        val params = hudParams ?: return
        if (!hudHasPosition) {
            hudHasPosition = true
            hudX = bounds.left + ((bounds.usableWidth - measuredW) / 2).coerceAtLeast(0)
            hudY = bounds.top + dpInt(HUD_TOP_OFFSET_DP)
        }
        val (clampedX, clampedY) = clampHudPosition(hudX, hudY, bounds)
        hudX = clampedX
        hudY = clampedY
        if (params.x != clampedX || params.y != clampedY) {
            params.x = clampedX
            params.y = clampedY
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: IllegalArgumentException) {
            } catch (_: SecurityException) {
                overlayAllowed = false
            }
        }
    }

    private fun handleHudConfigurationChanged() {
        val bounds = screenBounds(forceRefresh = true)
        val params = hudParams ?: return
        val view = hudView ?: return
        val w = if (hudWidth > 0) hudWidth else dpInt(HUD_WIDTH_DP)
        val h = if (hudHeight > 0) hudHeight else dpInt(56f)
        var targetX = hudX
        var targetY = hudY
        if (!hudHasPosition || !hudUserMoved) {
            // Never dragged: keep the HUD top-centered on the new orientation.
            hudHasPosition = true
            targetX = bounds.left + ((bounds.usableWidth - w) / 2).coerceAtLeast(0)
            targetY = bounds.top + dpInt(HUD_TOP_OFFSET_DP)
        }
        val (clampedX, clampedY) = clampHudPosition(targetX, targetY, bounds)
        hudX = clampedX
        hudY = clampedY
        if (params.x != clampedX || params.y != clampedY) {
            params.x = clampedX
            params.y = clampedY
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: IllegalArgumentException) {
            } catch (_: SecurityException) {
                overlayAllowed = false
            }
        }
    }

    private fun clampAndApplyHudPosition() {
        if (!hudAdded) return
        val view = hudView ?: return
        val params = hudParams ?: return
        val bounds = screenBounds()
        val (clampedX, clampedY) = clampHudPosition(hudX, hudY, bounds)
        hudX = clampedX
        hudY = clampedY
        if (params.x != clampedX || params.y != clampedY) {
            params.x = clampedX
            params.y = clampedY
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: IllegalArgumentException) {
            } catch (_: SecurityException) {
                overlayAllowed = false
            }
        }
    }

    private fun clampHudPosition(x: Int, y: Int, bounds: OverlayScreenBounds): Pair<Int, Int> {
        val w = if (hudWidth > 0) hudWidth else dpInt(HUD_WIDTH_DP)
        val h = if (hudHeight > 0) hudHeight else dpInt(56f)
        val minX = bounds.left
        val maxX = maxOf(minX, bounds.width - bounds.right - w)
        val minY = bounds.top
        val maxY = maxOf(minY, bounds.height - bounds.bottom - h)
        return x.coerceIn(minX, maxX) to y.coerceIn(minY, maxY)
    }

    private fun buildHudParams(bounds: OverlayScreenBounds): WindowManager.LayoutParams {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        )
        params.gravity = Gravity.TOP or Gravity.START
        applyCutoutMode(params)
        if (hudSecureSinceMs != null) params.flags = params.flags or WindowManager.LayoutParams.FLAG_SECURE
        params.title = "DroidDive HUD"
        params.alpha = 1f
        if (hudHasPosition) {
            params.x = hudX
            params.y = hudY
        } else {
            params.x = bounds.left + ((bounds.usableWidth - dpInt(HUD_WIDTH_DP)) / 2).coerceAtLeast(0)
            params.y = bounds.top + dpInt(HUD_TOP_OFFSET_DP)
        }
        return params
    }

    // ---------------------------------------------------------------------------------------------
    // Ink internals (main thread)
    // ---------------------------------------------------------------------------------------------

    private fun ensureInkView(): InkOverlayView {
        inkView?.let { return it }
        val view = InkOverlayView(windowContext)
        inkView = view
        return view
    }

    /** Returns true when the ink window is attached and visible (or temporarily hidden for capture). */
    private fun ensureInkShownInternal(): Boolean {
        val view = ensureInkView()
        if (inkAdded) {
            inkShown = true
            if (!tempHiddenInk && view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
            return true
        }
        if (!hasOverlayPermission()) {
            inkShown = false
            return false
        }
        val params = buildInkParams()
        try {
            windowManager.addView(view, params)
        } catch (error: WindowManager.BadTokenException) {
            onOverlayAddFailed("ink", error)
            inkShown = false
            return false
        } catch (error: SecurityException) {
            onOverlayAddFailed("ink", error)
            inkShown = false
            return false
        } catch (error: IllegalStateException) {
            onOverlayAddFailed("ink", error)
            inkShown = false
            return false
        }
        inkParams = params
        inkAdded = true
        inkShown = true
        view.visibility = if (tempHiddenInk) View.INVISIBLE else View.VISIBLE
        view.setShapes(inkShapes)
        return true
    }

    private fun buildInkParams(): WindowManager.LayoutParams {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        )
        params.gravity = Gravity.TOP or Gravity.START
        applyCutoutMode(params)
        params.title = "DroidDive Ink"
        // Android 12+ untrusted-touch rule: a non-touchable overlay with alpha > 0.8 blocks touches
        // to apps underneath even with FLAG_NOT_TOUCHABLE. Stay at/below the max obscuring opacity.
        params.alpha = safeInkWindowAlpha()
        return params
    }

    private fun safeInkWindowAlpha(): Float {
        val cap = 0.8f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return try {
                val inputManager = windowContext.getSystemService(InputManager::class.java)
                val maxObscuring = inputManager?.maximumObscuringOpacityForTouch ?: cap
                (minOf(cap, maxObscuring) - 0.01f).coerceIn(0.1f, INK_WINDOW_ALPHA)
            } catch (_: Throwable) {
                INK_WINDOW_ALPHA
            }
        }
        return INK_WINDOW_ALPHA
    }

    private fun removeAllInternal() {
        val hView = hudView
        if (hudAdded && hView != null) {
            try {
                windowManager.removeView(hView)
            } catch (_: IllegalArgumentException) {
            } catch (_: SecurityException) {
            }
        }
        hudAdded = false
        hudShown = false
        tempHiddenHud = false
        hudParams = null
        hudWidth = 0
        hudHeight = 0
        hView?.visibility = View.VISIBLE

        val iView = inkView
        if (inkAdded && iView != null) {
            try {
                windowManager.removeView(iView)
            } catch (_: IllegalArgumentException) {
            } catch (_: SecurityException) {
            }
        }
        inkAdded = false
        inkShown = false
        tempHiddenInk = false
        inkParams = null
        inkShapes.clear()
        iView?.clearAll()
        cachedBounds = null
    }

    // ---------------------------------------------------------------------------------------------
    // Window policy helpers
    // ---------------------------------------------------------------------------------------------

    private fun createOverlayContext(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return try {
                base.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            } catch (_: Throwable) {
                base
            }
        }
        return base
    }

    private fun applyCutoutMode(params: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ALWAYS was introduced in API 30; SHORT_EDGES is the API 28/29 equivalent.
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun hasOverlayPermission(): Boolean {
        val granted = try {
            Settings.canDrawOverlays(appContext)
        } catch (_: Throwable) {
            false
        }
        overlayAllowed = granted
        return granted
    }

    private fun onOverlayAddFailed(what: String, error: Throwable) {
        overlayAllowed = false
        Log.w(TAG, "Unable to add $what overlay window", error)
    }

    private fun screenBounds(forceRefresh: Boolean = false): OverlayScreenBounds {
        val now = SystemClock.uptimeMillis()
        val cached = cachedBounds
        if (!forceRefresh && cached != null && now - cachedBoundsAtMs in 0 until SCREEN_BOUNDS_TTL_MS) {
            return cached
        }
        val fresh = readScreenBounds()
        cachedBounds = fresh
        cachedBoundsAtMs = now
        return fresh
    }

    @Suppress("DEPRECATION")
    private fun readScreenBounds(): OverlayScreenBounds {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val metrics = windowManager.currentWindowMetrics
                val bounds = metrics.bounds
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                OverlayScreenBounds(
                    width = bounds.width(),
                    height = bounds.height(),
                    left = insets.left,
                    top = insets.top,
                    right = insets.right,
                    bottom = insets.bottom,
                )
            } else {
                val dm = DisplayMetrics()
                windowManager.defaultDisplay.getRealMetrics(dm)
                val res = appContext.resources
                val statusBar = dimenPx(res, "status_bar_height", (24f * dm.density).toInt())
                val navBar = dimenPx(res, "navigation_bar_height", (24f * dm.density).toInt())
                OverlayScreenBounds(
                    width = dm.widthPixels,
                    height = dm.heightPixels,
                    left = 0,
                    top = statusBar,
                    right = 0,
                    bottom = navBar,
                )
            }
        } catch (_: Throwable) {
            val dm = appContext.resources.displayMetrics
            OverlayScreenBounds(dm.widthPixels, dm.heightPixels, 0, 0, 0, 0)
        }
    }

    private fun dimenPx(res: Resources, name: String, fallback: Int): Int {
        val id = res.getIdentifier(name, "dimen", "android")
        if (id <= 0) return fallback
        return try {
            res.getDimensionPixelSize(id)
        } catch (_: Throwable) {
            fallback
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Threading helpers
    // ---------------------------------------------------------------------------------------------

    private fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    /**
     * Runs [block] on the main thread. Inline when already on main; otherwise posts and waits
     * (bounded by [MAX_MAIN_WAIT_MS]) so cross-thread callers see deterministic ordering.
     */
    private fun runOnMain(block: () -> Unit) {
        if (isMainThread()) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        val posted = mainHandler.post {
            try {
                block()
            } finally {
                latch.countDown()
            }
        }
        if (!posted) return
        try {
            latch.await(MAX_MAIN_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun invokeCallback(action: () -> Unit) {
        if (isMainThread()) {
            if (!destroyed) action()
        } else {
            mainHandler.post { if (!destroyed) action() }
        }
    }
}
