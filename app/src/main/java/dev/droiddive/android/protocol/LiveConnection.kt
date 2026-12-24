package dev.droiddive.android.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps one conversation going over several connections: reconnects after a drop or a goAway, with
 * the server's resumption handle while it works, and with a new session when it does not.
 *
 * Only the newest socket counts. Callbacks run under one lock that also covers changing the socket,
 * so nothing from an old connection is handled after [Listener.onLost].
 */
class LiveConnection(
    private val scope: CoroutineScope,
    private val openSocket: (LiveClient.Listener) -> LiveSocket,
    /** Must ask for handles (`resumable` in [LiveProtocol.buildSetup]). */
    private val setup: JsonObject,
    /** False when the screen must never go to the voice model. */
    private val allowVideo: Boolean,
    /** A planned switch waits for this, so that nobody is cut off. */
    private val isIdle: () -> Boolean,
    /** Whether to go on after [ABSENT_MS] without a connection. */
    private val keepTrying: () -> Boolean,
    private val listener: Listener,
    private val nowMs: () -> Long,
) {
    enum class Kind {
        FIRST,

        /** The model still knows the conversation. */
        RESUMED,

        /** The conversation is lost; the model starts from nothing. */
        NEW,
    }

    sealed interface End {
        data class Closed(val code: Int, val reason: String) : End

        data class Failed(val error: Throwable) : End

        data object GaveUp : End
    }

    interface Listener {
        fun onConnected(kind: Kind)

        fun onEvent(event: ServerEvent)

        /** The connection is gone and a new one is being made. */
        fun onLost()

        /** Still no connection [ABSENT_MS] after [onLost]. */
        fun onAbsent()

        /** There will be no further connection. Not called after [close]. */
        fun onEnded(end: End)
    }

    private val callbacks = Any()

    @Volatile
    private var closed = false

    // Written under [callbacks].
    @Volatile
    private var generation = 0

    @Volatile
    private var socket: LiveSocket? = null

    @Volatile
    private var ready = false
    private var everReady = false
    private var goingAway = false
    private var handle: String? = null
    private var usedHandle = false
    private var refusals = 0
    private var retries = 0
    private var shortLives = 0
    private var readyAtMs = 0L
    private var lostAtMs = 0L
    private var absentJob: Job? = null

    /** Calls received on this connection. Answers to any others are dropped. */
    private val callIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var lastSentAtMs = 0L

    val isConnected: Boolean
        get() = ready && !closed && socket?.isOpen == true

    fun start() {
        scope.launch { keepAlive() }
        connect()
    }

    /** Ends everything, also a reconnect that is under way. */
    fun close(reason: String) {
        closed = true
        // Without the lock: a callback may be running, and closing must not wait for it.
        socket?.close(NORMAL_CLOSE, reason)
    }

    fun sendAudio(pcm16: ByteArray): Boolean = send { it.sendAudio(pcm16) }

    fun sendVideoJpeg(jpeg: ByteArray): Boolean = allowVideo && send { it.sendVideoJpeg(jpeg) }

    fun sendText(text: String): Boolean = send { it.sendText(text) }

    fun sendContext(text: String, answer: Boolean): Boolean = send { it.sendContext(text, answer) }

    fun sendAudioStreamEnd(): Boolean = send { it.sendAudioStreamEnd() }

    fun sendToolResponses(responses: JsonArray): Boolean =
        send { current ->
            // A switch after this point clears [callIds] but cannot change where the answer goes.
            val known = responses.filter { it.callId() in callIds }
            known.isNotEmpty() && current.sendToolResponses(JsonArray(known))
        }

    /** Takes no lock, because callers may hold their own. */
    private inline fun send(block: (LiveSocket) -> Boolean): Boolean {
        val current = socket
        if (closed || !ready || current == null) return false
        val sent = block(current)
        if (sent) lastSentAtMs = nowMs()
        return sent
    }

    private fun connect() {
        val opened: LiveSocket
        val mine: Int
        val resume: String?
        synchronized(callbacks) {
            if (closed) return
            mine = ++generation
            resume = handle
            usedHandle = resume != null
            opened = openSocket(SocketListener(mine))
            socket = opened
        }
        scope.launch {
            delay(SETUP_TIMEOUT_MS)
            if (!ready) dropped(mine, End.Failed(IOException("Gemini did not answer")), timedOut = true)
        }
        if (!opened.connect(setup, resume)) dropped(mine, End.Failed(IOException("Could not connect to Gemini Live")))
        // close() may have run before there was anything to close.
        if (closed) opened.close(NORMAL_CLOSE, "client stop")
    }

    private inline fun ifCurrent(mine: Int, block: () -> Unit) {
        synchronized(callbacks) {
            if (!closed && mine == generation) block()
        }
    }

    private inner class SocketListener(private val mine: Int) : LiveClient.Listener {
        override fun onOpen() = Unit

        override fun onSetupComplete() =
            ifCurrent(mine) {
                val kind =
                    when {
                        !everReady -> Kind.FIRST
                        usedHandle -> Kind.RESUMED
                        else -> Kind.NEW
                    }
                ready = true
                everReady = true
                refusals = 0
                readyAtMs = nowMs()
                lastSentAtMs = readyAtMs
                absentJob?.cancel()
                listener.onConnected(kind)
            }

        override fun onEvent(event: ServerEvent) =
            ifCurrent(mine) {
                when (event) {
                    ServerEvent.SetupComplete -> Unit
                    is ServerEvent.SessionResumptionUpdate ->
                        // While the model works there is no new handle; the last one is still the best.
                        if (event.resumable && event.newHandle != null) handle = event.newHandle
                    is ServerEvent.GoAway -> {
                        if (!goingAway) {
                            goingAway = true
                            scope.launch { switchWhenIdle(mine, event.timeLeft) }
                        }
                    }
                    else -> {
                        if (event is ServerEvent.ToolCall) event.calls.forEach { callIds.add(it.id.orEmpty()) }
                        listener.onEvent(event)
                    }
                }
            }

        override fun onClosed(code: Int, reason: String) = dropped(mine, End.Closed(code, reason))

        override fun onFailure(error: Throwable) = dropped(mine, End.Failed(error))
    }

    private suspend fun switchWhenIdle(mine: Int, timeLeft: String?) {
        val deadline = nowMs() + ((secondsToMs(timeLeft) ?: 0L) - SWITCH_MARGIN_MS).coerceAtLeast(0L)
        while (nowMs() < deadline && !isIdle()) delay(IDLE_POLL_MS)
        ifCurrent(mine) {
            val old = socket
            lose()
            old?.close(NORMAL_CLOSE, "reconnect")
            retry()
        }
    }

    private fun dropped(mine: Int, why: End, timedOut: Boolean = false) =
        ifCurrent(mine) {
            val old = socket
            val wasReady = ready
            val planned = goingAway
            if (timedOut) old?.close(NORMAL_CLOSE, "timeout")
            val final =
                when {
                    !everReady -> true
                    wasReady -> !planned && why.isFinal() || diesAgain()
                    // A handle can be refused because the server has not noticed yet that the old
                    // connection is dead, so it gets a second chance.
                    usedHandle -> {
                        if (timedOut || why is End.Closed) refusals++
                        if (refusals >= MAX_REFUSALS || (why as? End.Closed)?.code == INVALID_PAYLOAD) {
                            handle = null
                            refusals = 0
                        }
                        false
                    }
                    else -> why.isFinal()
                }
            if (final) {
                end(why)
                return@ifCurrent
            }
            if (wasReady) lose() else forget()
            retry()
        }

    /** Counts connections that die young, so that a server that keeps closing ends the session. */
    private fun diesAgain(): Boolean = nowMs() - readyAtMs < STABLE_MS && ++shortLives >= MAX_SHORT_LIVES

    private fun lose() {
        forget()
        lostAtMs = nowMs()
        if (lostAtMs - readyAtMs >= STABLE_MS) {
            shortLives = 0
            retries = 0
        }
        listener.onLost()
        absentJob?.cancel()
        absentJob =
            scope.launch {
                delay(ABSENT_MS)
                synchronized(callbacks) {
                    if (!closed && !ready) listener.onAbsent()
                }
            }
    }

    /** From here on, nothing the old socket reports is current. */
    private fun forget() {
        generation++
        socket = null
        ready = false
        goingAway = false
        callIds.clear()
    }

    private fun retry() {
        val wait = (FIRST_RETRY_MS shl retries.coerceAtMost(MAX_DOUBLINGS)).coerceAtMost(MAX_RETRY_MS)
        retries++
        val mine = generation
        scope.launch {
            delay(wait)
            var goOn = false
            ifCurrent(mine) {
                goOn = nowMs() - lostAtMs <= ABSENT_MS || keepTrying()
                if (!goOn) end(End.GaveUp)
            }
            if (goOn) connect()
        }
    }

    private fun end(why: End) {
        forget()
        closed = true
        absentJob?.cancel()
        listener.onEnded(why)
    }

    /** The server closes a session after 120 s without input, which a muted microphone would cause. */
    private suspend fun keepAlive() {
        while (!closed) {
            delay(KEEP_ALIVE_CHECK_MS)
            if (ready && nowMs() - lastSentAtMs >= KEEP_ALIVE_MS) {
                sendAudio(SILENCE)
                sendAudioStreamEnd()
            }
        }
    }

    /** Trying again would not help, or the server ended the conversation on purpose. */
    private fun End.isFinal(): Boolean =
        this is End.Closed &&
            when (code) {
                NORMAL_CLOSE, INVALID_PAYLOAD, TOO_LARGE -> true
                POLICY -> INACTIVE.none { reason.contains(it, ignoreCase = true) }
                else -> false
            }

    private fun JsonElement.callId(): String =
        ((this as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull.orEmpty()

    companion object {
        /** Voice counts as gone after this long. */
        const val ABSENT_MS = 60_000L
        internal const val SETUP_TIMEOUT_MS = 30_000L
        internal const val KEEP_ALIVE_MS = 60_000L
        internal const val MAX_REFUSALS = 2
        internal const val MAX_SHORT_LIVES = 5
        private const val KEEP_ALIVE_CHECK_MS = 10_000L
        private const val STABLE_MS = 30_000L
        private const val FIRST_RETRY_MS = 500L
        private const val MAX_DOUBLINGS = 6
        private const val MAX_RETRY_MS = 30_000L
        private const val SWITCH_MARGIN_MS = 5_000L
        private const val IDLE_POLL_MS = 200L

        private const val NORMAL_CLOSE = 1000
        private const val INVALID_PAYLOAD = 1007
        private const val POLICY = 1008
        private const val TOO_LARGE = 1009
        private val INACTIVE = listOf("inactiv", "idle", "timeout", "timed out")
        private val SILENCE = ByteArray(3_200)

        /** Reads a duration such as "9.5s". */
        internal fun secondsToMs(duration: String?): Long? =
            duration?.trim()?.removeSuffix("s")?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.let { (it * 1_000).toLong() }
    }
}
