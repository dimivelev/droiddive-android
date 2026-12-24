package dev.droiddive.android.capture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.droiddive.android.control.AgentAccessibilityService
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Captures the visible app windows through `AccessibilityService.takeScreenshotOfWindow` (API 34+)
 * and composites them onto a black full-display-aspect canvas.
 *
 * This path never touches DroidDive's HUD or ink overlay views, so they are not hidden or mirrored
 * into captured frames. Own windows (package match or HUD/ink titles), accessibility/magnification
 * overlays, split-screen dividers and window-control windows are excluded. The caller should fall
 * back to MediaProjection whenever [isAvailable] is false or [captureFrame] returns `null`.
 *
 * Threading: [captureFrame] is single-flight (guarded by a [Mutex]) and safe to call from a
 * background coroutine. Window captures are dispatched concurrently in one batch with a per-window
 * id throttle (>= 350 ms) and a batch timeout (~800 ms). Late-arriving screenshot buffers are
 * closed. No raw frame data, window text, or titles are logged; only class names and error codes.
 */
class AccessibilityWindowCapturer(
    private val context: Context,
    private val serviceProvider: () -> AccessibilityService? = { AgentAccessibilityService.instance() },
    private val isBlockedPackage: (String?) -> Boolean = { false },
) {
    private val captureMutex = Mutex()
    private val throttleLock = Any()
    private val lastRequestAt = HashMap<Int, Long>()

    /**
     * True when running on API 34+, the accessibility service is connected, and its service info
     * reports `CAPABILITY_CAN_TAKE_SCREENSHOT` (requires `android:canTakeScreenshot="true"` in the
     * service XML and a fresh service binding after app updates).
     */
    fun isAvailable(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val service = serviceProviderSafely() ?: return false
        return hasScreenshotCapability(service)
    }

    /** True when the connected accessibility service reports the screenshot capability. */
    fun hasScreenshotCapability(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val service = serviceProviderSafely() ?: return false
        return hasScreenshotCapability(service)
    }

    /**
     * Captures one composited JPEG frame of the current app/IME/system windows. Returns `null` on
     * API < 34, missing service/disconnected, missing required windows, required-window capture
     * failure, timeout, or any error; never throws except coroutine cancellation.
     */
    suspend fun captureFrame(maxLongSide: Int = 1280, jpegQuality: Int = 70): CapturedFrame? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return try {
            captureMutex.withLock {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    return@withLock null
                }
                val service = serviceProviderSafely() ?: return@withLock null
                captureFrameLocked(service, maxLongSide, jpegQuality)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.d(TAG, "capture_failed ${t.javaClass.simpleName}")
            null
        }
    }

    /**
     * The windows on the default display except this app's own, or null when they cannot be listed.
     * Works on every supported API level, unlike [captureFrame].
     */
    @SuppressLint("NewApi") // displayId needs API 30; older versions fall back to the default display.
    fun visibleWindows(): List<VisibleWindow>? {
        val raw =
            try {
                serviceProviderSafely()?.windows
            } catch (_: Throwable) {
                null
            } ?: return null
        val ownPackage = context.packageName
        val result = ArrayList<VisibleWindow>(raw.size)
        for (window in raw) {
            try {
                val kind =
                    when (window.type) {
                        AccessibilityWindowInfo.TYPE_APPLICATION -> VisibleWindow.Kind.APPLICATION
                        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> VisibleWindow.Kind.INPUT_METHOD
                        AccessibilityWindowInfo.TYPE_SYSTEM -> VisibleWindow.Kind.SYSTEM
                        else -> continue
                    }
                val displayId =
                    try {
                        window.displayId
                    } catch (_: Throwable) {
                        Display.DEFAULT_DISPLAY
                    }
                if (displayId != Display.DEFAULT_DISPLAY || isOwnWindow(window, ownPackage)) continue
                result.add(VisibleWindow(kind, windowPackageName(window), window.isActive || window.isFocused))
            } catch (t: Throwable) {
                Log.d(TAG, "window_skip_failed ${t.javaClass.simpleName}")
            } finally {
                recycleWindowQuietly(window)
            }
        }
        return result
    }

    // ---------------------------------------------------------------------------------------------
    // Capture pipeline
    // ---------------------------------------------------------------------------------------------

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun captureFrameLocked(
        service: AccessibilityService,
        maxLongSide: Int,
        jpegQuality: Int,
    ): CapturedFrame? {
        val snapshots = snapshotWindows(service) ?: return null
        if (snapshots.isEmpty()) return null
        val ordered = snapshots.sortedWith(DRAW_ORDER)
        if (ordered.none { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }) {
            Log.d(TAG, "no_app_window")
            return null
        }
        val selected = selectCaptureWindows(ordered)
        val (fullWidth, fullHeight) = readFullDisplaySize()
        val (outWidth, outHeight) = CaptureGeometry.scaledSize(fullWidth, fullHeight, maxLongSide)
        val tasks = buildCaptureTasks(selected, outWidth, outHeight, fullWidth, fullHeight)
        if (tasks.isEmpty() ||
            tasks.none { it.window.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        ) {
            Log.d(TAG, "no_capture_task")
            return null
        }
        awaitThrottle(tasks)

        val outcomesLock = Any()
        val outcomes = HashMap<Int, WindowOutcome>(tasks.size)
        var outputBitmap: Bitmap? = null
        return try {
            val batchCompleted = withTimeoutOrNull(BATCH_TIMEOUT_MS) {
                coroutineScope {
                    tasks.map { task ->
                        async {
                            val outcome = try {
                                captureSingleWindow(service, task)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                Log.d(TAG, "window_task_failed ${t.javaClass.simpleName}")
                                WindowOutcome.Failure(LOCAL_ERROR_TASK)
                            }
                            synchronized(outcomesLock) {
                                val previous = outcomes.put(task.window.id, outcome)
                                if (previous is WindowOutcome.Success) {
                                    safeRecycle(previous.bitmap)
                                }
                            }
                        }
                    }.awaitAll()
                }
                true
            }
            if (batchCompleted != true) {
                Log.d(TAG, "window_batch_timeout")
                return null
            }

            val results = synchronized(outcomesLock) { HashMap(outcomes) }
            if (!requiredWindowsSatisfied(tasks, results)) return null

            val composite = try {
                Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
            } catch (t: Throwable) {
                Log.d(TAG, "output_bitmap_failed ${t.javaClass.simpleName}")
                null
            } ?: return null
            outputBitmap = composite

            val canvas = Canvas(composite)
            canvas.drawColor(Color.BLACK)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_OVER)
            }
            for (task in tasks) {
                val outcome = results[task.window.id]
                if (outcome !is WindowOutcome.Success) continue
                val dest = task.destRect
                if (dest.width() <= 0 || dest.height() <= 0) continue
                try {
                    canvas.drawBitmap(outcome.bitmap, null, dest, paint)
                } catch (t: Throwable) {
                    Log.d(TAG, "window_draw_failed ${t.javaClass.simpleName}")
                    return null
                }
            }
            // Window bitmaps are no longer needed; free them before JPEG compression.
            recycleOutcomes(outcomes, outcomesLock)

            val stream = ByteArrayOutputStream()
            val quality = CaptureGeometry.jpegQuality(jpegQuality)
            val compressed = try {
                composite.compress(Bitmap.CompressFormat.JPEG, quality, stream)
            } catch (t: Throwable) {
                Log.d(TAG, "jpeg_compress_failed ${t.javaClass.simpleName}")
                false
            }
            if (!compressed) {
                Log.d(TAG, "jpeg_compress_failed")
                return null
            }
            return CapturedFrame(stream.toByteArray(), outWidth, outHeight)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.d(TAG, "capture_locked_failed ${t.javaClass.simpleName}")
            null
        } finally {
            recycleOutcomes(outcomes, outcomesLock)
            val composite = outputBitmap
            if (composite != null && !composite.isRecycled) {
                try {
                    composite.recycle()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun buildCaptureTasks(
        windows: List<WindowSnapshot>,
        outWidth: Int,
        outHeight: Int,
        fullWidth: Int,
        fullHeight: Int,
    ): List<CaptureTask> {
        val tasks = ArrayList<CaptureTask>(windows.size)
        for (window in windows) {
            val bounds = window.bounds
            val dest = CaptureGeometry.windowDestRect(
                bounds.left,
                bounds.top,
                bounds.right,
                bounds.bottom,
                outWidth,
                outHeight,
                fullWidth,
                fullHeight,
            )
            val destRect = Rect(dest[0], dest[1], dest[2], dest[3])
            if (destRect.width() <= 0 || destRect.height() <= 0) continue
            tasks.add(CaptureTask(window, destRect))
        }
        return tasks
    }

    /**
     * Required-window rules: at least one non-own app window must succeed; every visible IME
     * window must succeed; active/focused system windows must succeed. Ordinary system bars may
     * fail individually and are skipped (leaving black gaps).
     */
    private fun requiredWindowsSatisfied(
        tasks: List<CaptureTask>,
        results: Map<Int, WindowOutcome>,
    ): Boolean {
        val appTasks = tasks.filter { it.window.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        if (appTasks.isEmpty() ||
            appTasks.none { results[it.window.id] is WindowOutcome.Success }
        ) {
            Log.d(TAG, "app_window_capture_failed")
            return false
        }
        for (task in tasks) {
            if (task.window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                results[task.window.id] !is WindowOutcome.Success
            ) {
                Log.d(TAG, "ime_window_capture_failed")
                return false
            }
        }
        for (task in tasks) {
            if (task.window.type == AccessibilityWindowInfo.TYPE_SYSTEM &&
                task.window.activeOrFocused &&
                results[task.window.id] !is WindowOutcome.Success
            ) {
                Log.d(TAG, "system_window_capture_failed")
                return false
            }
        }
        return true
    }

    // ---------------------------------------------------------------------------------------------
    // Window discovery and filtering
    // ---------------------------------------------------------------------------------------------

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    @SuppressLint("InlinedApi")
    private fun snapshotWindows(service: AccessibilityService): List<WindowSnapshot>? {
        val raw: List<AccessibilityWindowInfo> = try {
            service.windows ?: return null
        } catch (t: Throwable) {
            Log.d(TAG, "get_windows_failed ${t.javaClass.simpleName}")
            return null
        }
        val snapshots = ArrayList<WindowSnapshot>(raw.size)
        val seenIds = HashSet<Int>()
        try {
            val ownPackage = try {
                context.packageName
            } catch (_: Throwable) {
                null
            }
            for ((index, window) in raw.withIndex()) {
                try {
                    val type = window.type
                    if (isSkippedWindowType(type)) continue
                    if (type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                        type != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                        type != AccessibilityWindowInfo.TYPE_SYSTEM
                    ) {
                        continue
                    }
                    val displayId = try {
                        window.displayId
                    } catch (_: Throwable) {
                        Display.DEFAULT_DISPLAY
                    }
                    if (displayId != Display.DEFAULT_DISPLAY) continue

                    val id = window.id
                    if (id < 0 || !seenIds.add(id)) continue
                    val bounds = Rect()
                    window.getBoundsInScreen(bounds)
                    if (bounds.width() <= 1 || bounds.height() <= 1) continue
                    if (isOwnWindow(window, ownPackage)) continue
                    // Strict-safety: never composite banking/payment/password/system-settings app
                    // windows into frames (also covers split-screen where a blocked app is visible
                    // beside a non-blocked app).
                    if (type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                        val pkg = windowPackageName(window)
                        if (pkg != null && isBlockedPackage(pkg)) continue
                    }

                    val layer = try {
                        window.layer
                    } catch (_: Throwable) {
                        0
                    }
                    val active = try {
                        window.isActive
                    } catch (_: Throwable) {
                        false
                    }
                    val focused = try {
                        window.isFocused
                    } catch (_: Throwable) {
                        false
                    }
                    snapshots.add(
                        WindowSnapshot(
                            id = id,
                            type = type,
                            layer = layer,
                            activeOrFocused = active || focused,
                            bounds = bounds,
                            originalIndex = index,
                        ),
                    )
                } catch (t: Throwable) {
                    Log.d(TAG, "window_skip_failed ${t.javaClass.simpleName}")
                }
            }
        } finally {
            for (window in raw) recycleWindowQuietly(window)
        }
        return snapshots
    }

    @SuppressLint("InlinedApi")
    private fun isSkippedWindowType(type: Int): Boolean =
        type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
            type == AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY ||
            type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER ||
            type == AccessibilityWindowInfo.TYPE_WINDOW_CONTROL

    /**
     * `TYPE_APPLICATION_OVERLAY` windows (DroidDive HUD/ink and third-party overlays) are reported
     * as `TYPE_SYSTEM`, so filter by known own titles and by root package as well as window type.
     */
    private fun isOwnWindow(window: AccessibilityWindowInfo, ownPackage: String?): Boolean {
        val title = try {
            window.title?.toString()
        } catch (_: Throwable) {
            null
        }
        if (title == OWN_HUD_TITLE || title == OWN_INK_TITLE) return true
        if (ownPackage.isNullOrEmpty()) return false
        var root: AccessibilityNodeInfo? = null
        return try {
            root = window.root
            root?.packageName?.toString() == ownPackage
        } catch (_: Throwable) {
            false
        } finally {
            recycleNodeQuietly(root)
        }
    }

    private fun windowPackageName(window: AccessibilityWindowInfo): String? {
        var root: AccessibilityNodeInfo? = null
        return try {
            root = window.root
            root?.packageName?.toString()
        } catch (_: Throwable) {
            null
        } finally {
            recycleNodeQuietly(root)
        }
    }

    private fun selectCaptureWindows(ordered: List<WindowSnapshot>): List<WindowSnapshot> {
        if (ordered.size <= MAX_CANDIDATE_WINDOWS) return ordered
        val ime = ordered.filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val apps = ordered.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val system = ordered.filter { it.type == AccessibilityWindowInfo.TYPE_SYSTEM }
            .sortedWith(
                compareByDescending<WindowSnapshot> { it.activeOrFocused }
                    .thenByDescending { it.layer }
                    .thenBy { it.originalIndex },
            )
        val preferred = ArrayList<WindowSnapshot>(ordered.size)
        preferred.addAll(ime)
        preferred.addAll(apps)
        preferred.addAll(system)
        return preferred.take(MAX_CANDIDATE_WINDOWS).sortedWith(DRAW_ORDER)
    }

    // ---------------------------------------------------------------------------------------------
    // Per-window capture and throttle
    // ---------------------------------------------------------------------------------------------

    private suspend fun awaitThrottle(tasks: List<CaptureTask>) {
        val now = SystemClock.elapsedRealtime()
        var waitMs = 0L
        synchronized(throttleLock) {
            pruneThrottleLocked(now)
            for (task in tasks) {
                val last = lastRequestAt[task.window.id] ?: continue
                val elapsed = now - last
                if (elapsed < MIN_REQUEST_INTERVAL_MS) {
                    val remaining = (MIN_REQUEST_INTERVAL_MS - elapsed)
                        .coerceIn(0L, MIN_REQUEST_INTERVAL_MS)
                    if (remaining > waitMs) waitMs = remaining
                }
            }
        }
        if (waitMs > 0L) delay(waitMs)
    }

    private fun markRequestDispatched(windowId: Int) {
        val now = SystemClock.elapsedRealtime()
        synchronized(throttleLock) {
            lastRequestAt[windowId] = now
            pruneThrottleLocked(now)
        }
    }

    private fun pruneThrottleLocked(now: Long) {
        if (lastRequestAt.size <= MAX_THROTTLE_ENTRIES) return
        val cutoff = now - THROTTLE_ENTRY_TTL_MS
        val iterator = lastRequestAt.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value < cutoff) iterator.remove()
        }
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun captureSingleWindow(
        service: AccessibilityService,
        task: CaptureTask,
    ): WindowOutcome {
        val timeoutOutcome = withTimeoutOrNull(WINDOW_CAPTURE_TIMEOUT_MS) {
            suspendCancellableCoroutine<WindowOutcome> { continuation ->
                val finished = AtomicBoolean(false)
                val callback = object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        if (!finished.compareAndSet(false, true)) {
                            closeScreenshotQuietly(screenshot)
                            return
                        }
                        if (!continuation.isActive) {
                            closeScreenshotQuietly(screenshot)
                            return
                        }
                        val bitmap = try {
                            convertScreenshot(
                                screenshot,
                                task.destRect.width(),
                                task.destRect.height(),
                            )
                        } catch (t: Throwable) {
                            Log.d(TAG, "screenshot_convert_failed ${t.javaClass.simpleName}")
                            null
                        }
                        if (bitmap == null) {
                            if (continuation.isActive) {
                                resumeOutcome(
                                    continuation,
                                    WindowOutcome.Failure(LOCAL_ERROR_CONVERT),
                                )
                            }
                        } else if (!continuation.isActive) {
                            safeRecycle(bitmap)
                        } else {
                            resumeOutcome(continuation, WindowOutcome.Success(bitmap))
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.d(TAG, "window_capture_failed code=$errorCode")
                        if (finished.compareAndSet(false, true) && continuation.isActive) {
                            resumeOutcome(continuation, WindowOutcome.Failure(errorCode))
                        }
                    }
                }
                try {
                    service.takeScreenshotOfWindow(task.window.id, DIRECT_EXECUTOR, callback)
                } catch (t: Throwable) {
                    Log.d(TAG, "window_capture_call_failed ${t.javaClass.simpleName}")
                    if (finished.compareAndSet(false, true) && continuation.isActive) {
                        resumeOutcome(continuation, WindowOutcome.Failure(LOCAL_ERROR_CALL))
                    }
                } finally {
                    markRequestDispatched(task.window.id)
                }
            }
        }
        return timeoutOutcome ?: run {
            Log.d(TAG, "window_capture_timeout")
            WindowOutcome.Failure(LOCAL_ERROR_TIMEOUT)
        }
    }

    private fun resumeOutcome(
        continuation: CancellableContinuation<WindowOutcome>,
        outcome: WindowOutcome,
    ) {
        continuation.resume(outcome) { _, value, _ ->
            if (value is WindowOutcome.Success) safeRecycle(value.bitmap)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Screenshot conversion
    // ---------------------------------------------------------------------------------------------

    /**
     * Converts a [AccessibilityService.ScreenshotResult] into a destination-sized ARGB_8888
     * bitmap (aspect-fit inside the target). The hardware buffer is always closed and the wrapped
     * hardware bitmap recycled in `finally`.
     */
    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun convertScreenshot(
        screenshot: AccessibilityService.ScreenshotResult,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        var hardwareBuffer: HardwareBuffer? = null
        var wrapped: Bitmap? = null
        var software: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            val buffer = try {
                screenshot.hardwareBuffer
            } catch (t: Throwable) {
                Log.d(TAG, "screenshot_buffer_failed ${t.javaClass.simpleName}")
                null
            }
            if (buffer == null) {
                Log.d(TAG, "screenshot_buffer_null")
                return null
            }
            hardwareBuffer = buffer
            val colorSpace = try {
                screenshot.colorSpace
            } catch (t: Throwable) {
                Log.d(TAG, "screenshot_colorspace_failed ${t.javaClass.simpleName}")
                null
            } ?: ColorSpace.get(ColorSpace.Named.SRGB)
            val wrappedBitmap = try {
                Bitmap.wrapHardwareBuffer(buffer, colorSpace)
            } catch (t: Throwable) {
                Log.d(TAG, "wrap_hardware_buffer_failed ${t.javaClass.simpleName}")
                null
            } ?: return null
            wrapped = wrappedBitmap
            if (wrappedBitmap.width <= 0 || wrappedBitmap.height <= 0) return null

            val softwareBitmap = try {
                wrappedBitmap.copy(Bitmap.Config.ARGB_8888, false)
            } catch (t: Throwable) {
                Log.d(TAG, "screenshot_copy_failed ${t.javaClass.simpleName}")
                null
            } ?: return null
            software = softwareBitmap

            val outWidth = targetWidth.coerceAtLeast(1)
            val outHeight = targetHeight.coerceAtLeast(1)
            if (softwareBitmap.width == outWidth && softwareBitmap.height == outHeight) {
                val result = softwareBitmap
                software = null
                return result
            }

            val target = try {
                Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
            } catch (t: Throwable) {
                Log.d(TAG, "scaled_bitmap_failed ${t.javaClass.simpleName}")
                null
            } ?: return null
            scaled = target
            try {
                val canvas = Canvas(target)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                val dest = aspectFitRect(
                    outWidth,
                    outHeight,
                    softwareBitmap.width,
                    softwareBitmap.height,
                )
                if (dest.width() > 0 && dest.height() > 0) {
                    canvas.drawBitmap(softwareBitmap, null, dest, paint)
                }
            } catch (t: Throwable) {
                Log.d(TAG, "screenshot_scale_failed ${t.javaClass.simpleName}")
                return null
            }
            val result = target
            scaled = null
            return result
        } catch (t: Throwable) {
            Log.d(TAG, "screenshot_convert_failed ${t.javaClass.simpleName}")
            return null
        } finally {
            val scaledBitmap = scaled
            if (scaledBitmap != null) safeRecycle(scaledBitmap)
            val softwareBitmap = software
            if (softwareBitmap != null) safeRecycle(softwareBitmap)
            val wrappedBitmap = wrapped
            if (wrappedBitmap != null) {
                try {
                    if (!wrappedBitmap.isRecycled) wrappedBitmap.recycle()
                } catch (_: Throwable) {
                }
            }
            val buffer = hardwareBuffer
            if (buffer != null) {
                try {
                    buffer.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    /** Fits the source aspect ratio inside the target rect; fills the target when aspects match. */
    private fun aspectFitRect(
        outWidth: Int,
        outHeight: Int,
        srcWidth: Int,
        srcHeight: Int,
    ): Rect {
        if (outWidth <= 0 || outHeight <= 0 || srcWidth <= 0 || srcHeight <= 0) {
            return Rect(0, 0, 0, 0)
        }
        val destAspect = outWidth.toDouble() / outHeight.toDouble()
        val srcAspect = srcWidth.toDouble() / srcHeight.toDouble()
        if (abs(destAspect - srcAspect) / srcAspect <= ASPECT_TOLERANCE) {
            return Rect(0, 0, outWidth, outHeight)
        }
        return if (srcAspect > destAspect) {
            val fittedHeight = max(
                1,
                (outWidth / srcAspect).roundToInt().coerceAtMost(outHeight),
            )
            val top = (outHeight - fittedHeight) / 2
            Rect(0, top, outWidth, top + fittedHeight)
        } else {
            val fittedWidth = max(
                1,
                (outHeight * srcAspect).roundToInt().coerceAtMost(outWidth),
            )
            val left = (outWidth - fittedWidth) / 2
            Rect(left, 0, left + fittedWidth, outHeight)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Display metrics and helpers
    // ---------------------------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun readFullDisplaySize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val windowManager = context.getSystemService(WindowManager::class.java)
                val bounds = windowManager?.currentWindowMetrics?.bounds
                if (bounds != null) {
                    clampDisplaySize(bounds.width(), bounds.height())?.let { return it }
                }
            } catch (t: Throwable) {
                Log.d(TAG, "window_metrics_failed ${t.javaClass.simpleName}")
            }
        }
        try {
            val displayManager = context.getSystemService(DisplayManager::class.java)
            val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
            if (display != null) {
                val metrics = DisplayMetrics()
                display.getRealMetrics(metrics)
                clampDisplaySize(metrics.widthPixels, metrics.heightPixels)?.let { return it }
            }
        } catch (t: Throwable) {
            Log.d(TAG, "real_metrics_failed ${t.javaClass.simpleName}")
        }
        try {
            val metrics = context.resources.displayMetrics
            clampDisplaySize(metrics.widthPixels, metrics.heightPixels)?.let { return it }
        } catch (t: Throwable) {
            Log.d(TAG, "display_metrics_failed ${t.javaClass.simpleName}")
        }
        return FALLBACK_DISPLAY_WIDTH to FALLBACK_DISPLAY_HEIGHT
    }

    private fun clampDisplaySize(width: Int, height: Int): Pair<Int, Int>? {
        if (width <= 0 || height <= 0) return null
        val safeWidth = width.coerceIn(MIN_DISPLAY_DIMENSION, MAX_DISPLAY_DIMENSION)
        val safeHeight = height.coerceIn(MIN_DISPLAY_DIMENSION, MAX_DISPLAY_DIMENSION)
        return safeWidth to safeHeight
    }

    private fun serviceProviderSafely(): AccessibilityService? =
        try {
            serviceProvider()
        } catch (_: Throwable) {
            null
        }

    @SuppressLint("InlinedApi")
    private fun hasScreenshotCapability(service: AccessibilityService): Boolean =
        try {
            val capabilities = service.serviceInfo?.capabilities ?: 0
            (capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) != 0
        } catch (_: Throwable) {
            false
        }

    // Only called from API 34+ guarded capture paths, where ScreenshotResult exists.
    @SuppressLint("NewApi")
    private fun closeScreenshotQuietly(screenshot: AccessibilityService.ScreenshotResult) {
        try {
            screenshot.hardwareBuffer.close()
        } catch (_: Throwable) {
        }
    }

    private fun safeRecycle(bitmap: Bitmap?) {
        if (bitmap == null) return
        try {
            if (!bitmap.isRecycled) bitmap.recycle()
        } catch (_: Throwable) {
        }
    }

    private fun recycleOutcomes(
        outcomes: MutableMap<Int, WindowOutcome>,
        lock: Any,
    ) {
        val values = synchronized(lock) {
            val snapshot = outcomes.values.toList()
            outcomes.clear()
            snapshot
        }
        for (value in values) {
            if (value is WindowOutcome.Success) safeRecycle(value.bitmap)
        }
    }

    @Suppress("DEPRECATION")
    private fun recycleNodeQuietly(node: AccessibilityNodeInfo?) {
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

    // ---------------------------------------------------------------------------------------------
    // Data types and constants
    // ---------------------------------------------------------------------------------------------

    private data class WindowSnapshot(
        val id: Int,
        val type: Int,
        val layer: Int,
        val activeOrFocused: Boolean,
        val bounds: Rect,
        val originalIndex: Int,
    )

    private data class CaptureTask(
        val window: WindowSnapshot,
        val destRect: Rect,
    )

    private sealed class WindowOutcome {
        class Success(val bitmap: Bitmap) : WindowOutcome()
        class Failure(val errorCode: Int) : WindowOutcome()
    }

    private companion object {
        const val TAG = "AccessibilityWindowCapturer"
        const val WINDOW_CAPTURE_TIMEOUT_MS = 700L
        const val BATCH_TIMEOUT_MS = 800L
        const val MIN_REQUEST_INTERVAL_MS = 350L
        const val THROTTLE_ENTRY_TTL_MS = 10_000L
        const val MAX_THROTTLE_ENTRIES = 64
        const val MAX_CANDIDATE_WINDOWS = 6
        const val MIN_DISPLAY_DIMENSION = 2
        const val MAX_DISPLAY_DIMENSION = 16384
        const val FALLBACK_DISPLAY_WIDTH = 1080
        const val FALLBACK_DISPLAY_HEIGHT = 1920
        const val ASPECT_TOLERANCE = 0.01
        const val OWN_HUD_TITLE = "DroidDive HUD"
        const val OWN_INK_TITLE = "DroidDive Ink"
        const val LOCAL_ERROR_TIMEOUT = -1
        const val LOCAL_ERROR_CONVERT = -2
        const val LOCAL_ERROR_CALL = -3
        const val LOCAL_ERROR_TASK = -4

        val DIRECT_EXECUTOR: Executor = Executor { command -> command.run() }

        /**
         * `getWindows()` returns windows top-first. Draw bottom-to-top: layer ascending, then for
         * equal layers higher original index (lower on screen) first.
         */
        val DRAW_ORDER: Comparator<WindowSnapshot> = Comparator { first, second ->
            val layerOrder = first.layer.compareTo(second.layer)
            if (layerOrder != 0) {
                layerOrder
            } else {
                second.originalIndex.compareTo(first.originalIndex)
            }
        }
    }
}
