package dev.droiddive.android.capture

import dev.droiddive.android.control.SettleResult
import dev.droiddive.android.control.ToolResult
import dev.droiddive.android.control.UiChange
import dev.droiddive.android.control.UiChangeMark
import dev.droiddive.android.control.UiChangeSource
import dev.droiddive.android.worker.WorkerObservation
import dev.droiddive.android.worker.WorkerScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Reads the screen for the worker. Nothing here has a way to reach the voice session. */
class WorkerScreenReader(
    private val changes: UiChangeSource?,
    private val camera: ScreenCamera,
    /** True while the user has this app open. Its screen shows the conversation, so it is never read. */
    private val ownAppInFront: () -> Boolean,
    private val whatIsProtected: () -> String?,
    private val readControls: suspend () -> ToolResult,
) : WorkerScreen {
    override fun mark(): UiChangeMark? = runCatching { changes?.mark() }.getOrNull()

    override fun protectedBy(): String? = whatIsProtected()

    override suspend fun observe(since: UiChangeMark?): WorkerObservation {
        val settle = if (since == null) null else settle(since)
        waitForAnotherApp()
        var pair = capture()
        // The image and the controls must show the same screen, or the model aims at old positions.
        if (pair.changedMeanwhile || ownAppInFront()) {
            waitForAnotherApp()
            pair = capture()
        }
        if (ownAppInFront()) return nothing(settle)
        val controls = pair.controls?.takeIf { it.ok }?.data
        return WorkerObservation(
            observationId = controls?.get("observation_id")?.jsonPrimitive?.contentOrNull,
            change = settle?.change ?: UiChange.UNKNOWN,
            settled = (settle?.settled ?: (since == null)) && !pair.changedMeanwhile,
            frame = pair.shot.status,
            jpeg = pair.shot.frame?.jpeg,
            controls = controls,
        )
    }

    private fun nothing(settle: SettleResult?) =
        WorkerObservation(
            observationId = null,
            change = settle?.change ?: UiChange.UNKNOWN,
            settled = false,
            frame = FrameStatus.UNAVAILABLE,
            jpeg = null,
            controls = null,
        )

    private suspend fun waitForAnotherApp() {
        var waited = 0L
        while (ownAppInFront()) {
            if (waited >= MAX_OWN_APP_WAIT_MS) return
            delay(OWN_APP_POLL_MS)
            waited += OWN_APP_POLL_MS
        }
        if (waited > 0L) delay(APP_SWITCH_MS)
    }

    private class Pair(val shot: ScreenCamera.Shot, val controls: ToolResult?, val changedMeanwhile: Boolean)

    private suspend fun capture(): Pair {
        val before = mark()?.sequence
        val shot = camera.takeForWorker()
        val controls = orNull { readControls() }
        return Pair(shot, controls, changedMeanwhile = mark()?.sequence != before)
    }

    private suspend fun settle(since: UiChangeMark): SettleResult? {
        val result = changes?.let { source -> orNull { source.awaitSettled(since) } }
        if (result == null) delay(ScreenObserver.FALLBACK_SETTLE_MS)
        return result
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
        /** After this the task is told that the screen cannot be seen. */
        const val MAX_OWN_APP_WAIT_MS = 60_000L
        private const val OWN_APP_POLL_MS = 200L

        /** Time for the switching animation. */
        private const val APP_SWITCH_MS = 500L
    }
}
