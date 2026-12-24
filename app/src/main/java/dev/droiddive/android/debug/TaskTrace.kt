package dev.droiddive.android.debug

import dev.droiddive.android.agent.AgentToolCatalog
import dev.droiddive.android.capture.FrameStatus
import dev.droiddive.android.control.UiChange
import java.io.File

/** How a tool call ended. */
enum class StepOutcome {
    OK,
    FAILED,
    NOT_EXECUTED,
    CANCELLED_BEFORE_START,
    CANCELLED_MAY_HAVE_RUN,
    CANCELLED_AFTER_RUN,
}

/**
 * Debug-build record of what the action loop did and how long it took, one JSON object per line.
 *
 * It accepts only numbers, enums and declared tool names. Arguments, results, screen text, typed
 * text, speech and keys cannot be passed in, so they cannot leak into the file.
 */
class TaskTrace internal constructor(
    private val nowMs: () -> Long,
    private val write: (String) -> Unit,
) {
    private val startedAtMs = nowMs()
    private var step = 0

    @Synchronized
    fun userTurn() = line("\"event\":\"user_turn\"")

    @Synchronized
    fun interrupted(byStop: Boolean) = line("\"event\":\"interrupted\",\"by_stop\":$byStop")

    @Synchronized
    fun step(
        tool: String,
        outcome: StepOutcome,
        actionMs: Long,
        settleMs: Long? = null,
        totalMs: Long,
        change: UiChange? = null,
        frame: FrameStatus? = null,
    ) {
        step++
        val name = if (tool in AgentToolCatalog.names()) tool else "unknown"
        line(
            buildString {
                append("\"event\":\"step\",\"step\":$step,\"tool\":\"$name\",\"outcome\":\"$outcome\"")
                append(",\"action_ms\":$actionMs,\"total_ms\":$totalMs")
                if (settleMs != null) append(",\"settle_ms\":$settleMs")
                if (change != null) append(",\"change\":\"$change\"")
                if (frame != null) append(",\"frame\":\"$frame\"")
            },
        )
    }

    private fun line(fields: String) {
        runCatching { write("{\"t_ms\":${nowMs() - startedAtMs},$fields}\n") }
    }

    companion object {
        private const val MAX_FILES = 20

        /** Writes to a new file in [directory], keeping the newest [MAX_FILES]. */
        fun toFile(directory: File, wallClockMs: Long, nowMs: () -> Long): TaskTrace {
            val file = File(directory, "trace-$wallClockMs.jsonl")
            runCatching {
                directory.mkdirs()
                directory
                    .listFiles { candidate -> candidate.name.startsWith("trace-") }
                    .orEmpty()
                    .sortedByDescending { it.name }
                    .drop(MAX_FILES - 1)
                    .forEach { it.delete() }
            }
            return TaskTrace(nowMs) { file.appendText(it) }
        }
    }
}
