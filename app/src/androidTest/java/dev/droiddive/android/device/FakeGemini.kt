package dev.droiddive.android.device

import dev.droiddive.android.protocol.LiveClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.CopyOnWriteArrayList

/** Stands in for the Gemini Live server: accepts the session, keeps what it gets, and can call tools. */
class FakeGemini : AutoCloseable {
    /** Everything the app sent except the constant stream of audio. */
    val received = CopyOnWriteArrayList<JsonObject>()

    /** Called with each message the user typed; returns the tool call to answer with, or null. */
    @Volatile
    var onUserText: (String) -> ModelCall? = { null }

    private val server = MockWebServer()

    init {
        val upgrade = MockResponse.Builder().webSocketUpgrade(Conversation()).build()
        server.enqueue(upgrade)
        server.start()
    }

    fun client(apiKey: String, listener: LiveClient.Listener) =
        LiveClient(apiKey, listener, baseUrl = "ws://127.0.0.1:${server.port}/ws")

    fun toolNames(): List<String> =
        received.first { "setup" in it }["setup"]!!.jsonObject["tools"]!!.jsonArray
            .flatMap { it.jsonObject["functionDeclarations"]!!.jsonArray }
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }

    fun gotPictures(): Boolean = received.any { it["realtimeInput"]?.jsonObject?.containsKey("video") == true }

    fun gotText(part: String): Boolean = received.any { part in it.toString() }

    private inner class Conversation : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = Unit

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = Json.parseToJsonElement(text).jsonObject
            val input = message["realtimeInput"]?.jsonObject
            if (input?.containsKey("audio") == true) return
            received += message
            if ("setup" in message) {
                webSocket.send("""{"setupComplete":{}}""")
                return
            }
            val typed = input?.get("text")?.jsonPrimitive?.contentOrNull
            val toolCall = typed?.let(onUserText)
            when {
                toolCall != null ->
                    webSocket.send(
                        """{"toolCall":{"functionCalls":[{"id":"voice-${received.size}","name":"${toolCall.name}","args":${toolCall.arguments}}]}}""",
                    )
                // Everything that expects an answer gets a short one.
                typed != null || "clientContent" in message || "toolResponse" in message ->
                    webSocket.send("""{"serverContent":{"outputTranscription":{"text":"All right."},"turnComplete":true}}""")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
        }
    }

    override fun close() = server.close()
}
