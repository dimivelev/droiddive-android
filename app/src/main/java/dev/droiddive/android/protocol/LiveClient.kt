package dev.droiddive.android.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** One connection to the Live API. [LiveClient] is the real one. */
interface LiveSocket {
    val isOpen: Boolean
    val isSetupComplete: Boolean

    fun connect(setup: JsonObject, sessionResumptionHandle: String? = null): Boolean

    fun sendAudio(pcm16: ByteArray): Boolean

    fun sendVideoJpeg(jpeg: ByteArray): Boolean

    fun sendText(text: String): Boolean

    fun sendContext(text: String, answer: Boolean): Boolean

    fun sendAudioStreamEnd(): Boolean

    fun sendToolResponses(functionResponses: JsonArray): Boolean

    fun close(code: Int = 1000, reason: String = "done")
}

/**
 * Thin, thread-safe BidiGenerateContent WebSocket client over OkHttp.
 *
 * Lifecycle:
 * 1. [connect] opens the socket and, once connected (`onOpen`), sends the setup message.
 * 2. Server `setupComplete` is still parsed and forwarded, and additionally flips
 *    [isSetupComplete] and invokes [Listener.onSetupComplete] before [Listener.onEvent].
 * 3. Input sends only succeed while the socket is open and setup is complete; otherwise they
 *    return `false` without touching the wire.
 * 4. Text frames and binary frames (UTF-8 JSON) are both accepted. Malformed frames are ignored.
 *
 * Threading: all [Listener] callbacks run on OkHttp's dispatcher/reader threads. Do not block
 * them; hop to your own executor/coroutine dispatcher if needed. Calls to [connect], sends and
 * [close] are safe from any thread. The API key appears only in the WebSocket URL and is never
 * logged by this class.
 *
 * Note: WebSocket pings keep NAT/proxy mappings alive but do **not** reset the Live API's
 * 120-second client-inactivity timer; keep sending audio/video/text while a session should live.
 */
class LiveClient(
    apiKey: String,
    private val listener: Listener,
    private val baseUrl: String = LiveProtocol.DEFAULT_WS_BASE,
    httpClient: OkHttpClient = default(),
) : LiveSocket {
    interface Listener {
        fun onOpen()

        fun onSetupComplete()

        fun onEvent(event: ServerEvent)

        fun onClosed(code: Int, reason: String)

        fun onFailure(error: Throwable)
    }

    private val apiKey: String = apiKey

    private val client: OkHttpClient =
        httpClient
            .newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
            .build()

    private val lock = Any()

    /** Non-null while connecting, open, or closing; cleared on onClosed/onFailure. */
    private var socket: WebSocket? = null

    private val open = AtomicBoolean(false)
    private val setupComplete = AtomicBoolean(false)
    private val terminalNotified = AtomicBoolean(false)
    private val closeRequested = AtomicBoolean(false)

    /** True between a successful `onOpen` and close/failure. */
    override val isOpen: Boolean
        get() = open.get()

    /** True after the server's `setupComplete` was received on the current connection. */
    override val isSetupComplete: Boolean
        get() = setupComplete.get()

    @Volatile
    var lastCloseCode: Int? = null
        private set

    @Volatile
    var lastCloseReason: String? = null
        private set

    /**
     * Opens a new WebSocket to [LiveProtocol.endpoint] and sends [setup] on `onOpen`.
     *
     * If [sessionResumptionHandle] is non-blank it is merged into `setup.sessionResumption.handle`
     * (overriding any existing handle in the message), which makes the parameter useful even if
     * the caller did not pass the handle to [LiveProtocol.buildSetup].
     *
     * Returns `false` without opening a socket if a connection is already active/connecting, the
     * API key is blank/invalid for the endpoint, or the URL cannot be built. Local validation
     * failures are also delivered to [Listener.onFailure].
     */
    override fun connect(setup: JsonObject, sessionResumptionHandle: String?): Boolean {
        val url = try {
            LiveProtocol.endpoint(apiKey, baseUrl)
        } catch (e: IllegalArgumentException) {
            notifyListener { listener.onFailure(e) }
            return false
        }
        val payload = try {
            withSessionResumptionHandle(setup, sessionResumptionHandle).toString()
        } catch (e: Exception) {
            notifyListener { listener.onFailure(e) }
            return false
        }
        val request = try {
            Request.Builder().url(url).build()
        } catch (e: IllegalArgumentException) {
            notifyListener { listener.onFailure(e) }
            return false
        }

        synchronized(lock) {
            if (socket != null) return false
            open.set(false)
            setupComplete.set(false)
            terminalNotified.set(false)
            closeRequested.set(false)
            lastCloseCode = null
            lastCloseReason = null
            val ws = client.newWebSocket(request, SocketListener(payload))
            socket = ws
            return true
        }
    }

    /** Sends a raw 16 kHz PCM16 mic chunk. Returns `false` if not open + setup complete. */
    override fun sendAudio(pcm16: ByteArray): Boolean {
        if (!canSend()) return false
        return sendJson(LiveProtocol.audioInputMessage(pcm16))
    }

    /** Sends one JPEG screen frame. Returns `false` if not open + setup complete. */
    override fun sendVideoJpeg(jpeg: ByteArray): Boolean {
        if (!canSend()) return false
        return sendJson(LiveProtocol.videoInputMessage(jpeg))
    }

    /** Sends a realtime text input. Returns `false` if not open + setup complete. */
    override fun sendText(text: String): Boolean {
        if (!canSend()) return false
        return sendJson(LiveProtocol.textInputMessage(text))
    }

    /** See [LiveProtocol.contextMessage]. Returns `false` if not open + setup complete. */
    override fun sendContext(text: String, answer: Boolean): Boolean {
        if (!canSend()) return false
        return sendJson(LiveProtocol.contextMessage(text, answer))
    }

    /** Signals microphone stream end. Returns `false` if not open + setup complete. */
    override fun sendAudioStreamEnd(): Boolean {
        if (!canSend()) return false
        return sendJson(LiveProtocol.audioStreamEndMessage())
    }

    /** Sends `toolResponse.functionResponses`. Returns `false` if not open + setup complete. */
    override fun sendToolResponses(functionResponses: JsonArray): Boolean {
        if (!canSend()) return false
        return sendJson(LiveProtocol.toolResponseMessage(functionResponses))
    }

    /**
     * Initiates a clean WebSocket close (1000 by default). No-op if nothing is connected or a
     * close was already requested. The terminal callback arrives asynchronously via
     * [Listener.onClosed] or [Listener.onFailure].
     *
     * The close frame is always enqueued with OkHttp. If the peer does not complete the close
     * handshake within [CLOSE_FALLBACK_MILLIS] (for example on a dead network or a server that
     * never echoes the close frame), the socket is canceled locally and [Listener.onClosed] is
     * delivered with the requested code/reason so callers never hang on shutdown.
     */
    override fun close(code: Int, reason: String) {
        val ws = synchronized(lock) { socket } ?: return
        if (!closeRequested.compareAndSet(false, true)) return
        open.set(false)
        var effectiveCode = code
        var effectiveReason: String? = reason
        val enqueued = try {
            ws.close(code, reason)
        } catch (_: IllegalArgumentException) {
            // Invalid close code or reason longer than 123 UTF-8 bytes: fall back to a normal close.
            effectiveCode = 1000
            effectiveReason = null
            try {
                ws.close(1000, null)
            } catch (_: Exception) {
                false
            }
        } catch (_: Exception) {
            false
        }
        if (enqueued) {
            scheduleCloseFallback(ws, effectiveCode, effectiveReason)
        } else {
            // Socket was never opened or is already defunct; make sure it tears down.
            try {
                ws.cancel()
            } catch (_: Exception) {
                // Nothing left to tear down.
            }
        }
    }

    private fun scheduleCloseFallback(ws: WebSocket, code: Int, reason: String?) {
        try {
            closeFallbackScheduler.schedule(
                { finishLocalClose(ws, code, reason) },
                CLOSE_FALLBACK_MILLIS,
                TimeUnit.MILLISECONDS,
            )
        } catch (_: Exception) {
            // Daemon scheduler should not reject; if it does, OkHttp's own close timeout applies.
        }
    }

    private fun finishLocalClose(ws: WebSocket, code: Int, reason: String?) {
        if (!clearSocketIfCurrent(ws)) return
        open.set(false)
        setupComplete.set(false)
        try {
            ws.cancel()
        } catch (_: Exception) {
            // Already closed/canceled by OkHttp.
        }
        lastCloseCode = code
        lastCloseReason = reason
        if (terminalNotified.compareAndSet(false, true)) {
            notifyListener { listener.onClosed(code, reason.orEmpty()) }
        }
    }

    private fun canSend(): Boolean =
        open.get() && setupComplete.get() && !closeRequested.get() && !terminalNotified.get()

    private fun sendJson(message: JsonObject): Boolean {
        if (!canSend()) return false
        val ws = synchronized(lock) { socket } ?: return false
        return try {
            ws.send(message.toString())
        } catch (_: Exception) {
            false
        }
    }

    private fun isCurrent(webSocket: WebSocket): Boolean =
        synchronized(lock) { socket === webSocket }

    private fun clearSocketIfCurrent(webSocket: WebSocket): Boolean =
        synchronized(lock) {
            if (socket !== webSocket) return false
            socket = null
            true
        }

    private fun failConnection(webSocket: WebSocket, error: Throwable) {
        if (!clearSocketIfCurrent(webSocket)) return
        open.set(false)
        setupComplete.set(false)
        if (terminalNotified.compareAndSet(false, true)) {
            notifyListener { listener.onFailure(error) }
        }
    }

    private fun handlePayload(raw: String) {
        val events = try {
            LiveProtocol.parseServerMessage(raw)
        } catch (_: Exception) {
            // parseServerMessage is designed not to throw; stay defensive on the reader thread.
            return
        }
        if (events.isEmpty()) return
        for (event in events) {
            if (event is ServerEvent.SetupComplete) {
                val firstSetup = setupComplete.compareAndSet(false, true)
                if (firstSetup) {
                    notifyListener { listener.onSetupComplete() }
                }
            }
            notifyListener { listener.onEvent(event) }
        }
    }

    private fun notifyListener(block: () -> Unit) {
        try {
            block()
        } catch (_: Exception) {
            // A misbehaving listener must not break the WebSocket reader thread or leave state
            // half-updated. Callbacks are best-effort from this client's point of view.
        }
    }

    private inner class SocketListener(private val setupPayload: String) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (!isCurrent(webSocket) || closeRequested.get()) {
                try {
                    webSocket.close(1000, null)
                } catch (_: Exception) {
                    // Ignore a stale or already-closing socket.
                }
                return
            }
            open.set(true)
            val sent = try {
                webSocket.send(setupPayload)
            } catch (_: Exception) {
                false
            }
            notifyListener { listener.onOpen() }
            if (!sent) {
                failConnection(webSocket, IOException("Failed to send Live setup message"))
                try {
                    webSocket.cancel()
                } catch (_: Exception) {
                    // Best-effort teardown; failure was already reported.
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (!isCurrent(webSocket)) return
            handlePayload(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!isCurrent(webSocket)) return
            val text = try {
                bytes.utf8()
            } catch (_: Exception) {
                return
            }
            handlePayload(text)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            if (!isCurrent(webSocket)) return
            open.set(false)
            closeRequested.set(true)
            try {
                webSocket.close(1000, null)
            } catch (_: Exception) {
                try {
                    webSocket.cancel()
                } catch (_: Exception) {
                    // Ignore: socket is already unusable.
                }
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (!clearSocketIfCurrent(webSocket)) return
            open.set(false)
            setupComplete.set(false)
            lastCloseCode = code
            lastCloseReason = reason
            if (terminalNotified.compareAndSet(false, true)) {
                notifyListener { listener.onClosed(code, reason) }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            failConnection(webSocket, t)
        }
    }

    private fun withSessionResumptionHandle(setupMessage: JsonObject, handle: String?): JsonObject {
        val trimmed = handle?.trim().orEmpty()
        if (trimmed.isEmpty()) return setupMessage
        val originalSetup = setupMessage["setup"] as? JsonObject ?: return setupMessage
        val existingResumption = originalSetup["sessionResumption"] as? JsonObject
        val mergedResumption = buildJsonObject {
            existingResumption?.forEach { (key, value) ->
                if (key != "handle") put(key, value)
            }
            put("handle", trimmed)
        }
        val mergedSetup = buildJsonObject {
            originalSetup.forEach { (key, value) ->
                if (key != "sessionResumption") put(key, value)
            }
            put("sessionResumption", mergedResumption)
        }
        return buildJsonObject {
            setupMessage.forEach { (key, value) ->
                if (key != "setup") put(key, value)
            }
            put("setup", mergedSetup)
        }
    }

    companion object {
        private const val PING_INTERVAL_SECONDS = 20L

        private const val CONNECT_TIMEOUT_SECONDS = 15L

        private const val WRITE_TIMEOUT_SECONDS = 15L

        private const val CLOSE_FALLBACK_MILLIS = 1500L

        private val closeFallbackScheduler: ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "droiddive-live-close").apply { isDaemon = true }
            }

        /**
         * Default OkHttp client: long-lived WebSocket with no read timeout, 15 s connect/write
         * timeouts, and a 20 s ping interval. Pings are protocol keepalives only; they do not
         * reset the Live API's client-inactivity timer.
         */
        fun default(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .pingInterval(PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
                .build()
    }
}
