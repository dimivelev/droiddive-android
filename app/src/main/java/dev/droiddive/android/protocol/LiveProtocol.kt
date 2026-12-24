package dev.droiddive.android.protocol

import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.SettingsValidation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.util.Base64

/**
 * Wire protocol for Gemini 4 Live over BidiGenerateContent WebSockets (v1beta).
 *
 * Field names verified against the official reference on 2026-12-17:
 * - https://ai.google.dev/api/live (BidiGenerateContentSetup, ServerMessage, data models)
 * - https://ai.google.dev/api/generate-content (GenerationConfig, SpeechConfig, ThinkingConfig)
 *
 * Parsing is intentionally lenient: incoming messages may use camelCase or snake_case, and
 * malformed frames never throw — [parseServerMessage] returns an empty list for invalid JSON,
 * [ServerEvent.Unknown] for empty/unrecognized objects, and [ServerEvent.ServerContent] still
 * decodes whatever fields it can (bad base64 chunks are dropped).
 */
object LiveProtocol {
    const val MODEL: String = "gemini-4-live"

    const val DEFAULT_WS_BASE: String =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    private const val INPUT_AUDIO_MIME = "audio/pcm;rate=16000"
    private const val VIDEO_MIME = "image/jpeg"

    private val EMPTY_OBJECT = JsonObject(emptyMap())

    /**
     * Builds the authenticated WebSocket URL: `"$baseUrl?key=" + percentEncoded(apiKey)`.
     *
     * @throws IllegalArgumentException if [apiKey] is blank.
     */
    fun endpoint(apiKey: String, baseUrl: String = DEFAULT_WS_BASE): String {
        require(apiKey.isNotBlank()) { "API key must not be blank" }
        val encoded = URLEncoder.encode(apiKey, "UTF-8").replace("+", "%20")
        return "$baseUrl?key=$encoded"
    }

    /**
     * Builds the first client message: `{"setup": {...}}`.
     *
     * Notes:
     * - [AppSettings] is normalized through [SettingsValidation.normalize] first, then the model is
     *   forced into `models/{model}` form with a fallback to [MODEL].
     * - `thinkingConfig.thinkingLevel` is sent for every level (uppercase enum name, as required by
     *   BidiGenerateContent); MINIMAL is valid and is the default fast mode.
     * - `proactivity` is omitted unless `settings.proactiveVideo` is true (avoids redundant setup
     *   fields); when enabled, both `proactiveAudio: true` and `proactiveVideo: true` are sent.
     * - `sessionResumption` is only included when [sessionResumptionHandle] is non-blank, or empty
     *   when [resumable] asks the server for handles.
     * - `realtimeInputConfig` keeps automatic activity detection enabled with low start/end speech
     *   sensitivity, 80 ms prefix padding and 650 ms silence duration to suppress false/echo VAD
     *   triggers (alpha.2), with `activityHandling: START_OF_ACTIVITY_INTERRUPTS` (barge-in) and
     *   `turnCoverage: TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO`.
     * - [tools] may be either already-wrapped `Tool` objects (e.g. `[{"functionDeclarations": [...]}]`)
     *   or raw function declarations from `AgentToolCatalog.declarations(...)`; raw declarations are
     *   wrapped in a single `{"functionDeclarations": [...]}` Tool as required by the Live API.
     */
    fun buildSetup(
        settings: AppSettings,
        tools: JsonArray,
        systemPrompt: String,
        sessionResumptionHandle: String? = null,
        resumable: Boolean = false,
    ): JsonObject {
        val normalized = SettingsValidation.normalize(settings)
        val model = normalizedModel(normalized.model)
        val voiceName = normalized.voiceName.trim().ifEmpty { AppSettings.DEFAULT_VOICE }
        val handle = sessionResumptionHandle?.trim().orEmpty()

        val setup = buildJsonObject {
            put("model", model)
            put(
                "generationConfig",
                buildJsonObject {
                    put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                    put(
                        "speechConfig",
                        buildJsonObject {
                            put(
                                "voiceConfig",
                                buildJsonObject {
                                    put(
                                        "prebuiltVoiceConfig",
                                        buildJsonObject {
                                            put("voiceName", voiceName)
                                        },
                                    )
                                },
                            )
                        },
                    )
                    put(
                        "thinkingConfig",
                        buildJsonObject {
                            put("thinkingLevel", normalized.thinkingLevel.name)
                        },
                    )
                },
            )
            put(
                "systemInstruction",
                buildJsonObject {
                    put(
                        "parts",
                        buildJsonArray {
                            add(buildJsonObject { put("text", systemPrompt) })
                        },
                    )
                },
            )
            if (tools.isNotEmpty()) {
                put("tools", normalizeTools(tools))
            }
            put("inputAudioTranscription", buildJsonObject { })
            put("outputAudioTranscription", buildJsonObject { })
            put(
                "realtimeInputConfig",
                buildJsonObject {
                    put(
                        "automaticActivityDetection",
                        buildJsonObject {
                            put("disabled", false)
                            put("startOfSpeechSensitivity", "START_SENSITIVITY_LOW")
                            put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                            put("prefixPaddingMs", 80)
                            put("silenceDurationMs", 650)
                        },
                    )
                    put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
                    put("turnCoverage", "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO")
                },
            )
            if (normalized.proactiveVideo) {
                put(
                    "proactivity",
                    buildJsonObject {
                        put("proactiveAudio", true)
                        put("proactiveVideo", true)
                    },
                )
            }
            if (handle.isNotEmpty() || resumable) {
                put(
                    "sessionResumption",
                    buildJsonObject {
                        if (handle.isNotEmpty()) put("handle", handle)
                    },
                )
            }
            put(
                "contextWindowCompression",
                buildJsonObject {
                    put("slidingWindow", buildJsonObject { })
                },
            )
        }
        return buildJsonObject { put("setup", setup) }
    }

    /** Raw 16 kHz mono little-endian PCM16 microphone chunk as a `realtimeInput.audio` Blob. */
    fun audioInputMessage(pcm16: ByteArray): JsonObject =
        buildJsonObject {
            put(
                "realtimeInput",
                buildJsonObject {
                    put(
                        "audio",
                        buildJsonObject {
                            put("data", Base64.getEncoder().encodeToString(pcm16))
                            put("mimeType", INPUT_AUDIO_MIME)
                        },
                    )
                },
            )
        }

    /** JPEG screen frame as a `realtimeInput.video` Blob (`image/jpeg`). */
    fun videoInputMessage(jpeg: ByteArray): JsonObject =
        buildJsonObject {
            put(
                "realtimeInput",
                buildJsonObject {
                    put(
                        "video",
                        buildJsonObject {
                            put("data", Base64.getEncoder().encodeToString(jpeg))
                            put("mimeType", VIDEO_MIME)
                        },
                    )
                },
            )
        }

    /** Free-form realtime text input (`realtimeInput.text`). */
    fun textInputMessage(text: String): JsonObject =
        buildJsonObject {
            put(
                "realtimeInput",
                buildJsonObject {
                    put("text", text)
                },
            )
        }

    /**
     * Text from the app itself as `clientContent`. Interrupts whatever the model is saying. With
     * [answer] the model replies at once; otherwise it only knows the text from then on.
     */
    fun contextMessage(text: String, answer: Boolean): JsonObject =
        buildJsonObject {
            put(
                "clientContent",
                buildJsonObject {
                    put(
                        "turns",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("role", "user")
                                    put("parts", buildJsonArray { add(buildJsonObject { put("text", text) }) })
                                },
                            )
                        },
                    )
                    put("turnComplete", answer)
                },
            )
        }

    /** Signals that the microphone audio stream ended (`realtimeInput.audioStreamEnd = true`). */
    fun audioStreamEndMessage(): JsonObject =
        buildJsonObject {
            put(
                "realtimeInput",
                buildJsonObject {
                    put("audioStreamEnd", true)
                },
            )
        }

    /** Replies to one or more tool calls: `toolResponse.functionResponses`. */
    fun toolResponseMessage(responses: JsonArray): JsonObject =
        buildJsonObject {
            put(
                "toolResponse",
                buildJsonObject {
                    put("functionResponses", responses)
                },
            )
        }

    /**
     * Parses one server frame into zero or more [ServerEvent]s. A frame may contain multiple
     * recognized keys; they are emitted in wire order.
     *
     * - Malformed JSON, blank strings and non-object JSON return an empty list (never throws).
     * - `{}` returns `Unknown(emptyList())`; a frame with only unrecognized keys returns
     *   `Unknown(keys)`. If at least one key is recognized, unrecognized extra keys are ignored.
     * - Both camelCase and snake_case field/object names are accepted on input.
     * - `serverContent` always yields exactly one aggregated [ServerEvent.ServerContent].
     */
    fun parseServerMessage(raw: String): List<ServerEvent> {
        if (raw.isBlank()) return emptyList()
        val root = try {
            Json.parseToJsonElement(raw)
        } catch (_: Exception) {
            return emptyList()
        } as? JsonObject ?: return emptyList()

        val events = mutableListOf<ServerEvent>()
        val unknownKeys = mutableListOf<String>()

        for ((key, value) in root) {
            when (key.normKey()) {
                "setupcomplete" -> events.add(ServerEvent.SetupComplete)
                "servercontent" -> {
                    if (value is JsonObject) {
                        events.add(parseServerContent(value))
                    } else {
                        unknownKeys.add(key)
                    }
                }
                "toolcall" -> {
                    if (value is JsonObject) {
                        events.add(parseToolCall(value))
                    } else {
                        unknownKeys.add(key)
                    }
                }
                "toolcallcancellation" -> {
                    if (value is JsonObject) {
                        events.add(parseToolCallCancellation(value))
                    } else {
                        unknownKeys.add(key)
                    }
                }
                "goaway" -> {
                    when (value) {
                        is JsonObject -> {
                            val timeLeft = value.stringField("timeLeft")?.takeIf { it.isNotBlank() }
                            events.add(ServerEvent.GoAway(timeLeft))
                        }
                        is JsonPrimitive -> {
                            val timeLeft = value.contentOrNull?.takeIf { it.isNotBlank() }
                            events.add(ServerEvent.GoAway(timeLeft))
                        }
                        else -> unknownKeys.add(key)
                    }
                }
                "sessionresumptionupdate" -> {
                    if (value is JsonObject) {
                        events.add(parseSessionResumptionUpdate(value))
                    } else {
                        unknownKeys.add(key)
                    }
                }
                "usagemetadata" -> {
                    if (value is JsonObject) {
                        events.add(parseUsageMetadata(value))
                    } else {
                        unknownKeys.add(key)
                    }
                }
                else -> unknownKeys.add(key)
            }
        }

        if (events.isEmpty()) {
            return listOf(ServerEvent.Unknown(unknownKeys.toList()))
        }
        return events
    }

    private fun normalizedModel(rawModel: String): String {
        val cleaned = rawModel.trim().ifEmpty { MODEL }
        val bare = cleaned.removePrefix("models/").trim().ifEmpty { MODEL }
        return "models/$bare"
    }

    /** Top-level `Tool` keys; their presence means the caller already passed `Tool` objects. */
    private val TOOL_WRAPPER_KEYS =
        setOf(
            "functiondeclarations",
            "googlesearch",
            "googlesearchretrieval",
            "codeexecution",
            "urlcontext",
            "filesearch",
            "googlemaps",
        )

    private fun normalizeTools(tools: JsonArray): JsonArray {
        val alreadyToolObjects =
            tools.any { element ->
                val obj = element as? JsonObject ?: return@any false
                obj.keys.any { it.normKey() in TOOL_WRAPPER_KEYS }
            }
        if (alreadyToolObjects) return tools
        return buildJsonArray {
            add(buildJsonObject { put("functionDeclarations", tools) })
        }
    }

    private fun parseServerContent(obj: JsonObject): ServerEvent.ServerContent {
        val audioChunks = mutableListOf<ByteArray>()
        val textParts = mutableListOf<String>()

        val modelTurn = obj.field("modelTurn") as? JsonObject
        val parts = when (val partsElement = modelTurn?.field("parts")) {
            is JsonArray -> partsElement.filterIsInstance<JsonObject>()
            is JsonObject -> listOf(partsElement)
            else -> emptyList()
        }

        for (part in parts) {
            val inlineData = part.field("inlineData") as? JsonObject
            if (inlineData != null) {
                val mimeType = inlineData.stringField("mimeType")?.trim()?.lowercase()
                val data = inlineData.stringField("data")
                val isAudio = mimeType.isNullOrEmpty() || mimeType.startsWith("audio/")
                if (isAudio && data != null) {
                    val decoded = decodeBase64(data)
                    if (decoded != null && decoded.isNotEmpty()) {
                        audioChunks.add(decoded)
                    }
                }
            }
            val text = part.stringField("text")
            if (!text.isNullOrEmpty()) {
                textParts.add(text)
            }
        }

        val interrupted = obj.booleanField("interrupted") || hasInterruptionSignal(obj.field("interruption"))
        val interactionStatus = parseInteractionStatus(obj.field("interactionStatus"))

        return ServerEvent.ServerContent(
            audioChunks = audioChunks,
            inputTranscript = obj.transcriptField("inputTranscription"),
            outputTranscript = obj.transcriptField("outputTranscription"),
            turnComplete = obj.booleanField("turnComplete"),
            interrupted = interrupted,
            generationComplete = obj.booleanField("generationComplete"),
            interactionStatus = interactionStatus,
            modelText = textParts.takeIf { it.isNotEmpty() }?.joinToString(""),
        )
    }

    private fun parseToolCall(obj: JsonObject): ServerEvent.ToolCall {
        val callsElement = obj.field("functionCalls", "function_calls", "calls")
        val callObjects = when (callsElement) {
            is JsonArray -> callsElement.filterIsInstance<JsonObject>()
            is JsonObject -> listOf(callsElement)
            else -> emptyList()
        }
        val calls = callObjects.map { call ->
            val args = call.field("args") as? JsonObject ?: EMPTY_OBJECT
            ToolCallItem(
                id = call.stringField("id")?.takeIf { it.isNotBlank() },
                name = call.stringField("name")?.trim().orEmpty(),
                args = args,
            )
        }
        return ServerEvent.ToolCall(calls)
    }

    private fun parseToolCallCancellation(obj: JsonObject): ServerEvent.ToolCallCancellation {
        val ids = when (val idsElement = obj.field("ids", "id")) {
            is JsonArray -> idsElement.mapNotNull { element ->
                (element as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            }
            is JsonPrimitive -> listOfNotNull(idsElement.contentOrNull?.takeIf { it.isNotBlank() })
            else -> emptyList()
        }
        return ServerEvent.ToolCallCancellation(ids)
    }

    private fun parseSessionResumptionUpdate(obj: JsonObject): ServerEvent.SessionResumptionUpdate {
        val newHandle = when (val handleElement = obj.field("newHandle", "token")) {
            is JsonPrimitive -> handleElement.contentOrNull?.takeIf { it.isNotBlank() }
            is JsonObject -> handleElement.stringField("token", "handle", "value")?.takeIf { it.isNotBlank() }
            else -> null
        }
        return ServerEvent.SessionResumptionUpdate(
            newHandle = newHandle,
            resumable = obj.booleanField("resumable"),
        )
    }

    private fun parseUsageMetadata(obj: JsonObject): ServerEvent.UsageMetadata {
        val prompt = obj.intField(
            "promptTokenCount",
            "totalPromptTokens",
        )
        val response = obj.intField(
            "responseTokenCount",
            "candidatesTokenCount",
            "totalResponseTokens",
        )
        val hasTotal = obj.field("totalTokenCount") != null
        val total = if (hasTotal) obj.intField("totalTokenCount") else prompt + response
        return ServerEvent.UsageMetadata(
            totalPromptTokens = prompt,
            totalResponseTokens = response,
            totalTokenCount = total,
        )
    }

    private fun JsonObject.transcriptField(vararg names: String): String? {
        val value = field(*names) ?: return null
        val text = when (value) {
            is JsonObject -> value.stringField("text")
            is JsonPrimitive -> value.contentOrNull
            else -> null
        }
        return text?.takeIf { it.isNotEmpty() }
    }

    private fun parseInteractionStatus(element: JsonElement?): String? {
        val raw = when (element) {
            null, is JsonNull -> null
            is JsonPrimitive -> element.contentOrNull
            is JsonObject -> {
                firstNonBlankString(element, "name", "value", "enum", "stringValue", "status", "interactionStatus")
                    ?: element.values.asSequence()
                        .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                        .firstOrNull { it.isNotEmpty() }
            }
            is JsonArray -> element.firstNotNullOfOrNull { parseInteractionStatus(it) }
        }
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        if (cleaned.equals("INTERACTION_STATUS_UNSPECIFIED", ignoreCase = true)) return null
        return cleaned.uppercase()
    }

    private fun firstNonBlankString(obj: JsonObject, vararg names: String): String? {
        for (name in names) {
            val text = (obj.field(name) as? JsonPrimitive)?.contentOrNull?.trim()
            if (!text.isNullOrEmpty()) return text
        }
        return null
    }

    private fun hasInterruptionSignal(element: JsonElement?): Boolean =
        when (element) {
            null, is JsonNull -> false
            is JsonPrimitive -> {
                val content = element.contentOrNull?.trim().orEmpty()
                content.equals("true", ignoreCase = true) || content.equals("INTERRUPTED", ignoreCase = true)
            }
            is JsonObject -> element.isNotEmpty()
            is JsonArray -> element.isNotEmpty()
        }

    /**
     * Looks up [names] on this object, first by exact key then by a normalized key that ignores
     * case, underscores and dashes (so `inputTranscription` also matches `input_transcription`).
     */
    private fun JsonObject.field(vararg names: String): JsonElement? {
        for (name in names) {
            val direct = this[name]
            if (direct != null && direct !is JsonNull) return direct
        }
        val wanted = names.mapTo(HashSet()) { it.normKey() }
        for ((key, value) in this) {
            if (value is JsonNull) continue
            if (key.normKey() in wanted) return value
        }
        return null
    }

    private fun JsonObject.stringField(vararg names: String): String? {
        val value = field(*names) as? JsonPrimitive ?: return null
        return value.contentOrNull
    }

    private fun JsonObject.booleanField(vararg names: String): Boolean {
        val value = field(*names) as? JsonPrimitive ?: return false
        return value.contentOrNull?.trim()?.equals("true", ignoreCase = true) ?: false
    }

    private fun JsonObject.intField(vararg names: String): Int {
        val value = field(*names) as? JsonPrimitive ?: return 0
        val content = value.contentOrNull?.trim() ?: return 0
        return content.toIntOrNull() ?: content.toDoubleOrNull()?.toInt() ?: 0
    }

    private fun String.normKey(): String = filterNot { it == '_' || it == '-' }.lowercase()

    private fun decodeBase64(data: String): ByteArray? {
        val cleaned = data.filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) return null
        return try {
            Base64.getDecoder().decode(cleaned)
        } catch (_: IllegalArgumentException) {
            try {
                Base64.getUrlDecoder().decode(cleaned)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
