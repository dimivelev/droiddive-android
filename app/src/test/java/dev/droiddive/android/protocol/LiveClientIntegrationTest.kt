package dev.droiddive.android.protocol

import dev.droiddive.android.agent.AgentToolCatalog
import dev.droiddive.android.agent.SystemPrompt
import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.ThinkingLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end transport test for [LiveClient] against a real local WebSocket server
 * ([MockWebServer]). It exercises the exact JSON messages the app sends/receives over OkHttp,
 * closing the gap between pure JSON unit tests and an on-device/real-key smoke test.
 */
class LiveClientIntegrationTest {
    private lateinit var server: MockWebServer

    private val serverMessages = LinkedBlockingQueue<String>()
    private val clientEvents = LinkedBlockingQueue<ServerEvent>()
    private val serverOpen = CountDownLatch(1)
    private val serverSocket = AtomicReference<WebSocket>()
    private val clientSetupLatch = CountDownLatch(1)
    private val clientClosed = LinkedBlockingQueue<Pair<Int, String>>()
    private val clientFailure = LinkedBlockingQueue<Throwable>()

    private val serverListener =
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                serverSocket.set(webSocket)
                serverOpen.countDown()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                serverMessages.offer(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                serverMessages.offer(bytes.utf8())
            }
        }

    private fun newClient(baseUrl: String, apiKey: String = TEST_KEY): LiveClient =
        LiveClient(
            apiKey = apiKey,
            listener =
                object : LiveClient.Listener {
                    override fun onOpen() = Unit

                    override fun onSetupComplete() {
                        clientSetupLatch.countDown()
                    }

                    override fun onEvent(event: ServerEvent) {
                        clientEvents.offer(event)
                    }

                    override fun onClosed(code: Int, reason: String) {
                        clientClosed.offer(code to reason)
                    }

                    override fun onFailure(error: Throwable) {
                        clientFailure.offer(error)
                    }
                },
            baseUrl = baseUrl,
        )

    private fun wsBase(): String =
        server.url("/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent")
            .toString()
            .replaceFirst("http://", "ws://")
            .replaceFirst("https://", "wss://")

    private fun setupMessage(thinking: ThinkingLevel = ThinkingLevel.MINIMAL): JsonObject =
        LiveProtocol.buildSetup(
            settings = AppSettings(thinkingLevel = thinking),
            tools = AgentToolCatalog.declarations(thinking),
            systemPrompt = SystemPrompt.build(AppSettings()),
        )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { serverSocket.get()?.close(1000, "test done") }
        runCatching { server.close() }
    }

    @Test
    fun handshakeAudioVideoTextToolRoundTripOverRealWebSocket() {
        server.enqueue(MockResponse.Builder().webSocketUpgrade(serverListener).build())
        val client = newClient(wsBase())

        assertTrue(client.connect(setupMessage()))
        assertTrue("server socket did not open", serverOpen.await(5, TimeUnit.SECONDS))

        // The upgrade request carries the documented path and percent-encoded key query.
        val upgrade = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull(upgrade)
        assertEquals("/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent", upgrade!!.url.encodedPath)
        assertEquals(TEST_KEY, upgrade.url.queryParameter("key"))

        // First client frame must be setup with the exact gemini-4-live configuration.
        val setupRaw = serverMessages.poll(5, TimeUnit.SECONDS)
        assertNotNull("setup frame was not sent", setupRaw)
        val setupRoot = Json.parseToJsonElement(setupRaw!!).jsonObject
        val setup = setupRoot["setup"]!!.jsonObject
        assertEquals("models/gemini-4-live", setup["model"]!!.jsonPrimitive.content)
        val generationConfig = setup["generationConfig"]!!.jsonObject
        assertEquals(
            "AUDIO",
            generationConfig["responseModalities"]!!.jsonArray.single().jsonPrimitive.content,
        )
        assertEquals(
            "MINIMAL",
            generationConfig["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content,
        )
        assertEquals(
            "Zephyr",
            generationConfig["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!
                .jsonObject["voiceName"]!!.jsonPrimitive.content,
        )
        assertNotNull(setup["systemInstruction"])
        assertNotNull(setup["inputAudioTranscription"])
        assertNotNull(setup["outputAudioTranscription"])
        val declarations = setup["tools"]!!.jsonArray.single().jsonObject["functionDeclarations"]!!.jsonArray
        assertEquals(AgentToolCatalog.names().size, declarations.size)
        assertTrue(
            declarations.all { it.jsonObject["behavior"]!!.jsonPrimitive.content == "BLOCKING" },
        )

        // Before setupComplete the client must refuse all realtime input.
        assertFalse(client.isSetupComplete)
        assertFalse(client.sendAudio(ByteArray(3200)))
        assertFalse(client.sendVideoJpeg(byteArrayOf(1, 2, 3)))
        assertFalse(client.sendText("too early"))

        // Server acknowledges setup.
        serverSocket.get().send("""{"setupComplete":{}}""")
        assertTrue("setupComplete callback missing", clientSetupLatch.await(5, TimeUnit.SECONDS))
        assertTrue(client.isSetupComplete)
        val setupEvent = clientEvents.poll(5, TimeUnit.SECONDS)
        assertEquals(ServerEvent.SetupComplete, setupEvent)

        // Audio input (raw PCM16 16 kHz) -> base64 Blob with the documented mime type.
        val pcm = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
        assertTrue(client.sendAudio(pcm))
        val audioRoot = Json.parseToJsonElement(serverMessages.poll(5, TimeUnit.SECONDS)!!).jsonObject
        val audio = audioRoot["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject
        assertEquals("audio/pcm;rate=16000", audio["mimeType"]!!.jsonPrimitive.content)
        assertTrue(Base64.getDecoder().decode(audio["data"]!!.jsonPrimitive.content).contentEquals(pcm))

        // Screen frame -> base64 JPEG Blob.
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
        assertTrue(client.sendVideoJpeg(jpeg))
        val videoRoot = Json.parseToJsonElement(serverMessages.poll(5, TimeUnit.SECONDS)!!).jsonObject
        val video = videoRoot["realtimeInput"]!!.jsonObject["video"]!!.jsonObject
        assertEquals("image/jpeg", video["mimeType"]!!.jsonPrimitive.content)
        assertTrue(Base64.getDecoder().decode(video["data"]!!.jsonPrimitive.content).contentEquals(jpeg))

        // Typed prompt.
        assertTrue(client.sendText("What is on my screen?"))
        val textRoot = Json.parseToJsonElement(serverMessages.poll(5, TimeUnit.SECONDS)!!).jsonObject
        assertEquals(
            "What is on my screen?",
            textRoot["realtimeInput"]!!.jsonObject["text"]!!.jsonPrimitive.content,
        )

        // Server streams audio + both transcripts + turnComplete in one frame.
        val modelPcm = ByteArray(480) { (it % 120).toByte() }
        val serverContent =
            buildJsonObject {
                put(
                    "serverContent",
                    buildJsonObject {
                        put(
                            "modelTurn",
                            buildJsonObject {
                                put(
                                    "parts",
                                    JsonArray(
                                        listOf(
                                            buildJsonObject {
                                                put(
                                                    "inlineData",
                                                    buildJsonObject {
                                                        put("mimeType", "audio/pcm;rate=24000")
                                                        put("data", Base64.getEncoder().encodeToString(modelPcm))
                                                    },
                                                )
                                            },
                                        ),
                                    ),
                                )
                            },
                        )
                        put("outputTranscription", buildJsonObject { put("text", "I can see your screen.") })
                        put("inputTranscription", buildJsonObject { put("text", "What is on my screen?") })
                        put("turnComplete", true)
                        put("interactionStatus", "IDLE")
                    },
                )
            }.toString()
        serverSocket.get().send(serverContent)

        val contentEvent = clientEvents.poll(5, TimeUnit.SECONDS) as? ServerEvent.ServerContent
        assertNotNull(contentEvent)
        assertEquals(1, contentEvent!!.audioChunks.size)
        assertTrue(contentEvent.audioChunks.single().contentEquals(modelPcm))
        assertEquals("I can see your screen.", contentEvent.outputTranscript)
        assertEquals("What is on my screen?", contentEvent.inputTranscript)
        assertTrue(contentEvent.turnComplete)
        assertEquals("IDLE", contentEvent.interactionStatus)

        // Tool call round trip.
        serverSocket.get().send(
            """
            {"toolCall":{"functionCalls":[
              {"id":"call_1","name":"draw_annotation","args":{"kind":"BOX","x":350,"y":300,"w":300,"h":160,"label":"Here"}},
              {"id":"call_2","name":"get_ui_tree","args":{"max_elements":10}}
            ]}}
            """.trimIndent(),
        )
        val toolEvent = clientEvents.poll(5, TimeUnit.SECONDS) as? ServerEvent.ToolCall
        assertNotNull(toolEvent)
        assertEquals(listOf("call_1", "call_2"), toolEvent!!.calls.map { it.id })
        assertEquals(listOf("draw_annotation", "get_ui_tree"), toolEvent.calls.map { it.name })
        assertEquals("BOX", toolEvent.calls[0].args["kind"]!!.jsonPrimitive.content)

        assertTrue(
            client.sendToolResponses(
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "call_1")
                            put("name", "draw_annotation")
                            put("response", buildJsonObject { put("ok", true); put("message", "drawn") })
                        },
                        buildJsonObject {
                            put("id", "call_2")
                            put("name", "get_ui_tree")
                            put("response", buildJsonObject { put("ok", true); put("message", "1 node") })
                        },
                    ),
                ),
            ),
        )
        val toolResponseRoot = Json.parseToJsonElement(serverMessages.poll(5, TimeUnit.SECONDS)!!).jsonObject
        val responses = toolResponseRoot["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray
        assertEquals(2, responses.size)
        assertEquals("call_1", responses[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertTrue(responses[0].jsonObject["response"]!!.jsonObject["ok"]!!.jsonPrimitive.content.toBoolean())

        // Clean client close is observed with code 1000.
        client.close(1000, "done")
        val closed = clientClosed.poll(5, TimeUnit.SECONDS)
        assertNotNull(closed)
        assertEquals(1000, closed!!.first)
        assertFalse(client.isOpen)
    }

    @Test
    fun highThinkingUsesNonBlockingToolsInSetup() {
        server.enqueue(MockResponse.Builder().webSocketUpgrade(serverListener).build())
        val client = newClient(wsBase())
        assertTrue(client.connect(setupMessage(ThinkingLevel.HIGH)))
        assertTrue(serverOpen.await(5, TimeUnit.SECONDS))
        val setupRaw = serverMessages.poll(5, TimeUnit.SECONDS)!!
        val declarations =
            Json.parseToJsonElement(setupRaw).jsonObject["setup"]!!.jsonObject["tools"]!!.jsonArray
                .single().jsonObject["functionDeclarations"]!!.jsonArray
        assertTrue(declarations.all { it.jsonObject["behavior"]!!.jsonPrimitive.content == "NON_BLOCKING" })
        client.close(1000, "done")
    }

    @Test
    fun serverErrorCloseCodeIsDelivered() {
        val closeListener =
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.close(1008, "Invalid API key")
                }
            }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(closeListener).build())
        val client = newClient(wsBase())
        assertTrue(client.connect(setupMessage()))

        val closed = clientClosed.poll(8, TimeUnit.SECONDS)
        assertNotNull("onClosed not invoked", closed)
        // OkHttp may deliver server close 1008 directly; tolerate 1000 if the echo raced, but reason
        // must show the server's close reason when code 1008 is propagated.
        if (closed!!.first == 1008) {
            assertTrue(closed.second.contains("Invalid API key"))
        } else {
            assertEquals(1000, closed.first)
        }
        assertFalse(client.isOpen)
    }

    @Test
    fun httpUpgradeFailureIsDeliveredAsFailure() {
        server.enqueue(MockResponse.Builder().code(500).build())
        val client = newClient(wsBase())
        assertTrue(client.connect(setupMessage()))
        val error = clientFailure.poll(8, TimeUnit.SECONDS)
        assertNotNull("onFailure not invoked for HTTP 500 upgrade rejection", error)
        assertFalse(client.isOpen)
    }

    @Test
    fun binaryServerFrameIsParsedAsSetupComplete() {
        server.enqueue(MockResponse.Builder().webSocketUpgrade(serverListener).build())
        val client = newClient(wsBase())
        assertTrue(client.connect(setupMessage()))
        assertTrue(serverOpen.await(5, TimeUnit.SECONDS))
        serverSocket.get().send("""{"setupComplete":{}}""".encodeUtf8())
        assertTrue(clientSetupLatch.await(5, TimeUnit.SECONDS))
        assertTrue(client.isSetupComplete)
        client.close(1000, "done")
    }

    private companion object {
        // Deliberately not shaped like a real Gemini key (avoids secret-scanner false positives);
        // the endpoint encoder accepts any non-blank key and percent-encodes it.
        const val TEST_KEY = "test-api-key-not-real-1234567890"
    }
}
