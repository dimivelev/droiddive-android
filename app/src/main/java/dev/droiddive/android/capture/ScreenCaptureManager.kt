package dev.droiddive.android.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.WindowManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** One JPEG-encoded screen frame. [width] and [height] are the JPEG pixel dimensions. */
data class CapturedFrame(val jpeg: ByteArray, val width: Int, val height: Int)

/**
 * Captures scaled JPEG frames of the current screen using MediaProjection.
 *
 * Android 14+ requirements handled here:
 *  - [start] must be called only after the caller has started a foreground service with the
 *    `mediaProjection` type. The caller passes the consent result code/data from
 *    `MediaProjectionManager.createScreenCaptureIntent()`.
 *  - A [MediaProjection.Callback] is registered before `createVirtualDisplay`.
 *  - [MediaProjection.stop] is only called after the callback is registered (and never from
 *    inside `onStop`).
 *
 * Frames are produced in the display's current orientation. If the device rotates, the caller
 * should [stop] and [start] again with a fresh consent result.
 */
class ScreenCaptureManager(private val context: Context) {

    @Volatile
    var isRunning: Boolean = false
        private set

    private val lock = Any()
    private val captureMutex = Mutex()

    private var starting: Boolean = false
    private var generation: Long = 0L
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var callbackRegistered: Boolean = false
    private var captureMaxLongSide: Int = DEFAULT_MAX_LONG_SIDE
    private var captureJpegQuality: Int = DEFAULT_JPEG_QUALITY
    private var captureWidth: Int = 0
    private var captureHeight: Int = 0

    /**
     * Starts screen capture. Returns `false` (never throws) if consent data is unusable, the
     * foreground service is not ready, or capture is already running.
     *
     * The capture is scaled so its long side is at most [maxLongSide] (clamped to 2..4096) with
     * even dimensions; [jpegQuality] is clamped to 30..90.
     */
    fun start(
        resultCode: Int,
        data: Intent,
        maxLongSide: Int = DEFAULT_MAX_LONG_SIDE,
        jpegQuality: Int = DEFAULT_JPEG_QUALITY,
    ): Boolean {
        if (resultCode != Activity.RESULT_OK) {
            Log.d(TAG, "start rejected: resultCode=$resultCode")
            return false
        }
        val targetLongSide =
            if (maxLongSide <= 0) {
                DEFAULT_MAX_LONG_SIDE
            } else {
                maxLongSide.coerceIn(MIN_CAPTURE_LONG_SIDE, MAX_CAPTURE_LONG_SIDE)
            }
        val quality = jpegQuality.coerceIn(MIN_JPEG_QUALITY, MAX_JPEG_QUALITY)

        val startGeneration =
            synchronized(lock) {
                if (isRunning || starting) {
                    Log.d(TAG, "start ignored: capture already active")
                    return false
                }
                starting = true
                ++generation
            }

        var projection: MediaProjection? = null
        var callback: MediaProjection.Callback? = null
        var registered = false
        var reader: ImageReader? = null
        var display: VirtualDisplay? = null

        try {
            val metrics = readScreenMetrics()
            val (width, height) = computeCaptureSize(metrics.widthPixels, metrics.heightPixels, targetLongSide)
            val scaledDensityDpi = computeScaledDensityDpi(metrics.densityDpi, metrics.widthPixels, width)

            val manager = context.getSystemService(MediaProjectionManager::class.java)
            if (manager == null) {
                Log.d(TAG, "start failed: MediaProjectionManager unavailable")
                return false
            }

            projection = manager.getMediaProjection(resultCode, data)
            if (projection == null) {
                Log.d(TAG, "start failed: projection unavailable")
                return false
            }

            val stopped = AtomicBoolean(false)
            val cb =
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        stopped.set(true)
                        Log.d(TAG, "projection stopped")
                        // The projection is already stopping; do not call stop() again here.
                        releaseResources(stopProjection = false)
                    }
                }
            callback = cb

            // Register the callback BEFORE createVirtualDisplay (required on Android 14+).
            projection.registerCallback(cb, Handler(Looper.getMainLooper()))
            registered = true

            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES)
            display =
                projection.createVirtualDisplay(
                    VIRTUAL_DISPLAY_NAME,
                    width,
                    height,
                    scaledDensityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    null,
                )

            val started =
                synchronized(lock) {
                    if (stopped.get() || isRunning || generation != startGeneration) {
                        false
                    } else {
                        virtualDisplay = display
                        imageReader = reader
                        mediaProjection = projection
                        projectionCallback = cb
                        callbackRegistered = true
                        captureMaxLongSide = targetLongSide
                        captureJpegQuality = quality
                        captureWidth = width
                        captureHeight = height
                        isRunning = true
                        true
                    }
                }

            if (!started) {
                Log.d(TAG, "start aborted: projection stopped during setup")
                cleanupFailedStart(display, reader, projection, cb, registered)
                return false
            }

            Log.d(TAG, "capture started ${width}x$height @${scaledDensityDpi}dpi")
            return true
        } catch (e: SecurityException) {
            Log.d(TAG, "start SecurityException: ${e.javaClass.simpleName}")
            cleanupFailedStart(display, reader, projection, callback, registered)
            return false
        } catch (e: IllegalStateException) {
            Log.d(TAG, "start IllegalStateException: ${e.javaClass.simpleName}")
            cleanupFailedStart(display, reader, projection, callback, registered)
            return false
        } catch (e: Exception) {
            Log.d(TAG, "start failed: ${e.javaClass.simpleName}")
            cleanupFailedStart(display, reader, projection, callback, registered)
            return false
        } finally {
            synchronized(lock) { starting = false }
        }
    }

    /**
     * Captures one frame. Sequential callers are serialized with a mutex. Returns `null` on
     * timeout (about 1200 ms), when not running, or on any failure; never throws (except
     * coroutine cancellation).
     */
    suspend fun captureFrame(): CapturedFrame? =
        captureMutex.withLock {
            var maxLongSide = DEFAULT_MAX_LONG_SIDE
            var quality = DEFAULT_JPEG_QUALITY
            synchronized(lock) {
                maxLongSide = captureMaxLongSide
                quality = captureJpegQuality
            }
            // Fallback capture path: resize the mirror when the device rotates or the display
            // geometry changes so frames keep matching full-display tap coordinates.
            val reader = ensureCurrentGeometry() ?: return@withLock null
            if (!isRunning) return@withLock null

            var image: Image? = null
            var sourceBitmap: Bitmap? = null
            var outputBitmap: Bitmap? = null
            try {
                val acquired = awaitLatestImage(reader)
                if (acquired == null) {
                    Log.d(TAG, "captureFrame: no image")
                    return@withLock null
                }
                image = acquired

                val bitmap = imageToBitmap(acquired)
                if (bitmap == null) {
                    Log.d(TAG, "captureFrame: image conversion failed")
                    return@withLock null
                }
                sourceBitmap = bitmap

                val finalBitmap =
                    if (max(bitmap.width, bitmap.height) > maxLongSide) {
                        val scaled = scaleToLongSide(bitmap, maxLongSide)
                        if (scaled != null && scaled !== bitmap) {
                            outputBitmap = scaled
                            scaled
                        } else {
                            bitmap
                        }
                    } else {
                        bitmap
                    }

                val out = ByteArrayOutputStream()
                val clampedQuality = quality.coerceIn(MIN_JPEG_QUALITY, MAX_JPEG_QUALITY)
                val compressed =
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, clampedQuality, out)
                if (!compressed) {
                    Log.d(TAG, "captureFrame: JPEG compression failed")
                    return@withLock null
                }
                CapturedFrame(out.toByteArray(), finalBitmap.width, finalBitmap.height)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "captureFrame failed: ${e.javaClass.simpleName}")
                null
            } finally {
                val acquiredImage = image
                if (acquiredImage != null) {
                    safeRelease("image close") { acquiredImage.close() }
                }
                val scaled = outputBitmap
                if (scaled != null && scaled !== sourceBitmap && !scaled.isRecycled) {
                    safeRelease("scaled bitmap recycle") { scaled.recycle() }
                }
                val source = sourceBitmap
                if (source != null && !source.isRecycled) {
                    safeRelease("source bitmap recycle") { source.recycle() }
                }
            }
        }

    /** Stops capture and releases all resources. Safe to call repeatedly or when not running. */
    fun stop() {
        releaseResources(stopProjection = true)
    }

    /**
     * Returns the ImageReader matching the current display geometry, resizing the mirrored
     * VirtualDisplay (and replacing the reader) if the device rotated or changed size since the
     * last frame. Called only from [captureFrame] under [captureMutex].
     */
    private fun ensureCurrentGeometry(): ImageReader? {
        val metrics = readScreenMetrics()
        val (targetW, targetH) =
            computeCaptureSize(metrics.widthPixels, metrics.heightPixels, captureMaxLongSide)
        val display: VirtualDisplay
        val oldReader: ImageReader
        synchronized(lock) {
            if (!isRunning) return null
            val current = imageReader ?: return null
            if (targetW == captureWidth && targetH == captureHeight) return current
            display = virtualDisplay ?: return current
            oldReader = current
        }
        val scaledDpi =
            computeScaledDensityDpi(metrics.densityDpi, metrics.widthPixels, targetW)
        val newReader =
            try {
                ImageReader.newInstance(targetW, targetH, PixelFormat.RGBA_8888, MAX_IMAGES)
            } catch (e: Exception) {
                Log.d(TAG, "geometry reader create failed: ${e.javaClass.simpleName}")
                return oldReader
            }
        val resized =
            try {
                display.resize(targetW, targetH, scaledDpi)
                display.setSurface(newReader.surface)
                true
            } catch (e: Exception) {
                Log.d(TAG, "geometry resize failed: ${e.javaClass.simpleName}")
                false
            }
        if (!resized) {
            runCatching { newReader.close() }
            return oldReader
        }
        val committed =
            synchronized(lock) {
                if (!isRunning || virtualDisplay !== display) {
                    false
                } else {
                    imageReader = newReader
                    captureWidth = targetW
                    captureHeight = targetH
                    true
                }
            }
        if (!committed) {
            runCatching { newReader.close() }
            return null
        }
        runCatching { oldReader.close() }
        return newReader
    }

    private suspend fun awaitLatestImage(reader: ImageReader): Image? {
        val deadline = SystemClock.uptimeMillis() + ACQUIRE_TIMEOUT_MS
        while (true) {
            if (!isRunning) return null
            val image =
                try {
                    reader.acquireLatestImage()
                } catch (e: IllegalStateException) {
                    Log.d(TAG, "acquireLatestImage failed: ${e.javaClass.simpleName}")
                    return null
                }
            if (image != null) return image
            if (SystemClock.uptimeMillis() >= deadline) {
                Log.d(TAG, "captureFrame timed out waiting for image")
                return null
            }
            delay(ACQUIRE_POLL_MS)
        }
    }

    /**
     * Converts an RGBA_8888 [Image] to a tightly packed ARGB_8888 [Bitmap], stripping any
     * rowStride padding. The caller owns and must close the [Image].
     */
    private fun imageToBitmap(image: Image): Bitmap? {
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null
        val planes = image.planes
        if (planes.isEmpty()) return null
        val plane = planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride != BYTES_PER_PIXEL) {
            Log.d(TAG, "unexpected pixelStride=$pixelStride")
            return null
        }
        val rowBytes = width * pixelStride
        if (rowStride < rowBytes) {
            Log.d(TAG, "invalid rowStride=$rowStride width=$width")
            return null
        }
        val source = plane.buffer.duplicate()
        // The last row may omit trailing padding, so only require the bytes actually read.
        val requiredBytes = (height - 1) * rowStride + rowBytes
        if (source.limit() < requiredBytes) {
            Log.d(TAG, "short image buffer: limit=${source.limit()} required=$requiredBytes")
            return null
        }

        val packed = ByteBuffer.allocate(rowBytes * height)
        val row = ByteArray(rowBytes)
        for (y in 0 until height) {
            source.position(y * rowStride)
            source.get(row, 0, rowBytes)
            packed.put(row)
        }
        packed.rewind()

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.copyPixelsFromBuffer(packed)
        } catch (e: Exception) {
            if (!bitmap.isRecycled) bitmap.recycle()
            Log.d(TAG, "copyPixelsFromBuffer failed: ${e.javaClass.simpleName}")
            return null
        }
        return bitmap
    }

    private fun scaleToLongSide(source: Bitmap, maxLongSide: Int): Bitmap? {
        val longSide = max(source.width, source.height)
        if (longSide <= maxLongSide) return source
        val scale = maxLongSide.toDouble() / longSide
        val targetWidth = max(1, (source.width * scale).roundToInt())
        val targetHeight = max(1, (source.height * scale).roundToInt())
        if (targetWidth == source.width && targetHeight == source.height) return source
        return try {
            Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
        } catch (e: Exception) {
            Log.d(TAG, "scale failed: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun releaseResources(stopProjection: Boolean) {
        var display: VirtualDisplay? = null
        var reader: ImageReader? = null
        var projection: MediaProjection? = null
        var callback: MediaProjection.Callback? = null
        var wasRegistered = false

        synchronized(lock) {
            isRunning = false
            ++generation
            display = virtualDisplay
            reader = imageReader
            projection = mediaProjection
            callback = projectionCallback
            wasRegistered = callbackRegistered
            virtualDisplay = null
            imageReader = null
            mediaProjection = null
            projectionCallback = null
            callbackRegistered = false
            captureWidth = 0
            captureHeight = 0
        }

        val vd = display
        if (vd != null) {
            runCatching { vd.release() }.onFailure {
                Log.d(TAG, "virtualDisplay release failed: ${it.javaClass.simpleName}")
            }
        }
        val mp = projection
        val cb = callback
        if (mp != null) {
            if (stopProjection && wasRegistered) {
                // stop() must happen while the callback is still registered (required API 34+).
                runCatching { mp.stop() }.onFailure {
                    Log.d(TAG, "projection stop failed: ${it.javaClass.simpleName}")
                }
            }
            if (cb != null) {
                runCatching { mp.unregisterCallback(cb) }.onFailure {
                    Log.d(TAG, "projection unregister failed: ${it.javaClass.simpleName}")
                }
            }
        }
        val ir = reader
        if (ir != null) {
            runCatching { ir.close() }.onFailure {
                Log.d(TAG, "imageReader close failed: ${it.javaClass.simpleName}")
            }
        }
    }

    private fun cleanupFailedStart(
        display: VirtualDisplay?,
        reader: ImageReader?,
        projection: MediaProjection?,
        callback: MediaProjection.Callback?,
        registered: Boolean,
    ) {
        if (display != null) safeRelease("virtualDisplay release") { display.release() }
        if (projection != null) {
            if (registered) safeRelease("projection stop") { projection.stop() }
            if (callback != null) safeRelease("projection unregister") { projection.unregisterCallback(callback) }
        }
        if (reader != null) safeRelease("imageReader close") { reader.close() }
    }

    private fun safeRelease(label: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.d(TAG, "$label failed: ${e.javaClass.simpleName}")
        }
    }

    private data class ScreenMetrics(
        val widthPixels: Int,
        val heightPixels: Int,
        val densityDpi: Int,
    )

    private fun readScreenMetrics(): ScreenMetrics {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val windowManager = context.getSystemService(WindowManager::class.java)
                if (windowManager != null) {
                    val bounds = windowManager.currentWindowMetrics.bounds
                    if (bounds.width() > 0 && bounds.height() > 0) {
                        val densityDpi =
                            context.resources.displayMetrics.densityDpi
                                .takeIf { it > 0 }
                                ?: DisplayMetrics.DENSITY_DEFAULT
                        return ScreenMetrics(bounds.width(), bounds.height(), densityDpi)
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "currentWindowMetrics failed: ${e.javaClass.simpleName}")
            }
        }

        val metrics = DisplayMetrics()
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
        }
        if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0 || metrics.densityDpi <= 0) {
            val fallback = context.resources.displayMetrics
            metrics.widthPixels = fallback.widthPixels
            metrics.heightPixels = fallback.heightPixels
            metrics.densityDpi = fallback.densityDpi
        }
        return ScreenMetrics(
            metrics.widthPixels.coerceAtLeast(1),
            metrics.heightPixels.coerceAtLeast(1),
            metrics.densityDpi.takeIf { it > 0 } ?: DisplayMetrics.DENSITY_DEFAULT,
        )
    }

    private fun computeCaptureSize(sourceWidth: Int, sourceHeight: Int, maxLongSide: Int): Pair<Int, Int> {
        val safeWidth = sourceWidth.coerceAtLeast(2)
        val safeHeight = sourceHeight.coerceAtLeast(2)
        val longSide = max(safeWidth, safeHeight)
        val scale = if (longSide > maxLongSide) maxLongSide.toDouble() / longSide else 1.0

        // Floor before rounding down to an even dimension so we never exceed maxLongSide.
        val scaledWidth = floor(safeWidth * scale).toInt().coerceAtLeast(2)
        val scaledHeight = floor(safeHeight * scale).toInt().coerceAtLeast(2)
        val evenWidth = ((scaledWidth / 2) * 2).coerceAtLeast(2)
        val evenHeight = ((scaledHeight / 2) * 2).coerceAtLeast(2)
        return evenWidth to evenHeight
    }

    private fun computeScaledDensityDpi(realDensityDpi: Int, realWidth: Int, captureWidth: Int): Int {
        if (realDensityDpi <= 0) return DisplayMetrics.DENSITY_DEFAULT
        if (realWidth <= 0 || captureWidth <= 0) return realDensityDpi
        val scale = captureWidth.toDouble() / realWidth
        return max(1, (realDensityDpi * scale).roundToInt())
    }

    private companion object {
        const val TAG = "ScreenCaptureManager"
        const val VIRTUAL_DISPLAY_NAME = "DroidDiveCapture"
        const val MAX_IMAGES = 2
        const val ACQUIRE_TIMEOUT_MS = 1200L
        const val ACQUIRE_POLL_MS = 16L
        const val BYTES_PER_PIXEL = 4
        const val DEFAULT_MAX_LONG_SIDE = 1280
        const val MIN_CAPTURE_LONG_SIDE = 2
        const val MAX_CAPTURE_LONG_SIDE = 4096
        const val DEFAULT_JPEG_QUALITY = 70
        const val MIN_JPEG_QUALITY = 30
        const val MAX_JPEG_QUALITY = 90
    }
}
