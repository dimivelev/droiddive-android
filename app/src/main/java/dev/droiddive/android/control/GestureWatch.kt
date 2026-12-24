package dev.droiddive.android.control

import java.util.concurrent.atomic.AtomicBoolean

/** How a gesture ended. */
enum class GestureResult {
    DONE,

    /** It never reached the screen. */
    REFUSED,

    /** Android took it but did not report that it finished, so it may have had an effect. */
    UNCONFIRMED,
}

/** Turns the signals about one gesture into a single [GestureResult]; the first one counts. */
internal class GestureWatch(private val onResult: (GestureResult) -> Unit) {
    private val finished = AtomicBoolean(false)

    @Volatile
    private var handedOver = false

    val isFinished: Boolean get() = finished.get()

    /** Call right before giving the gesture to Android. */
    fun handingOver() {
        handedOver = true
    }

    /** Android, or our own check before the hand-over, said no. */
    fun refused() = finish(GestureResult.REFUSED)

    fun completed() = finish(GestureResult.DONE)

    /** Cut short, timed out or failed: harmless only if Android never had the gesture. */
    fun stopped() = finish(if (handedOver) GestureResult.UNCONFIRMED else GestureResult.REFUSED)

    /** The caller is gone; report nothing any more. */
    fun abandon() {
        finished.set(true)
    }

    private fun finish(result: GestureResult) {
        if (finished.compareAndSet(false, true)) onResult(result)
    }
}
