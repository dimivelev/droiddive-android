package dev.droiddive.android.protocol

import dev.droiddive.android.data.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** [LiveConnection] with the real [LiveClient] against a local WebSocket server. */
class LiveReconnectIntegrationTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val serverSockets = LinkedBlockingQueue<WebSocket>()
    private val received = LinkedBlockingQueue<String>()
    private val log = LinkedBlockingQueue<String>()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    private fun acceptConnection() =
        server.enqueue(
            MockResponse
                .Builder()
                .webSocketUpgrade(
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            serverSockets.offer(webSocket)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            received.offer(text)
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(code, null)
                        }
                    },
                ).build(),
        )

    private fun <T> LinkedBlockingQueue<T>.next(): T = checkNotNull(poll(5, TimeUnit.SECONDS)) { "nothing came" }

    private fun resumption(): String =
        Json.parseToJsonElement(received.next()).jsonObject["setup"]!!.jsonObject["sessionResumption"].toString()

    @Test
    fun aClosedAndAReplacedConnectionBothResume() {
        repeat(3) { acceptConnection() }
        val connection =
            LiveConnection(
                scope = scope,
                openSocket = { LiveClient("test-key", it, server.url("/ws").toString().replaceFirst("http", "ws")) },
                setup = LiveProtocol.buildSetup(AppSettings(), JsonArray(emptyList()), "sys", resumable = true),
                allowVideo = false,
                isIdle = { true },
                keepTrying = { true },
                listener =
                    object : LiveConnection.Listener {
                        override fun onConnected(kind: LiveConnection.Kind) {
                            log.offer(kind.name)
                        }

                        override fun onEvent(event: ServerEvent) = Unit

                        override fun onLost() {
                            log.offer("lost")
                        }

                        override fun onAbsent() {
                            log.offer("absent")
                        }

                        override fun onEnded(end: LiveConnection.End) {
                            log.offer("ended $end")
                        }
                    },
                nowMs = { System.nanoTime() / 1_000_000 },
            )
        connection.start()
        assertEquals("{}", resumption())
        val first = serverSockets.next()
        first.send("""{"setupComplete":{}}""")
        assertEquals("FIRST", log.next())
        first.send("""{"sessionResumptionUpdate":{"newHandle":"h1","resumable":true}}""")
        first.send("""{"sessionResumptionUpdate":{"resumable":false}}""")
        first.close(1011, "unavailable")
        assertEquals("lost", log.next())

        assertEquals("""{"handle":"h1"}""", resumption())
        val second = serverSockets.next()
        second.send("""{"setupComplete":{}}""")
        assertEquals("RESUMED", log.next())
        second.send("""{"sessionResumptionUpdate":{"newHandle":"h2","resumable":true}}""")
        second.send("""{"goAway":{"timeLeft":"50s"}}""")
        assertEquals("lost", log.next())

        assertEquals("""{"handle":"h2"}""", resumption())
        serverSockets.next().send("""{"setupComplete":{}}""")
        assertEquals("RESUMED", log.next())
        connection.close("client stop")
        assertNull(log.poll(500, TimeUnit.MILLISECONDS))
    }
}
