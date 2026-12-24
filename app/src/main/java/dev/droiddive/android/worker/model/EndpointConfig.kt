package dev.droiddive.android.worker.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

/** Fields that switch off or shorten the model's thinking. Providers disagree on which one works. */
enum class ThinkingControl(val label: String, val fields: JsonObject, val turnsOff: Boolean) {
    DISABLED(
        "Off (thinking: disabled)",
        buildJsonObject { putJsonObject("thinking") { put("type", "disabled") } },
        true,
    ),
    EFFORT_NONE("Off (effort: none)", buildJsonObject { put("reasoning_effort", "none") }, true),
    EFFORT_MINIMAL("Minimal (effort: minimal)", buildJsonObject { put("reasoning_effort", "minimal") }, true),
    EFFORT_LOW("Low (effort: low)", buildJsonObject { put("reasoning_effort", "low") }, false),

    /** OpenRouter documents a `reasoning` object instead of `reasoning_effort`. */
    ROUTER_NONE(
        "Off (reasoning: none)",
        buildJsonObject { putJsonObject("reasoning") { put("effort", "none") } },
        true,
    ),
    ROUTER_LOW(
        "Low (reasoning: low)",
        buildJsonObject { putJsonObject("reasoning") { put("effort", "low") } },
        false,
    ),
    NOT_SENT("Provider default", JsonObject(emptyMap()), false),
}

enum class EndpointPreset(
    val label: String,
    val baseUrl: String,
    val model: String,
    val extraBody: JsonObject = JsonObject(emptyMap()),
    /** Used until "Test connection" finds something better. */
    val defaultThinking: ThinkingControl = ThinkingControl.NOT_SENT,
    val note: String? = null,
) {
    OPENCODE_GO(
        "OpenCode Go",
        "https://opencode.ai/inference/go/openai/v1",
        "deepseek-v4.1-flash",
        defaultThinking = ThinkingControl.EFFORT_LOW,
    ),
    OPENCODE_BALANCE(
        "OpenCode pay-as-you-go",
        "https://opencode.ai/inference/openai/v1",
        "deepseek-v4.1-flash",
        defaultThinking = ThinkingControl.EFFORT_LOW,
    ),
    DEEPSEEK(
        "DeepSeek direct",
        "https://api.deepseek.com",
        "deepseek-flash",
        defaultThinking = ThinkingControl.DISABLED,
        note = "DeepSeek's privacy policy says personal data is stored in China and used to improve models.",
    ),
    OPENROUTER(
        "OpenRouter",
        "https://openrouter.ai/api/v1",
        "deepseek/deepseek-v4.1-flash-1214",
        extraBody =
            buildJsonObject {
                putJsonObject("provider") {
                    put("zdr", true)
                    put("data_collection", "deny")
                    put("require_parameters", true)
                }
            },
        defaultThinking = ThinkingControl.ROUTER_NONE,
        note =
            "OpenRouter may still use \"Safety Retention\" hosts, which can keep prompts to prevent abuse, " +
                "unless your OpenRouter account is set to \"ZDR only\". DroidDive cannot check that.",
    ),
    CUSTOM(
        "Custom",
        "",
        "",
        note = "DroidDive does not know how this provider stores or uses what it receives.",
    ),
    ;

    /** In the order "Test connection" tries them: ways to switch thinking off first, then low. */
    val thinkingCandidates: List<ThinkingControl>
        get() =
            if (this == OPENROUTER) {
                listOf(ThinkingControl.ROUTER_NONE, ThinkingControl.ROUTER_LOW)
            } else {
                listOf(
                    ThinkingControl.DISABLED,
                    ThinkingControl.EFFORT_NONE,
                    ThinkingControl.EFFORT_MINIMAL,
                    ThinkingControl.EFFORT_LOW,
                )
            }
}

/** What the user typed. Nothing here is trusted until [EndpointRules.resolve] accepts it. */
data class EndpointForm(
    val preset: EndpointPreset = EndpointPreset.OPENCODE_GO,
    /** Only used by [EndpointPreset.CUSTOM]; the other presets have a fixed address. */
    val customUrl: String = "",
    val model: String = preset.model,
    /** One `Name: value` per line. */
    val headers: String = "",
    /** A JSON object, or blank. */
    val extraBody: String = "",
    /** Null means automatic: the test result, else the preset's default. */
    val thinking: ThinkingControl? = null,
    val controlsOnly: Boolean = false,
)

/** An address and request shape that passed every rule. It never holds the key. */
class Endpoint internal constructor(
    val preset: EndpointPreset,
    /** Canonical scheme, host, port and path. Keys are bound to exactly this. */
    val address: HttpUrl,
    val model: String,
    val headers: Map<String, String>,
    val extraBody: JsonObject,
    val thinking: ThinkingControl?,
) {
    val host: String get() = address.host

    val completionsUrl: HttpUrl
        get() = address.newBuilder().addPathSegments("chat/completions").build()

    val keyId: String get() = sha256(address.toString())

    /** Changes with anything that decides who receives the screen, or with which model. */
    val fingerprint: String
        get() {
            val sortedHeaders = headers.entries.sortedBy { it.key.lowercase() }.map { it.key.lowercase() to it.value }
            return sha256(listOf(address.toString(), model, sortedHeaders.toString(), extraBody.toString()).joinToString("\n"))
        }
}

sealed interface EndpointResult {
    class Valid(val endpoint: Endpoint) : EndpointResult

    data class Invalid(val message: String) : EndpointResult
}

object EndpointRules {
    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")
    private val RESERVED_HEADERS =
        setOf(
            "host", "cookie", "user-agent", "x-opencode-session", "connection", "transfer-encoding",
            "accept-encoding", "te", "trailer", "upgrade", "expect",
        )
    private val SECRET_WORDS = listOf("auth", "key", "token", "secret", "password")

    // `models` is OpenRouter's fallback list; it would make the consent text name the wrong model.
    private val RESERVED_BODY =
        setOf("model", "models", "messages", "tools", "tool_choice", "functions", "function_call", "stream")
    private val THINKING_BODY = setOf("thinking", "reasoning", "reasoning_effort")
    private val SECRET_NAMES = setOf("key", "token", "auth")
    private val SECRET_PARTS =
        listOf(
            "apikey", "accesskey", "privatekey", "secret", "password", "passwd", "authorization", "credential",
            "bearer", "accesstoken", "authtoken", "apitoken",
        )
    private val HEADER_NAME = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,64}")
    private const val MAX_EXTRA = 2_000
    private const val MAX_KEY = 1_000

    fun resolve(form: EndpointForm, allowLocalHttp: Boolean): EndpointResult =
        try {
            val address =
                address(
                    if (form.preset == EndpointPreset.CUSTOM) form.customUrl else form.preset.baseUrl,
                    allowLocalHttp,
                )
            val model = form.model.trim()
            rule(model.isNotEmpty()) { "Enter a model name." }
            rule(model.length <= 200 && model.none { it.isWhitespace() || it.isISOControl() }) {
                "The model name must not contain spaces."
            }
            EndpointResult.Valid(
                Endpoint(
                    form.preset,
                    address,
                    model,
                    headers(form.headers),
                    extraBody(form.extraBody, form.preset),
                    form.thinking,
                ),
            )
        } catch (e: RuleBroken) {
            EndpointResult.Invalid(e.reason)
        }

    /** Null when [key] can be used. Providers use different formats, so only the characters are checked. */
    fun keyProblem(key: String): String? {
        val trimmed = key.trim()
        return when {
            trimmed.isEmpty() -> "Enter a key."
            trimmed.length > MAX_KEY -> "This key is too long."
            trimmed.any { it.code !in 0x21..0x7E } -> "The key contains a space or an unsupported character."
            else -> null
        }
    }

    private fun address(text: String, allowLocalHttp: Boolean): HttpUrl {
        val raw = text.trim()
        rule(raw.isNotEmpty()) { "Enter the provider's address." }
        val url = raw.toHttpUrlOrNull() ?: throw RuleBroken("Enter a full address that starts with https://.")
        rule(url.isHttps || (allowLocalHttp && url.host in LOCAL_HOSTS)) { "The address must start with https://." }
        rule(url.username.isEmpty() && url.password.isEmpty()) {
            "Remove the username and password from the address."
        }
        rule(url.query == null && url.fragment == null) { "Remove everything from \"?\" or \"#\" on." }
        val path = url.encodedPath.trimEnd('/').removeSuffix("/chat/completions").trimEnd('/')
        return url.newBuilder().encodedPath(path.ifEmpty { "/" }).build()
    }

    private fun headers(text: String): Map<String, String> {
        rule(text.length <= MAX_EXTRA) { "The extra headers are too long." }
        val result = linkedMapOf<String, String>()
        text.lines().filter { it.isNotBlank() }.forEach { line ->
            val name = line.substringBefore(':').trim()
            val value = line.substringAfter(':', "").trim()
            rule(':' in line && HEADER_NAME.matches(name)) { "Write each header as \"Name: value\"." }
            val lower = name.lowercase()
            rule(lower !in RESERVED_HEADERS && !lower.startsWith("content-") && !lower.startsWith("proxy-")) {
                "DroidDive sets the header \"$name\" itself. Remove it."
            }
            rule(SECRET_WORDS.none { it in lower }) {
                "Extra headers are not stored as secrets, so \"$name\" is not allowed. Use the key field."
            }
            rule(value.isNotEmpty() && value.all { it.code in 0x20..0x7E }) {
                "The header \"$name\" needs a plain text value."
            }
            rule(result.keys.none { it.equals(name, ignoreCase = true) }) { "The header \"$name\" is there twice." }
            result[name] = value
        }
        return result
    }

    private fun extraBody(text: String, preset: EndpointPreset): JsonObject {
        if (text.isBlank()) return preset.extraBody
        rule(text.length <= MAX_EXTRA) { "The extra body fields are too long." }
        val typed =
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                ?: throw RuleBroken("Extra body fields must be a JSON object, such as {\"top_p\": 0.9}.")
        secretName(typed)?.let { name ->
            throw RuleBroken("Extra body fields are not stored as secrets, so \"$name\" is not allowed. Use the key field.")
        }
        typed.keys.forEach { name ->
            rule(name !in RESERVED_BODY) { "DroidDive sets the body field \"$name\" itself. Remove it." }
            rule(name !in THINKING_BODY) { "Use the thinking setting instead of the body field \"$name\"." }
            rule(name !in preset.extraBody) { "The ${preset.label} preset already sets \"$name\"." }
        }
        return JsonObject(preset.extraBody + typed)
    }

    /** The first field name, at any depth, that looks like it holds a secret. `max_tokens` does not. */
    private fun secretName(element: JsonElement): String? =
        when (element) {
            is JsonObject ->
                element.entries.firstNotNullOfOrNull { (name, value) ->
                    val plain = name.lowercase().filter { it.isLetterOrDigit() }
                    if (plain in SECRET_NAMES || SECRET_PARTS.any { it in plain }) name else secretName(value)
                }
            is JsonArray -> element.firstNotNullOfOrNull(::secretName)
            else -> null
        }

    private class RuleBroken(val reason: String) : Exception(reason)

    private inline fun rule(ok: Boolean, reason: () -> String) {
        if (!ok) throw RuleBroken(reason())
    }
}

internal fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

internal val JsonPrimitive.textOrNull: String? get() = if (isString) content else null
