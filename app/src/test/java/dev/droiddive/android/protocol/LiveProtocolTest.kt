package dev.droiddive.android.protocol

import dev.droiddive.android.data.AppSettings
import dev.droiddive.android.data.ThinkingLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveProtocolTest {
    // ----- helpers -------------------------------------------------------------------------

    private fun parseObject(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun parseArray(json: String): JsonArray = Json.parseToJsonElement(json).jsonArray

    private fun JsonObject.obj(key: String): JsonObject = getValue(key).jsonObject

    private fun JsonObject.arr(key: String): JsonArray = getValue(key).jsonArray

    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content

    private fun JsonObject.bool(key: String): Boolean = getValue(key).jsonPrimitive.boolean

    private fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.int

    private fun noTools(): JsonArray = JsonArray(emptyList())

    // ----- endpoint ------------------------------------------------------------------------

    @Test
    fun endpoint_appendsPercentEncodedKey() {
        assertEquals(
            "${LiveProtocol.DEFAULT_WS_BASE}?key=AIzaTestKey_123-abc",
            LiveProtocol.endpoint("AIzaTestKey_123-abc"),
        )
        assertEquals("${LiveProtocol.DEFAULT_WS_BASE}?key=AQ.TestKey_123-abc", LiveProtocol.endpoint("AQ.TestKey_123-abc"))
        assertEquals(
            "wss://example.test/ws?key=a%20b%2Bc%2Fd%3De%26f%3Fg",
            LiveProtocol.endpoint("a b+c/d=e&f?g", "wss://example.test/ws"),
        )
    }

    @Test
    fun endpoint_rejectsBlankKey() {
        for (blank in listOf("", " ", " \t\n ")) {
            assertThrows(IllegalArgumentException::class.java) {
                LiveProtocol.endpoint(blank)
            }
        }
    }

    // ----- buildSetup ----------------------------------------------------------------------

    @Test
    fun buildSetup_defaultSettingsUseMinimalAndOmitOptionalBlocks() {
        val message = LiveProtocol.buildSetup(AppSettings(), noTools(), "You are DroidDive.")
        assertEquals(setOf("setup"), message.keys)

        val setup = message.obj("setup")
        assertEquals("models/gemini-4-live", setup.str("model"))

        val generationConfig = setup.obj("generationConfig")
        assertEquals(
            listOf("AUDIO"),
            generationConfig.arr("responseModalities").map { it.jsonPrimitive.content },
        )
        assertEquals(
            "Zephyr",
            generationConfig
                .obj("speechConfig")
                .obj("voiceConfig")
                .obj("prebuiltVoiceConfig")
                .str("voiceName"),
        )
        assertEquals("MINIMAL", generationConfig.obj("thinkingConfig").str("thinkingLevel"))
        assertFalse(generationConfig.obj("thinkingConfig").containsKey("thinkingBudget"))
        assertFalse(generationConfig.containsKey("enableAffectiveDialog"))

        val systemInstruction = setup.obj("systemInstruction")
        assertEquals(
            "You are DroidDive.",
            systemInstruction.arr("parts").single().jsonObject.str("text"),
        )

        assertFalse(setup.containsKey("tools"))
        assertEquals(0, setup.obj("inputAudioTranscription").size)
        assertEquals(0, setup.obj("outputAudioTranscription").size)

        val realtimeInputConfig = setup.obj("realtimeInputConfig")
        assertEquals(
            setOf("automaticActivityDetection", "activityHandling", "turnCoverage"),
            realtimeInputConfig.keys,
        )
        val automaticActivityDetection = realtimeInputConfig.obj("automaticActivityDetection")
        assertEquals(
            setOf(
                "disabled",
                "startOfSpeechSensitivity",
                "endOfSpeechSensitivity",
                "prefixPaddingMs",
                "silenceDurationMs",
            ),
            automaticActivityDetection.keys,
        )
        assertFalse(automaticActivityDetection.bool("disabled"))
        assertEquals("START_SENSITIVITY_LOW", automaticActivityDetection.str("startOfSpeechSensitivity"))
        assertEquals("END_SENSITIVITY_LOW", automaticActivityDetection.str("endOfSpeechSensitivity"))
        assertEquals(80, automaticActivityDetection.int("prefixPaddingMs"))
        assertEquals(650, automaticActivityDetection.int("silenceDurationMs"))
        assertEquals("START_OF_ACTIVITY_INTERRUPTS", realtimeInputConfig.str("activityHandling"))
        assertEquals(
            "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO",
            realtimeInputConfig.str("turnCoverage"),
        )

        assertFalse(setup.containsKey("proactivity"))
        assertFalse(setup.containsKey("sessionResumption"))
        assertTrue(setup.obj("contextWindowCompression").containsKey("slidingWindow"))
    }

    @Test
    fun buildSetup_vadTuningStaysStableAcrossThinkingLevelsAndProactivity() {
        val expectedVad =
            parseObject(
                """
                {
                  "disabled": false,
                  "startOfSpeechSensitivity": "START_SENSITIVITY_LOW",
                  "endOfSpeechSensitivity": "END_SENSITIVITY_LOW",
                  "prefixPaddingMs": 80,
                  "silenceDurationMs": 650
                }
                """.trimIndent(),
            )
        for (level in ThinkingLevel.entries) {
            val realtimeInputConfig =
                LiveProtocol
                    .buildSetup(
                        AppSettings(thinkingLevel = level, proactiveVideo = level != ThinkingLevel.MINIMAL),
                        noTools(),
                        "sys",
                    ).obj("setup")
                    .obj("realtimeInputConfig")
            assertEquals(expectedVad, realtimeInputConfig.obj("automaticActivityDetection"))
            assertEquals("START_OF_ACTIVITY_INTERRUPTS", realtimeInputConfig.str("activityHandling"))
            assertEquals(
                "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO",
                realtimeInputConfig.str("turnCoverage"),
            )
        }
    }

    @Test
    fun buildSetup_sendsUppercaseThinkingLevelForEveryLevel() {
        for (level in ThinkingLevel.entries) {
            val setup =
                LiveProtocol
                    .buildSetup(AppSettings(thinkingLevel = level), noTools(), "sys")
                    .obj("setup")
            assertEquals(
                level.name,
                setup.obj("generationConfig").obj("thinkingConfig").str("thinkingLevel"),
            )
        }
    }

    @Test
    fun buildSetup_highThinkingWithProactiveVideoOffOmitsProactivity() {
        val setup =
            LiveProtocol
                .buildSetup(
                    AppSettings(thinkingLevel = ThinkingLevel.HIGH, proactiveVideo = false),
                    noTools(),
                    "sys",
                ).obj("setup")
        assertEquals("HIGH", setup.obj("generationConfig").obj("thinkingConfig").str("thinkingLevel"))
        assertFalse(setup.containsKey("proactivity"))
    }

    @Test
    fun buildSetup_proactiveVideoOnSendsProactivityWithProactiveAudio() {
        val setup =
            LiveProtocol
                .buildSetup(
                    AppSettings(thinkingLevel = ThinkingLevel.LOW, proactiveVideo = true),
                    noTools(),
                    "sys",
                ).obj("setup")
        val proactivity = setup.obj("proactivity")
        assertTrue(proactivity.bool("proactiveAudio"))
        assertTrue(proactivity.bool("proactiveVideo"))
    }

    @Test
    fun buildSetup_normalizesModelVoiceAndIncludesToolsWhenNonEmpty() {
        val tools =
            parseArray(
                """[{"functionDeclarations":[{"name":"tap","description":"Tap a point"}]}]""",
            )
        val setup =
            LiveProtocol
                .buildSetup(
                    AppSettings(model = "models/gemini-4-live", voiceName = "NotARealVoice"),
                    tools,
                    "sys",
                ).obj("setup")
        assertEquals("models/gemini-4-live", setup.str("model"))
        assertEquals(
            "Zephyr",
            setup
                .obj("generationConfig")
                .obj("speechConfig")
                .obj("voiceConfig")
                .obj("prebuiltVoiceConfig")
                .str("voiceName"),
        )
        assertEquals(tools, setup.arr("tools"))

        val fallbackModel =
            LiveProtocol
                .buildSetup(AppSettings(model = "  "), noTools(), "sys")
                .obj("setup")
        assertEquals("models/gemini-4-live", fallbackModel.str("model"))
    }

    @Test
    fun buildSetup_wrapsRawFunctionDeclarationsInSingleTool() {
        val rawDeclarations =
            parseArray(
                """[{"name":"tap","description":"Tap","parameters":{"type":"OBJECT"}},{"name":"wait","description":"Wait"}]""",
            )
        val setup =
            LiveProtocol
                .buildSetup(AppSettings(), rawDeclarations, "sys")
                .obj("setup")
        val tools = setup.arr("tools")
        assertEquals(1, tools.size)
        val tool = tools.single().jsonObject
        assertEquals(setOf("functionDeclarations"), tool.keys)
        assertEquals(rawDeclarations, tool.arr("functionDeclarations"))

        val alreadyWrapped =
            parseArray("""[{"functionDeclarations":[{"name":"tap","description":"Tap"}]}]""")
        val wrappedSetup =
            LiveProtocol
                .buildSetup(AppSettings(), alreadyWrapped, "sys")
                .obj("setup")
        assertEquals(alreadyWrapped, wrappedSetup.arr("tools"))
    }

    @Test
    fun buildSetup_sessionResumptionOnlyWhenHandleNonBlank() {
        val absent =
            LiveProtocol
                .buildSetup(AppSettings(), noTools(), "sys", sessionResumptionHandle = null)
                .obj("setup")
        assertFalse(absent.containsKey("sessionResumption"))

        val blank =
            LiveProtocol
                .buildSetup(AppSettings(), noTools(), "sys", sessionResumptionHandle = "   ")
                .obj("setup")
        assertFalse(blank.containsKey("sessionResumption"))

        val present =
            LiveProtocol
                .buildSetup(AppSettings(), noTools(), "sys", sessionResumptionHandle = " handle-123 ")
                .obj("setup")
        assertEquals("handle-123", present.obj("sessionResumption").str("handle"))

        val first =
            LiveProtocol
                .buildSetup(AppSettings(), noTools(), "sys", resumable = true)
                .obj("setup")
        assertEquals(JsonObject(emptyMap()), first.obj("sessionResumption"))
    }

    // ----- client input messages -----------------------------------------------------------

    @Test
    fun audioInputMessage_encodesPcmBase64AndMimeType() {
        val message = LiveProtocol.audioInputMessage(byteArrayOf(1, 2, 3, -1))
        assertEquals(setOf("realtimeInput"), message.keys)
        val realtimeInput = message.obj("realtimeInput")
        assertEquals(setOf("audio"), realtimeInput.keys)
        val audio = realtimeInput.obj("audio")
        assertEquals("AQID/w==", audio.str("data"))
        assertEquals("audio/pcm;rate=16000", audio.str("mimeType"))
    }

    @Test
    fun videoInputMessage_encodesJpegBase64AndMimeType() {
        val message = LiveProtocol.videoInputMessage(byteArrayOf(1, 2, 3, -1))
        val video = message.obj("realtimeInput").obj("video")
        assertEquals("AQID/w==", video.str("data"))
        assertEquals("image/jpeg", video.str("mimeType"))
    }

    @Test
    fun textInputMessage_andAudioStreamEndMessage() {
        val textMessage = LiveProtocol.textInputMessage("hello world")
        assertEquals("hello world", textMessage.obj("realtimeInput").str("text"))

        val endMessage = LiveProtocol.audioStreamEndMessage()
        val realtimeInput = endMessage.obj("realtimeInput")
        assertEquals(setOf("audioStreamEnd"), realtimeInput.keys)
        assertTrue(realtimeInput.bool("audioStreamEnd"))
    }

    @Test
    fun toolResponseMessage_wrapsFunctionResponses() {
        val responses =
            parseArray(
                """[{"id":"call-1","name":"tap","response":{"ok":true,"message":"tapped"}}]""",
            )
        val message = LiveProtocol.toolResponseMessage(responses)
        assertEquals(responses, message.obj("toolResponse").arr("functionResponses"))
    }

    // ----- server parsing ------------------------------------------------------------------

    @Test
    fun parse_setupCompleteCamelAndSnakeCase() {
        assertEquals(
            listOf<ServerEvent>(ServerEvent.SetupComplete),
            LiveProtocol.parseServerMessage("""{"setupComplete":{}}"""),
        )
        assertEquals(
            listOf<ServerEvent>(ServerEvent.SetupComplete),
            LiveProtocol.parseServerMessage("""{"setup_complete":{}}"""),
        )
    }

    @Test
    fun parse_serverContentAggregatesAudioTextTranscriptsAndFlags() {
        val raw =
            """
            {"serverContent":{
              "modelTurn":{"parts":[
                {"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQID/w=="}},
                {"text":"Hel"},
                {"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"BAUG"}},
                {"text":"lo"}
              ]},
              "inputTranscription":{"text":"hi there"},
              "outputTranscription":{"text":"Hello"},
              "turnComplete":true,
              "interrupted":true,
              "generationComplete":true,
              "interactionStatus":"IDLE"
            }}
            """.trimIndent()

        val events = LiveProtocol.parseServerMessage(raw)
        assertEquals(1, events.size)
        val content = events.single() as ServerEvent.ServerContent
        assertEquals(2, content.audioChunks.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, -1), content.audioChunks[0])
        assertArrayEquals(byteArrayOf(4, 5, 6), content.audioChunks[1])
        assertEquals("hi there", content.inputTranscript)
        assertEquals("Hello", content.outputTranscript)
        assertEquals("Hello", content.modelText)
        assertTrue(content.turnComplete)
        assertTrue(content.interrupted)
        assertTrue(content.generationComplete)
        assertEquals("IDLE", content.interactionStatus)
    }

    @Test
    fun parse_serverContentDefaultsAndIgnoresNonAudioInlineData() {
        val raw =
            """
            {"serverContent":{
              "modelTurn":{"parts":[
                {"inlineData":{"mimeType":"image/jpeg","data":"AQID/w=="}},
                {"inlineData":{"mimeType":"audio/pcm","data":"!!!not-base64!!!"}}
              ]}
            }}
            """.trimIndent()
        val content = LiveProtocol.parseServerMessage(raw).single() as ServerEvent.ServerContent
        assertTrue(content.audioChunks.isEmpty())
        assertNull(content.inputTranscript)
        assertNull(content.outputTranscript)
        assertNull(content.modelText)
        assertNull(content.interactionStatus)
        assertFalse(content.turnComplete)
        assertFalse(content.interrupted)
        assertFalse(content.generationComplete)
    }

    @Test
    fun parse_serverContentEmptyObjectStillEmitsEvent() {
        val content = LiveProtocol.parseServerMessage("""{"serverContent":{}}""").single() as ServerEvent.ServerContent
        assertTrue(content.audioChunks.isEmpty())
        assertNull(content.inputTranscript)
        assertNull(content.outputTranscript)
        assertNull(content.modelText)
        assertNull(content.interactionStatus)
        assertFalse(content.turnComplete)
        assertFalse(content.interrupted)
        assertFalse(content.generationComplete)
    }

    @Test
    fun parse_serverContentToleratesSnakeCaseAndEnumObject() {
        val raw =
            """
            {"server_content":{
              "model_turn":{"parts":[
                {"inline_data":{"mime_type":"audio/pcm","data":"AQID/w=="},"text":"part"}
              ]},
              "input_transcription":{"text":"user words"},
              "output_transcription":{"text":"model words"},
              "turn_complete":true,
              "generation_complete":true,
              "interrupted":false,
              "interaction_status":{"name":"IN_PROGRESS"}
            }}
            """.trimIndent()
        val content = LiveProtocol.parseServerMessage(raw).single() as ServerEvent.ServerContent
        assertEquals(1, content.audioChunks.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, -1), content.audioChunks[0])
        assertEquals("user words", content.inputTranscript)
        assertEquals("model words", content.outputTranscript)
        assertEquals("part", content.modelText)
        assertTrue(content.turnComplete)
        assertTrue(content.generationComplete)
        assertFalse(content.interrupted)
        assertEquals("IN_PROGRESS", content.interactionStatus)

        val statusValue =
            LiveProtocol
                .parseServerMessage("""{"serverContent":{"interactionStatus":{"value":"IDLE"}}}""")
                .single() as ServerEvent.ServerContent
        assertEquals("IDLE", statusValue.interactionStatus)
    }

    @Test
    fun parse_serverContentTreatsInterruptionObjectAsInterrupted() {
        val content =
            LiveProtocol
                .parseServerMessage("""{"serverContent":{"interruption":{"reason":"barge_in"}}}""")
                .single() as ServerEvent.ServerContent
        assertTrue(content.interrupted)
    }

    @Test
    fun parse_toolCallToleratesMissingArgsAndId() {
        val raw =
            """
            {"toolCall":{"functionCalls":[
              {"id":"c1","name":"tap","args":{"x":100,"y":200}},
              {"name":"wait","args":{}},
              {"id":"c3","name":"get_ui_tree"},
              {"id":"c4","name":"open_app","args":null}
            ]}}
            """.trimIndent()
        val event = LiveProtocol.parseServerMessage(raw).single() as ServerEvent.ToolCall
        assertEquals(4, event.calls.size)
        assertEquals(
            ToolCallItem("c1", "tap", parseObject("""{"x":100,"y":200}""")),
            event.calls[0],
        )
        assertEquals(ToolCallItem(null, "wait", JsonObject(emptyMap())), event.calls[1])
        assertEquals(ToolCallItem("c3", "get_ui_tree", JsonObject(emptyMap())), event.calls[2])
        assertEquals(ToolCallItem("c4", "open_app", JsonObject(emptyMap())), event.calls[3])

        val snake =
            LiveProtocol
                .parseServerMessage(
                    """{"tool_call":{"function_calls":[{"id":"s1","name":"swipe","args":{"direction":"up"}}]}}""",
                ).single() as ServerEvent.ToolCall
        assertEquals(ToolCallItem("s1", "swipe", parseObject("""{"direction":"up"}""")), snake.calls.single())
    }

    @Test
    fun parse_toolCallCancellation() {
        val event =
            LiveProtocol
                .parseServerMessage("""{"toolCallCancellation":{"ids":["call-1","call-2"]}}""")
                .single() as ServerEvent.ToolCallCancellation
        assertEquals(listOf("call-1", "call-2"), event.ids)

        val empty =
            LiveProtocol
                .parseServerMessage("""{"tool_call_cancellation":{"ids":[]}}""")
                .single() as ServerEvent.ToolCallCancellation
        assertTrue(empty.ids.isEmpty())
    }

    @Test
    fun parse_goAway() {
        assertEquals(
            ServerEvent.GoAway("10s"),
            LiveProtocol.parseServerMessage("""{"goAway":{"timeLeft":"10s"}}""").single(),
        )
        assertEquals(
            ServerEvent.GoAway("42s"),
            LiveProtocol.parseServerMessage("""{"go_away":{"time_left":"42s"}}""").single(),
        )
        assertEquals(
            ServerEvent.GoAway(null),
            LiveProtocol.parseServerMessage("""{"goAway":{}}""").single(),
        )
    }

    @Test
    fun contextMessage_isUserContentThatMayWaitForAnAnswer() {
        val content = LiveProtocol.contextMessage("Task running", answer = false).obj("clientContent")
        assertEquals("false", content["turnComplete"].toString())
        assertEquals(
            """[{"role":"user","parts":[{"text":"Task running"}]}]""",
            content["turns"].toString(),
        )
    }

    @Test
    fun parse_sessionResumptionUpdate() {
        val event =
            LiveProtocol
                .parseServerMessage("""{"sessionResumptionUpdate":{"newHandle":"handle-abc","resumable":true}}""")
                .single() as ServerEvent.SessionResumptionUpdate
        assertEquals("handle-abc", event.newHandle)
        assertTrue(event.resumable)

        val blank =
            LiveProtocol
                .parseServerMessage("""{"session_resumption_update":{"new_handle":"","resumable":false}}""")
                .single() as ServerEvent.SessionResumptionUpdate
        assertNull(blank.newHandle)
        assertFalse(blank.resumable)
    }

    @Test
    fun parse_usageMetadataMapsPromptResponseAndTotalTokens() {
        val event =
            LiveProtocol
                .parseServerMessage(
                    """{"usageMetadata":{"promptTokenCount":120,"responseTokenCount":45,"totalTokenCount":165}}""",
                ).single() as ServerEvent.UsageMetadata
        assertEquals(ServerEvent.UsageMetadata(120, 45, 165), event)

        val snake =
            LiveProtocol
                .parseServerMessage(
                    """{"usage_metadata":{"prompt_token_count":10,"response_token_count":"7","total_token_count":17}}""",
                ).single() as ServerEvent.UsageMetadata
        assertEquals(ServerEvent.UsageMetadata(10, 7, 17), snake)

        val derivedTotal =
            LiveProtocol
                .parseServerMessage("""{"usageMetadata":{"promptTokenCount":3,"responseTokenCount":4}}""")
                .single() as ServerEvent.UsageMetadata
        assertEquals(ServerEvent.UsageMetadata(3, 4, 7), derivedTotal)
    }

    @Test
    fun parse_multipleKeysInOneMessageEmitsAllEventsInOrder() {
        val events =
            LiveProtocol.parseServerMessage(
                """{"setupComplete":{},"serverContent":{"turnComplete":true,"interactionStatus":"IDLE"}}""",
            )
        assertEquals(2, events.size)
        assertEquals(ServerEvent.SetupComplete, events[0])
        val content = events[1] as ServerEvent.ServerContent
        assertTrue(content.turnComplete)
        assertEquals("IDLE", content.interactionStatus)

        val mixed =
            LiveProtocol.parseServerMessage(
                """{"toolCall":{"functionCalls":[{"id":"1","name":"tap"}]},"usageMetadata":{"promptTokenCount":1,"responseTokenCount":2,"totalTokenCount":3}}""",
            )
        assertEquals(2, mixed.size)
        assertTrue(mixed[0] is ServerEvent.ToolCall)
        assertEquals(ServerEvent.UsageMetadata(1, 2, 3), mixed[1])
    }

    @Test
    fun parse_emptyUnknownAndMalformedInputsNeverCrash() {
        assertEquals(
            listOf<ServerEvent>(ServerEvent.Unknown(emptyList())),
            LiveProtocol.parseServerMessage("{}"),
        )
        assertEquals(
            listOf<ServerEvent>(ServerEvent.Unknown(listOf("foo", "bar"))),
            LiveProtocol.parseServerMessage("""{"foo":1,"bar":{"x":2}}"""),
        )
        assertEquals(
            listOf<ServerEvent>(ServerEvent.Unknown(listOf("serverContent"))),
            LiveProtocol.parseServerMessage("""{"serverContent":"not-an-object"}"""),
        )
        assertTrue(LiveProtocol.parseServerMessage("").isEmpty())
        assertTrue(LiveProtocol.parseServerMessage("   ").isEmpty())
        assertTrue(LiveProtocol.parseServerMessage("{").isEmpty())
        assertTrue(LiveProtocol.parseServerMessage("not json").isEmpty())
        assertTrue(LiveProtocol.parseServerMessage("[]").isEmpty())
        assertTrue(LiveProtocol.parseServerMessage("null").isEmpty())
    }

    @Test
    fun parse_ignoresUnrecognizedExtraKeysWhenKnownKeyPresent() {
        val events =
            LiveProtocol.parseServerMessage(
                """{"serverContent":{"turnComplete":true},"voiceActivity":{"type":"ACTIVITY_START"}}""",
            )
        assertEquals(1, events.size)
        val content = events.single() as ServerEvent.ServerContent
        assertTrue(content.turnComplete)
    }

    // ----- LiveClient local behavior (no network) ------------------------------------------

    private class RecordingListener : LiveClient.Listener {
        val failures = mutableListOf<Throwable>()

        override fun onOpen() = Unit

        override fun onSetupComplete() = Unit

        override fun onEvent(event: ServerEvent) = Unit

        override fun onClosed(code: Int, reason: String) = Unit

        override fun onFailure(error: Throwable) {
            failures.add(error)
        }
    }

    @Test
    fun liveClient_sendsReturnFalseBeforeConnectionAndBlankKeyFailsLocally() {
        val listener = RecordingListener()
        val client = LiveClient("AIzaTestKey_1234567890", listener)
        assertFalse(client.isOpen)
        assertFalse(client.isSetupComplete)
        assertNull(client.lastCloseCode)
        assertNull(client.lastCloseReason)
        assertFalse(client.sendAudio(byteArrayOf(1, 2)))
        assertFalse(client.sendVideoJpeg(byteArrayOf(1, 2)))
        assertFalse(client.sendText("hello"))
        assertFalse(client.sendAudioStreamEnd())
        assertFalse(client.sendToolResponses(JsonArray(emptyList())))
        client.close() // no-op when not connected
        assertTrue(listener.failures.isEmpty())

        val blankListener = RecordingListener()
        val blankClient = LiveClient("   ", blankListener)
        val setup = LiveProtocol.buildSetup(AppSettings(), noTools(), "sys")
        assertFalse(blankClient.connect(setup))
        assertEquals(1, blankListener.failures.size)
        assertTrue(blankListener.failures.single() is IllegalArgumentException)
    }
}
