package dev.droiddive.android.worker.model

import kotlinx.serialization.json.JsonObject

/** One function tool offered to the worker model. [parameters] is a JSON schema object. */
data class ToolSpec(val name: String, val description: String, val parameters: JsonObject)

/** One self-contained step. [sessionId] is random and constant for one task. */
class ModelRequest(
    val sessionId: String,
    val system: String,
    val tools: List<ToolSpec>,
    val userText: String,
    val imageJpeg: ByteArray?,
)

data class ModelToolCall(val name: String, val arguments: JsonObject)

enum class ModelFailure { NETWORK, RATE_LIMIT, PLAN_LIMIT, AUTH, UNSUPPORTED, MALFORMED, REFUSED, NOT_CONFIGURED }

sealed interface ModelReply {
    /** The first tool call. [ignoredCalls] counts further calls, which must not be executed. */
    data class Action(val call: ModelToolCall, val ignoredCalls: Int = 0) : ModelReply

    /** Final failure, after the client's own retries. [userMessage] contains no key or screen text. */
    data class Failed(val kind: ModelFailure, val userMessage: String) : ModelReply
}

/** Decides the next action. Cancelling the caller cancels the HTTP call. */
interface WorkerModel {
    suspend fun decide(request: ModelRequest): ModelReply
}
