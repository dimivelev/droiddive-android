package dev.droiddive.android.worker

import dev.droiddive.android.capture.FrameStatus
import dev.droiddive.android.control.UiChange
import dev.droiddive.android.control.UiChangeMark
import kotlinx.serialization.json.JsonObject

/**
 * The screen as the worker sees it. [controls] is the get_ui_tree data, including observation_id.
 * [jpeg] is null when [frame] says that no current image may or can be used.
 */
class WorkerObservation(
    val observationId: String?,
    val change: UiChange,
    val settled: Boolean,
    val frame: FrameStatus,
    val jpeg: ByteArray?,
    val controls: JsonObject?,
)

/** Screen access for the worker. Nothing read here is sent to the voice model. */
interface WorkerScreen {
    fun mark(): UiChangeMark?

    /** Settles first when [since] is given, then captures screenshot and controls together. */
    suspend fun observe(since: UiChangeMark?): WorkerObservation

    /** What must not be seen now, in words for the user, or null if the screen may be seen. */
    fun protectedBy(): String?
}
