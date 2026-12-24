package dev.droiddive.android.capture

import dev.droiddive.android.control.ToolResult
import dev.droiddive.android.control.UiChange
import dev.droiddive.android.control.UiChangeMark
import dev.droiddive.android.control.UiChangeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/** What happened to the screen frame that belongs to an observation. */
enum class FrameStatus {
    /** A new frame, taken after the action, was sent. */
    SENT,

    /** No new image exists and nothing changed since the last frame, so that frame is current. */
    UNCHANGED,

    /** No frame was taken because a protected app or system panel is visible. */
    BLOCKED,

    /** No current frame could be captured or sent. */
    UNAVAILABLE,
}

/** The screen as it was after one action. [controls] is null when the control list is not readable. */
data class Observation(
    val change: UiChange,
    val settled: Boolean,
    val settleMs: Long,
    val frame: FrameStatus,
    val controls: ToolResult?,
)

/**
 * Owns every frame sent to the model: the periodic ones, and the one that follows each action.
 *
 * Periodic frames pause while an action runs, and captures are serialized. A frame taken before an
 * action therefore can never be sent after the frame that shows its result.
 */
class ScreenObserver(
    private val changes: UiChangeSource?,
    private val captureFrame: suspend () -> CapturedFrame?,
    private val sendFrame: (ByteArray) -> Boolean,
    private val readControls: suspend () -> ToolResult,
    private val mayCapture: () -> Boolean,
    private val nowMs: () -> Long,
    private val minFrameIntervalMs: Long = MIN_FRAME_INTERVAL_MS,
) {
    private val frameMutex = Mutex()
    private val actionsRunning = AtomicInteger(0)

    /** Change sequence just before the last sent frame was captured. Guarded by [frameMutex]. */
    private var lastFrameSequence: Long? = null

    @Volatile
    var lastFrameSentAtMs: Long? = null
        private set

    fun mark(): UiChangeMark? = runCatching { changes?.mark() }.getOrNull()

    /** Runs [block] with periodic frames paused. */
    suspend fun <T> duringAction(block: suspend () -> T): T {
        actionsRunning.incrementAndGet()
        try {
            return block()
        } finally {
            actionsRunning.decrementAndGet()
        }
    }

    /** Sends a frame unless an action is running or capture is not allowed. */
    suspend fun sendPeriodicFrame(): Boolean {
        if (actionsRunning.get() > 0) return false
        return frameMutex.withLock {
            captureAndSend(canSend = { actionsRunning.get() == 0 }) == FrameStatus.SENT
        }
    }

    /** Waits for the UI to settle after the action marked by [since], then observes it. */
    suspend fun observeAfterAction(since: UiChangeMark?): Observation {
        val startedAt = nowMs()
        val settle =
            if (changes == null || since == null) {
                null
            } else {
                orNull { changes.awaitSettled(since) }
            }
        if (settle == null) delay(FALLBACK_SETTLE_MS)
        val settleMs = nowMs() - startedAt

        val frame =
            frameMutex.withLock {
                val sentAt = lastFrameSentAtMs
                if (sentAt != null) delay((sentAt + minFrameIntervalMs - nowMs()).coerceIn(0L, minFrameIntervalMs))
                captureAndSend(canSend = { true })
            }
        val controls = orNull { readControls() }?.takeIf { it.ok }
        return Observation(
            change = settle?.change ?: UiChange.UNKNOWN,
            settled = settle?.settled ?: false,
            settleMs = settleMs,
            frame = frame,
            controls = controls,
        )
    }

    private suspend fun captureAndSend(canSend: () -> Boolean): FrameStatus {
        if (!mayCapture()) return FrameStatus.BLOCKED
        val sequence = mark()?.sequence
        val frame = orNull { captureFrame() }
        if (!mayCapture()) return FrameStatus.BLOCKED
        if (frame == null) {
            // MediaProjection delivers no image for a still screen.
            return if (sequence != null && sequence == lastFrameSequence && mark()?.sequence == sequence) {
                FrameStatus.UNCHANGED
            } else {
                FrameStatus.UNAVAILABLE
            }
        }
        if (!canSend() || !sendFrame(frame.jpeg)) return FrameStatus.UNAVAILABLE
        lastFrameSequence = sequence
        lastFrameSentAtMs = nowMs()
        return FrameStatus.SENT
    }

    private suspend fun <T : Any> orNull(block: suspend () -> T?): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    companion object {
        /** The Live API accepts at most one video frame per second. */
        const val MIN_FRAME_INTERVAL_MS = 1_000L

        /** Used when the UI cannot report changes. */
        const val FALLBACK_SETTLE_MS = 600L
    }
}
