package dev.droiddive.android.protocol

import kotlinx.serialization.json.JsonObject

/**
 * One function call requested by the model via `toolCall.functionCalls[]`.
 *
 * [id] is nullable because older/partial server payloads may omit it; echo it back in the
 * function response when present. [args] is always an object (empty when the server omitted it).
 */
data class ToolCallItem(
    val id: String?,
    val name: String,
    val args: JsonObject,
)

/** Events emitted by [LiveProtocol.parseServerMessage] from BidiGenerateContent server frames. */
sealed interface ServerEvent {
    /** `setupComplete` — handshake acknowledged; realtime input may now be sent. */
    data object SetupComplete : ServerEvent

    /**
     * `serverContent` — one aggregated content update. A single wire message can carry audio,
     * transcripts, turn flags and interaction status together.
     */
    data class ServerContent(
        val audioChunks: List<ByteArray>,
        val inputTranscript: String?,
        val outputTranscript: String?,
        val turnComplete: Boolean,
        val interrupted: Boolean,
        val generationComplete: Boolean,
        val interactionStatus: String?,
        val modelText: String?,
    ) : ServerEvent

    /** `toolCall.functionCalls[]` — model wants these tools executed. */
    data class ToolCall(val calls: List<ToolCallItem>) : ServerEvent

    /** `toolCallCancellation.ids` — cancel in-flight tool calls with these ids. */
    data class ToolCallCancellation(val ids: List<String>) : ServerEvent

    /** `goAway` — server will disconnect soon; [timeLeft] is a duration string such as "10s". */
    data class GoAway(val timeLeft: String?) : ServerEvent

    /** `sessionResumptionUpdate` — new resumption handle (blank mapped to null) and resumability. */
    data class SessionResumptionUpdate(val newHandle: String?, val resumable: Boolean) : ServerEvent

    /** `usageMetadata` — token counts mapped to Live usage fields. */
    data class UsageMetadata(
        val totalPromptTokens: Int,
        val totalResponseTokens: Int,
        val totalTokenCount: Int,
    ) : ServerEvent

    /** Unrecognized or empty payload; [keys] lists unrecognized top-level keys (possibly empty). */
    data class Unknown(val keys: List<String>) : ServerEvent
}
