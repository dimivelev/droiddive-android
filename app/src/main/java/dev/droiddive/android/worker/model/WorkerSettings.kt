package dev.droiddive.android.worker.model

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** Plain string storage, so that these rules can be tested without Android. */
interface WorkerStorage {
    fun get(name: String): String?

    /** A null value removes the entry. */
    fun put(name: String, value: String?)

    fun names(): Set<String>
}

/** Both return null on failure. */
interface KeyCipher {
    fun encrypt(plain: String): String?

    fun decrypt(payload: String): String?
}

enum class WorkerReadiness { READY, NO_KEY, INVALID_ENDPOINT, CHECK_FAILED, NO_IMAGE_SUPPORT }

/** What the user agrees to. [token] ties the answer to the endpoint named in [text]. */
data class WorkerConsent(val title: String, val text: String, val token: String)

/** The worker model's settings, keys, test results and consent. Safe to use from any thread. */
class WorkerSettings(
    private val storage: WorkerStorage,
    private val cipher: KeyCipher,
    private val allowLocalHttp: Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Endpoints that refused a forced tool call since the app started. */
    private val forceRejected = ConcurrentHashMap.newKeySet<String>()

    /** Reads the current settings on every call, so one instance can live as long as the service. */
    val model: WorkerModel =
        object : WorkerModel {
            override suspend fun decide(request: ModelRequest): ModelReply =
                withContext(io) { client() }?.decide(request)
                    ?: ModelReply.Failed(ModelFailure.NOT_CONFIGURED, NOT_READY)
        }

    val allowControlsOnly: Boolean get() = form().controlsOnly

    fun form(): EndpointForm {
        val saved = readObject(FORM) ?: return EndpointForm()
        fun text(name: String) = (saved[name] as? JsonPrimitive)?.textOrNull
        val preset = EndpointPreset.entries.firstOrNull { it.name == text("preset") } ?: return EndpointForm()
        return EndpointForm(
            preset = preset,
            customUrl = text("url").orEmpty(),
            model = text("model") ?: preset.model,
            headers = text("headers").orEmpty(),
            extraBody = text("body").orEmpty(),
            thinking = ThinkingControl.entries.firstOrNull { it.name == text("thinking") },
            controlsOnly = (saved["controls_only"] as? JsonPrimitive)?.booleanOrNull ?: false,
        )
    }

    /** False until the user has chosen a provider. [form] gives the suggestion then. */
    fun isChosen(): Boolean = readObject(FORM) != null

    fun resolve(form: EndpointForm): EndpointResult = EndpointRules.resolve(form, allowLocalHttp)

    /**
     * Saves [form], and [newKey] for its address when it is not blank. Returns null, or why nothing
     * was saved.
     */
    @Synchronized
    fun save(form: EndpointForm, newKey: String = ""): String? {
        val endpoint =
            when (val result = resolve(form)) {
                is EndpointResult.Invalid -> return result.message
                is EndpointResult.Valid -> result.endpoint
            }
        if (newKey.isNotBlank()) {
            EndpointRules.keyProblem(newKey)?.let { return it }
            // The address is inside the encrypted text, so an entry moved to another name is useless.
            val encrypted =
                cipher.encrypt("${endpoint.address}\n${newKey.trim()}")
                    ?: return "The key could not be stored securely on this device. Try again."
            storage.put(KEY_PREFIX + endpoint.keyId, encrypted)
        }
        storage.put(
            FORM,
            buildJsonObject {
                put("preset", form.preset.name)
                put("url", form.customUrl.trim())
                put("model", form.model.trim())
                put("headers", form.headers.trim())
                put("body", form.extraBody.trim())
                form.thinking?.let { put("thinking", it.name) }
                put("controls_only", form.controlsOnly)
            }.toString(),
        )
        return null
    }

    fun hasKey(form: EndpointForm): Boolean = (resolve(form) as? EndpointResult.Valid)?.let { key(it.endpoint) } != null

    fun removeKey(form: EndpointForm) {
        (resolve(form) as? EndpointResult.Valid)?.let { storage.put(KEY_PREFIX + it.endpoint.keyId, null) }
    }

    fun readiness(): WorkerReadiness {
        val form = form()
        val endpoint = (resolve(form) as? EndpointResult.Valid)?.endpoint ?: return WorkerReadiness.INVALID_ENDPOINT
        val check = checkResult(endpoint)
        return when {
            key(endpoint) == null -> WorkerReadiness.NO_KEY
            check?.callsTools == false -> WorkerReadiness.CHECK_FAILED
            check?.readsImages == false && !form.controlsOnly -> WorkerReadiness.NO_IMAGE_SUPPORT
            else -> WorkerReadiness.READY
        }
    }

    fun readinessMessage(): String? =
        when (readiness()) {
            WorkerReadiness.READY -> null
            WorkerReadiness.NO_KEY -> "Add a key for the task model in Settings."
            WorkerReadiness.INVALID_ENDPOINT -> "The task model's address or options are not valid. Check them in Settings."
            WorkerReadiness.CHECK_FAILED -> "The task model cannot call tools, so it cannot control the phone. Choose another in Settings."
            WorkerReadiness.NO_IMAGE_SUPPORT ->
                "The task model cannot read screenshots. Choose another in Settings, or switch on \"Send no pictures\"."
        }

    fun hasConsent(): Boolean {
        val form = form()
        return (resolve(form) as? EndpointResult.Valid)?.let { hasConsent(it.endpoint, form.controlsOnly) } ?: false
    }

    fun consent(): WorkerConsent {
        val form = form()
        val endpoint = (resolve(form) as? EndpointResult.Valid)?.endpoint
        val what = if (form.controlsOnly) "The text and controls on your screen" else "Screenshots and the text and controls on your screen"
        val host = endpoint?.host ?: "the task model"
        val text =
            buildString {
                append("$what will be sent to $host")
                if (endpoint != null) append(" for the model ${endpoint.model}")
                append(", together with your task. This happens only while a task runs.\n\n")
                if (form.controlsOnly) append("\"Send no pictures\" is on, so no screenshots are sent.\n\n")
                append("They can include messages, notifications and other private content. ")
                append("$host may pass them on to other companies that run the model. DroidDive cannot see where they go.")
                endpoint?.preset?.note?.let { append("\n\n$it") }
                append("\n\nDroidDive asks again if you change the address, the model or the extra options, or allow screenshots.")
            }
        return WorkerConsent("Let $host see your screen?", text, endpoint?.let { token(it, form.controlsOnly) }.orEmpty())
    }

    /** False when the endpoint changed after [consent] was shown; then ask again. */
    @Synchronized
    fun giveConsent(token: String): Boolean {
        val form = form()
        val endpoint = (resolve(form) as? EndpointResult.Valid)?.endpoint ?: return false
        if (token != token(endpoint, form.controlsOnly)) return false
        storage.put(CONSENT, token)
        return true
    }

    fun withdrawConsent() = storage.put(CONSENT, null)

    fun checkResult(form: EndpointForm): CheckResult? =
        (resolve(form) as? EndpointResult.Valid)?.let { checkResult(it.endpoint) }

    /** Tests the saved endpoint. Sends only [picture], so it needs no consent for the screen. */
    suspend fun check(picture: () -> TestPicture): CheckOutcome {
        val (endpoint, key) =
            withContext(io) { endpoint().let { it to it?.let(::key) } }
        if (endpoint == null || key == null) return CheckOutcome.Failed("Add an address and a key first.")
        val client =
            ChatCompletionsClient(endpoint, key, ThinkingControl.NOT_SENT, timeoutMs = EndpointCheck.TIMEOUT_MS)
        val outcome = EndpointCheck(endpoint, client, picture).run()
        if (outcome is CheckOutcome.Finished) withContext(io) { saveCheck(endpoint, outcome.result) }
        return outcome
    }

    /** Removes every saved worker key from [text]. */
    fun redact(text: String): String =
        storage.names().filter { it.startsWith(KEY_PREFIX) }
            .mapNotNull { name -> storage.get(name)?.let(cipher::decrypt)?.substringAfter('\n') }
            .filter { it.isNotEmpty() }
            .sortedByDescending { it.length }
            .fold(text) { result, key -> result.replace(key, "[removed]") }

    private fun client(): ChatCompletionsClient? {
        val form = form()
        val endpoint = (resolve(form) as? EndpointResult.Valid)?.endpoint ?: return null
        if (!hasConsent(endpoint, form.controlsOnly)) return null
        val key = key(endpoint) ?: return null
        val check = checkResult(endpoint)
        if (check?.callsTools == false || (check?.readsImages == false && !form.controlsOnly)) return null
        return ChatCompletionsClient(
            endpoint,
            key,
            thinking = endpoint.thinking ?: check?.thinking ?: endpoint.preset.defaultThinking,
            forceTool = check?.forcedToolWorks != false && endpoint.fingerprint !in forceRejected,
            sendImages = !form.controlsOnly && check?.readsImages != false,
            onForceRejected = { forceRejected += endpoint.fingerprint },
        )
    }

    private fun endpoint(): Endpoint? = (resolve(form()) as? EndpointResult.Valid)?.endpoint

    /** A yes to screenshots covers "Send no pictures" too, but not the other way round. */
    private fun hasConsent(endpoint: Endpoint, controlsOnly: Boolean): Boolean {
        val given = storage.get(CONSENT) ?: return false
        return given == token(endpoint, false) || (controlsOnly && given == token(endpoint, true))
    }

    private fun token(endpoint: Endpoint, controlsOnly: Boolean) =
        endpoint.fingerprint + if (controlsOnly) ":controls" else ""

    private fun key(endpoint: Endpoint): String? {
        val plain = storage.get(KEY_PREFIX + endpoint.keyId)?.let(cipher::decrypt) ?: return null
        return plain.substringAfter('\n', "")
            .takeIf { plain.substringBefore('\n') == endpoint.address.toString() && it.isNotEmpty() }
    }

    private fun saveCheck(endpoint: Endpoint, result: CheckResult) =
        storage.put(
            CHECK_PREFIX + endpoint.fingerprint,
            buildJsonObject {
                put("images", result.readsImages)
                put("tools", result.callsTools)
                put("forced", result.forcedToolWorks)
                put("thinking", result.thinking.name)
                put("evidence", result.evidence.name)
            }.toString(),
        )

    private fun checkResult(endpoint: Endpoint): CheckResult? {
        val saved = readObject(CHECK_PREFIX + endpoint.fingerprint) ?: return null
        fun flag(name: String) = (saved[name] as? JsonPrimitive)?.booleanOrNull
        fun text(name: String) = (saved[name] as? JsonPrimitive)?.textOrNull
        return CheckResult(
            readsImages = flag("images") ?: return null,
            callsTools = flag("tools") ?: return null,
            forcedToolWorks = flag("forced") ?: return null,
            thinking = ThinkingControl.entries.firstOrNull { it.name == text("thinking") } ?: return null,
            evidence = ThinkingEvidence.entries.firstOrNull { it.name == text("evidence") } ?: return null,
        )
    }

    private fun readObject(name: String): JsonObject? =
        storage.get(name)?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    companion object {
        private const val FORM = "worker_endpoint"
        private const val CONSENT = "worker_consent"
        private const val CHECK_PREFIX = "worker_check_"
        private const val KEY_PREFIX = "worker_key_"
        private const val NOT_READY =
            "The task model is not set up, or you have not agreed to share your screen with it. Open Settings."
    }
}
