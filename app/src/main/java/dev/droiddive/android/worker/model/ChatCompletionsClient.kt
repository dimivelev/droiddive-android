package dev.droiddive.android.worker.model

import dev.droiddive.android.BuildConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * [WorkerModel] over any OpenAI-style `POST {address}/chat/completions`.
 *
 * Messages for the user are fixed texts. They never quote the server, which could echo the key or
 * the screen. Nothing is logged.
 */
class ChatCompletionsClient(
    private val endpoint: Endpoint,
    private val apiKey: String,
    private val thinking: ThinkingControl,
    forceTool: Boolean = true,
    private val sendImages: Boolean = true,
    private val onForceRejected: () -> Unit = {},
    private val timeoutMs: Long = STEP_TIMEOUT_MS,
    private val backoffMs: List<Long> = listOf(500, 1_500),
    http: OkHttpClient = sharedHttp,
) : WorkerModel {
    private val http =
        http.newBuilder()
            // A redirect could send the screenshot and the key to another host.
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

    @Volatile private var forceTool = forceTool

    override suspend fun decide(request: ModelRequest): ModelReply {
        val first = step(request)
        if (first !is ModelReply.Failed) return first
        val note =
            when (first.kind) {
                ModelFailure.MALFORMED -> "Your last answer was not usable. Answer with exactly one valid tool call."
                ModelFailure.REFUSED -> "Your last answer was a refusal. Answer with exactly one tool call; if the task must not be done, use the tool that reports this."
                else -> return first
            }
        val retry =
            ModelRequest(
                request.sessionId,
                request.system,
                request.tools,
                request.userText + "\n\n" + note,
                request.imageJpeg,
            )
        return step(retry)
    }

    /** One answer, with retries for temporary failures and for a refused `tool_choice`. */
    private suspend fun step(request: ModelRequest): ModelReply {
        var retries = 0
        while (true) {
            val forced = forceTool
            when (val answer = send(request, forced, thinking)) {
                is Answer.Message -> return readAction(answer.message, answer.finishReason, request.tools)
                is Answer.Error -> {
                    if (forced && answer.mentionsToolChoice) {
                        forceTool = false
                        onForceRejected()
                        continue
                    }
                    if (!answer.temporary || retries >= backoffMs.size) return answer.failure
                    delay(maxOf(backoffMs[retries++], answer.retryAfterMs))
                }
            }
        }
    }

    internal sealed interface Answer {
        class Message(val message: JsonObject, val finishReason: String?, val usage: JsonObject?) : Answer

        class Error(
            val failure: ModelReply.Failed,
            val temporary: Boolean = false,
            val mentionsToolChoice: Boolean = false,
            val retryAfterMs: Long = 0,
        ) : Answer
    }

    /** Exactly one HTTP request. */
    internal suspend fun send(request: ModelRequest, forced: Boolean, thinking: ThinkingControl): Answer {
        val httpRequest =
            Request.Builder()
                .url(endpoint.completionsUrl)
                .apply { endpoint.headers.forEach { (name, value) -> header(name, value) } }
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $apiKey")
                .apply {
                    if (endpoint.host == OPENCODE_HOST) {
                        header("x-opencode-session", request.sessionId.filter { it.code in 0x21..0x7E }.take(128))
                    }
                }
                .post(body(request, forced, thinking).toString().toByteArray().toRequestBody(JSON_TYPE))
                .build()
        return execute(httpRequest)
    }

    private fun body(request: ModelRequest, forced: Boolean, thinking: ThinkingControl): JsonObject =
        buildJsonObject {
            endpoint.extraBody.forEach { (name, value) -> put(name, value) }
            thinking.fields.forEach { (name, value) -> put(name, value) }
            put("model", endpoint.model)
            put("stream", false)
            if (request.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    request.tools.forEach { tool ->
                        addJsonObject {
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", tool.parameters)
                            }
                        }
                    }
                }
                put("tool_choice", if (forced) "required" else "auto")
            }
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", request.system)
                }
                addJsonObject {
                    put("role", "user")
                    val image = request.imageJpeg?.takeIf { sendImages }
                    if (image == null) {
                        val removed = if (request.imageJpeg != null) "\n\nNo picture is available. Rely on the list." else ""
                        put("content", request.userText + removed)
                    } else {
                        putJsonArray("content") {
                            addJsonObject {
                                put("type", "text")
                                put("text", request.userText)
                            }
                            addJsonObject {
                                put("type", "image_url")
                                putJsonObject("image_url") {
                                    put("url", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(image))
                                }
                            }
                        }
                    }
                }
            }
        }

    private suspend fun execute(request: Request): Answer =
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        continuation.resume(NO_ANSWER)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val answer =
                            try {
                                response.use(::read)
                            } catch (_: IOException) {
                                NO_ANSWER
                            }
                        continuation.resume(answer)
                    }
                },
            )
        }

    private fun read(response: Response): Answer {
        val source = response.body.source()
        if (source.request(MAX_ANSWER_BYTES + 1)) return malformed("The task model's answer was too long.")
        val json = parseObject(source.readUtf8())
        val error = json?.get("error")?.takeIf { it !is JsonNull }
        // Gateways may report a provider's failure inside a 200 answer.
        if (!response.isSuccessful || error != null) {
            val inner = ((error as? JsonObject)?.get("code") as? JsonPrimitive)?.intOrNull?.takeIf { it in 400..599 }
            val status = if (response.isSuccessful) inner ?: 502 else response.code
            val retryAfter = response.header("Retry-After")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 0.0
            return classify(status, (error ?: json).toString().lowercase(), (retryAfter * 1000).toLong())
        }
        val choice = (json?.get("choices") as? JsonArray)?.firstOrNull() as? JsonObject
        val message = choice?.get("message") as? JsonObject ?: return malformed(NOT_USABLE)
        return Answer.Message(message, choice.string("finish_reason"), json["usage"] as? JsonObject)
    }

    private fun malformed(text: String) = Answer.Error(ModelReply.Failed(ModelFailure.MALFORMED, text))

    private fun classify(status: Int, body: String, retryAfterMs: Long): Answer.Error {
        fun fail(kind: ModelFailure, text: String) = Answer.Error(ModelReply.Failed(kind, text))
        val host = endpoint.host
        val toolChoice = status in listOf(400, 404, 422) && ("tool_choice" in body || "tool choice" in body)
        return when {
            status in 300..399 ->
                fail(ModelFailure.UNSUPPORTED, "$host redirects to another address. DroidDive does not follow redirects. Check the address in Settings.")
            status == 402 || (status in PLAN_STATUS && PLAN_WORDS.any { it in body }) ->
                fail(ModelFailure.PLAN_LIMIT, "Your plan limit at $host is reached or there is no credit left. Check your account there.")
            status == 401 -> fail(ModelFailure.AUTH, "$host did not accept the key. Check the task model key in Settings.")
            status == 403 ->
                fail(ModelFailure.AUTH, "$host refused access. The key may not include this model, or the account may be restricted.")
            status == 429 ->
                Answer.Error(
                    ModelReply.Failed(
                        ModelFailure.RATE_LIMIT,
                        "$host is limiting requests. Wait a little and try again. If it keeps happening, your plan limit may be reached.",
                    ),
                    // A long wait means more than a short burst limit, so retrying now is useless.
                    temporary = retryAfterMs <= MAX_WAIT_MS,
                    retryAfterMs = retryAfterMs,
                )
            status == 408 || status >= 500 ->
                Answer.Error(
                    ModelReply.Failed(ModelFailure.NETWORK, "$host has a problem right now (error $status). Try again later."),
                    temporary = retryAfterMs <= MAX_WAIT_MS,
                    retryAfterMs = retryAfterMs,
                )
            status == 404 ->
                Answer.Error(
                    ModelReply.Failed(
                        ModelFailure.UNSUPPORTED,
                        "$host does not know this address or model. Check both in Settings.",
                    ),
                    mentionsToolChoice = toolChoice,
                )
            else ->
                Answer.Error(
                    ModelReply.Failed(
                        ModelFailure.UNSUPPORTED,
                        "$host did not accept the request (error $status). Run \"Test connection\" in Settings.",
                    ),
                    mentionsToolChoice = toolChoice,
                )
        }
    }

    companion object {
        const val STEP_TIMEOUT_MS = 20_000L
        val USER_AGENT = "DroidDive-Android/${BuildConfig.VERSION_NAME}"

        private const val OPENCODE_HOST = "opencode.ai"
        private const val MAX_ANSWER_BYTES = 2_000_000L
        private const val MAX_WAIT_MS = 10_000L

        // Not 400: such an answer may quote the request, and so the screen.
        private val PLAN_STATUS = setOf(401, 403, 429)
        private const val NOT_USABLE = "The task model gave an answer DroidDive cannot use."
        private val JSON_TYPE = "application/json".toMediaType()

        // Deliberately specific: "quota", "billing" or "rate limit reached" can also mean a per-minute limit.
        private val PLAN_WORDS =
            listOf(
                "insufficient_quota", "insufficient balance", "insufficient_balance", "insufficient credit",
                "insufficient funds", "usage limit", "usage_limit", "usagelimit", "plan limit", "monthly limit",
                "weekly limit", "5-hour limit", "5 hour limit",
            )

        private val NO_ANSWER =
            Answer.Error(
                ModelReply.Failed(ModelFailure.NETWORK, "The task model did not answer. Check the connection and try again."),
                temporary = true,
            )

        /** One connection pool for the app. No cache, cookies or logging. */
        val sharedHttp: OkHttpClient by lazy {
            OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).build()
        }

        internal fun readAction(message: JsonObject, finishReason: String?, tools: List<ToolSpec>): ModelReply {
            fun unusable() = ModelReply.Failed(ModelFailure.MALFORMED, NOT_USABLE)
            if (finishReason == "content_filter" || !message.string("refusal").isNullOrBlank()) {
                return ModelReply.Failed(ModelFailure.REFUSED, "The task model refused this step.")
            }
            val calls = (message["tool_calls"] as? JsonArray).orEmpty()
            val function = (calls.firstOrNull() as? JsonObject)?.get("function") as? JsonObject ?: return unusable()
            val name = function.string("name")?.takeIf { name -> tools.any { it.name == name } } ?: return unusable()
            val arguments =
                when (val raw = function["arguments"]) {
                    is JsonObject -> raw
                    is JsonPrimitive -> raw.contentOrNull.orEmpty().ifBlank { "{}" }.let(::parseObject)
                    null -> JsonObject(emptyMap())
                    else -> null
                } ?: return unusable()
            return ModelReply.Action(ModelToolCall(name, arguments), ignoredCalls = calls.size - 1)
        }

        /** Reasoning tokens in [usage], or null when the provider does not report them. */
        internal fun reasoningTokens(usage: JsonObject?): Int? {
            fun JsonElement?.number(name: String) =
                ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.doubleOrNull?.toInt()
            return usage?.get("completion_tokens_details").number("reasoning_tokens")
                ?: (usage?.get("opencode") as? JsonObject)?.get("tokens").number("reasoning")
        }

        internal fun hasReasoningText(message: JsonObject): Boolean =
            listOf("reasoning_content", "reasoning").any { !message.string(it).isNullOrBlank() } ||
                !(message["reasoning_details"] as? JsonArray).isNullOrEmpty()

        private fun parseObject(text: String): JsonObject? =
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

        private fun JsonObject.string(name: String): String? = (get(name) as? JsonPrimitive)?.textOrNull
    }
}
