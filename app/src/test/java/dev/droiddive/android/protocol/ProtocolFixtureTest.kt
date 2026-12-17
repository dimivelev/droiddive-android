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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * Contract tests that pin the canonical Live API JSON fixtures in `tools/fixtures/` against
 * [LiveProtocol] parsing and builder output. Kept pure JVM (no Android APIs).
 */
class ProtocolFixtureTest {
    private lateinit var fixturesDir: File

    @Before
    fun locateFixtures() {
        val candidates =
            listOf(
                File("tools/fixtures"),
                File("../tools/fixtures"),
                File("../../tools/fixtures"),
            )
        fixturesDir = candidates.firstOrNull { it.isDirectory } ?: File("tools/fixtures")
        assumeTrue(
            "tools/fixtures not found from ${File(".").absolutePath}",
            fixturesDir.isDirectory,
        )
    }

    // ----- helpers -------------------------------------------------------------------------

    private fun fixtureText(name: String): String = File(fixturesDir, name).readText()

    private fun fixtureObject(name: String): JsonObject {
        val raw = fixtureText(name)
        return Json.parseToJsonElement(raw).jsonObject
    }

    private fun parseObject(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun JsonObject.obj(key: String): JsonObject = getValue(key).jsonObject

    private fun JsonObject.arr(key: String): JsonArray = getValue(key).jsonArray

    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content

    private fun JsonObject.bool(key: String): Boolean = getValue(key).jsonPrimitive.boolean

    private fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.int

    private val expectedFixtureFiles =
        listOf(
            "setup_request_minimal.json",
            "setup_request_high_thinking.json",
            "server_setup_complete.json",
            "server_audio_transcript.json",
            "server_interrupted.json",
            "server_tool_call.json",
            "client_tool_response.json",
            "server_goaway.json",
            "server_session_resumption.json",
            "server_usage.json",
            "client_audio.json",
            "client_video.json",
            "client_text.json",
            "server_partial_noise.json",
        )

    // ----- fixture presence / shape --------------------------------------------------------

    @Test
    fun allFixtureFilesExistAndAreValidJsonObjects() {
        for (name in expectedFixtureFiles) {
            val file = File(fixturesDir, name)
            assertTrue("missing fixture $name", file.isFile)
            val raw = file.readText()
            assertTrue("fixture $name is empty", raw.isNotBlank())
            val parsed = Json.parseToJsonElement(raw)
            assertTrue("fixture $name must be a JSON object", parsed is JsonObject)
            assertTrue("fixture $name must not be empty", (parsed as JsonObject).isNotEmpty())
        }
    }

    @Test
    fun setupRequestMinimal_matchesCanonicalModelAndAudioModality() {
        val fixture = fixtureObject("setup_request_minimal.json")
        assertEquals(setOf("setup"), fixture.keys)
        val setup = fixture.obj("setup")
        assertEquals("models/gemini-4-live", setup.str("model"))
        assertEquals(
            listOf("AUDIO"),
            setup.obj("generationConfig").arr("responseModalities").map { it.jsonPrimitive.content },
        )
        assertFalse(setup.containsKey("tools"))
        assertFalse(setup.containsKey("systemInstruction"))
    }

    @Test
    fun setupRequestHighThinking_usesHighThinkingNonBlockingToolsAndNoForbiddenFields() {
        val raw = fixtureText("setup_request_high_thinking.json")
        val setup = fixtureObject("setup_request_high_thinking.json").obj("setup")
        assertEquals("models/gemini-4-live", setup.str("model"))

        val generationConfig = setup.obj("generationConfig")
        assertEquals(
            listOf("AUDIO"),
            generationConfig.arr("responseModalities").map { it.jsonPrimitive.content },
        )
        val speech =
            generationConfig
                .obj("speechConfig")
                .obj("voiceConfig")
                .obj("prebuiltVoiceConfig")
        assertEquals("Kore", speech.str("voiceName"))
        assertEquals("en-US", generationConfig.obj("speechConfig").str("languageCode"))

        val thinkingConfig = generationConfig.obj("thinkingConfig")
        assertEquals("HIGH", thinkingConfig.str("thinkingLevel"))
        assertTrue(thinkingConfig.bool("includeThoughts"))
        assertFalse(generationConfig.containsKey("enableAffectiveDialog"))
        assertFalse(thinkingConfig.containsKey("thinkingBudget"))

        val prompt =
            setup
                .obj("systemInstruction")
                .arr("parts")
                .single()
                .jsonObject
                .str("text")
        assertTrue(prompt.isNotBlank())

        val declarations =
            setup
                .arr("tools")
                .single()
                .jsonObject
                .arr("functionDeclarations")
                .map { it.jsonObject }
        assertEquals(
            listOf("draw_annotation", "get_ui_tree"),
            declarations.map { it.str("name") },
        )
        assertTrue(declarations.all { it.str("behavior") == "NON_BLOCKING" })
        for (declaration in declarations) {
            val parameters = declaration.obj("parameters")
            assertEquals("OBJECT", parameters.str("type"))
            assertTrue(parameters.containsKey("properties"))
        }

        assertEquals(0, setup.obj("inputAudioTranscription").size)
        assertEquals(0, setup.obj("outputAudioTranscription").size)
        assertTrue(setup.obj("realtimeInputConfig").obj("automaticActivityDetection").containsKey("silenceDurationMs"))
        assertEquals(
            "START_OF_ACTIVITY_INTERRUPTS",
            setup.obj("realtimeInputConfig").str("activityHandling"),
        )
        assertEquals(
            "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO",
            setup.obj("realtimeInputConfig").str("turnCoverage"),
        )
        assertTrue(setup.obj("proactivity").bool("proactiveAudio"))
        assertFalse(setup.obj("proactivity").bool("proactiveVideo"))
        assertTrue(setup.containsKey("sessionResumption"))
        assertTrue(setup.obj("contextWindowCompression").containsKey("slidingWindow"))

        assertFalse("fixture must not contain scheduling in thinking mode", raw.contains("\"scheduling\""))
        assertFalse("fixture must not contain thinkingBudget", raw.contains("thinkingBudget"))
        assertFalse("fixture must not contain enableAffectiveDialog", raw.contains("enableAffectiveDialog"))
    }

    // ----- server fixtures -> LiveProtocol.parseServerMessage ------------------------------

    @Test
    fun serverSetupComplete_parsesToSetupCompleteEvent() {
        val events = LiveProtocol.parseServerMessage(fixtureText("server_setup_complete.json"))
        assertEquals(listOf<ServerEvent>(ServerEvent.SetupComplete), events)
    }

    @Test
    fun serverAudioTranscript_parsesAudioTranscriptsTurnFlagsAndInteractionStatus() {
        val fixture = fixtureObject("server_audio_transcript.json")
        val fixtureContent = fixture.obj("serverContent")
        val audioPart = fixtureContent.obj("modelTurn").arr("parts").single().jsonObject
        val inlineData = audioPart.obj("inlineData")
        assertEquals("audio/pcm;rate=24000", inlineData.str("mimeType"))
        val expectedPcm = Base64.getDecoder().decode(inlineData.str("data"))
        assertTrue(expectedPcm.isNotEmpty())
        assertEquals(0, expectedPcm.size % 2)

        val events = LiveProtocol.parseServerMessage(fixtureText("server_audio_transcript.json"))
        assertEquals(1, events.size)
        val content = events.single() as ServerEvent.ServerContent

        assertEquals(1, content.audioChunks.size)
        assertTrue(content.audioChunks.single().isNotEmpty())
        assertArrayEquals(expectedPcm, content.audioChunks.single())
        assertEquals(2400, content.audioChunks.single().size)

        assertEquals("Open the clock app.", fixtureContent.obj("inputTranscription").str("text"))
        assertEquals("Sure, opening it now.", fixtureContent.obj("outputTranscription").str("text"))
        assertEquals("Open the clock app.", content.inputTranscript)
        assertEquals("Sure, opening it now.", content.outputTranscript)

        assertTrue(content.turnComplete)
        assertFalse(content.interrupted)
        assertFalse(content.generationComplete)
        assertEquals("IDLE", content.interactionStatus)
        assertNull(content.modelText)
    }

    @Test
    fun serverInterrupted_parsesBargeInWithTurnCompleteIdle() {
        val fixtureContent = fixtureObject("server_interrupted.json").obj("serverContent")
        assertTrue(fixtureContent.bool("interrupted"))
        assertTrue(fixtureContent.bool("turnComplete"))
        assertEquals("IDLE", fixtureContent.str("interactionStatus"))

        val events = LiveProtocol.parseServerMessage(fixtureText("server_interrupted.json"))
        assertEquals(1, events.size)
        val content = events.single() as ServerEvent.ServerContent
        assertTrue(content.interrupted)
        assertTrue(content.turnComplete)
        assertEquals("IDLE", content.interactionStatus)
        assertFalse(content.generationComplete)
        assertTrue(content.audioChunks.isEmpty())
        assertNull(content.inputTranscript)
        assertNull(content.outputTranscript)
        assertNull(content.modelText)
    }

    @Test
    fun serverToolCall_parsesTwoCallsIdsNamesAndArgsExactly() {
        val fixture = fixtureObject("server_tool_call.json")
        val fixtureCalls = fixture.obj("toolCall").arr("functionCalls")
        assertEquals(2, fixtureCalls.size)

        val events = LiveProtocol.parseServerMessage(fixtureText("server_tool_call.json"))
        assertEquals(1, events.size)
        val toolCall = events.single() as ServerEvent.ToolCall
        assertEquals(2, toolCall.calls.size)

        val ids = toolCall.calls.map { it.id }
        val names = toolCall.calls.map { it.name }
        assertEquals(listOf("call_1", "call_2"), ids)
        assertEquals(listOf("draw_annotation", "get_ui_tree"), names)
        assertEquals(fixtureCalls.map { it.jsonObject.str("id") }, ids)
        assertEquals(fixtureCalls.map { it.jsonObject.str("name") }, names)

        for (index in toolCall.calls.indices) {
            assertEquals(fixtureCalls[index].jsonObject.obj("args"), toolCall.calls[index].args)
        }

        val draw = toolCall.calls[0]
        assertEquals(
            ToolCallItem(
                id = "call_1",
                name = "draw_annotation",
                args =
                    parseObject(
                        """{"kind":"BOX","x":350,"y":300,"w":300,"h":160,"label":"Mock target"}""",
                    ),
            ),
            draw,
        )
        assertEquals("BOX", draw.args.str("kind"))
        assertEquals(350, draw.args.int("x"))
        assertEquals(300, draw.args.int("y"))
        assertEquals(300, draw.args.int("w"))
        assertEquals(160, draw.args.int("h"))
        assertEquals("Mock target", draw.args.str("label"))

        val tree = toolCall.calls[1]
        assertEquals(
            ToolCallItem(
                id = "call_2",
                name = "get_ui_tree",
                args = parseObject("""{"max_elements":10}"""),
            ),
            tree,
        )
        assertEquals(10, tree.args.int("max_elements"))
    }

    @Test
    fun serverGoAway_parsesTimeLeft() {
        assertEquals("50s", fixtureObject("server_goaway.json").obj("goAway").str("timeLeft"))
        val event = LiveProtocol.parseServerMessage(fixtureText("server_goaway.json")).single()
        assertEquals(ServerEvent.GoAway("50s"), event)
    }

    @Test
    fun serverSessionResumption_parsesHandleAndResumableFlag() {
        val update = fixtureObject("server_session_resumption.json").obj("sessionResumptionUpdate")
        assertTrue(update.str("newHandle").isNotBlank())
        assertEquals("mock-handle-001", update.str("newHandle"))
        assertTrue(update.bool("resumable"))

        val event = LiveProtocol.parseServerMessage(fixtureText("server_session_resumption.json")).single()
        assertEquals(
            ServerEvent.SessionResumptionUpdate(newHandle = "mock-handle-001", resumable = true),
            event,
        )
    }

    @Test
    fun serverUsage_parsesTotalTokenCount() {
        val fixture = fixtureObject("server_usage.json")
        assertTrue(fixture.containsKey("usageMetadata"))
        assertEquals(1234, fixture.obj("usageMetadata").int("totalTokenCount"))

        val event = LiveProtocol.parseServerMessage(fixtureText("server_usage.json")).single()
        assertEquals(ServerEvent.UsageMetadata(0, 0, 1234), event)
        val usage = event as ServerEvent.UsageMetadata
        assertEquals(1234, usage.totalTokenCount)
        assertEquals(0, usage.totalPromptTokens)
        assertEquals(0, usage.totalResponseTokens)
    }

    @Test
    fun serverPartialNoise_isToleratedAndKeepsOnlyDecodableAudio() {
        val raw = fixtureText("server_partial_noise.json")
        assertTrue(raw.contains("\"unknownTopLevel\""))
        assertTrue(raw.contains("\"unknownField\""))

        val events = LiveProtocol.parseServerMessage(raw)
        assertEquals(1, events.size)
        val content = events.single() as ServerEvent.ServerContent

        // Only the audio/pcm inlineData "AAA=" (2 zero bytes) is kept; image/png is ignored.
        assertEquals(1, content.audioChunks.size)
        assertArrayEquals(byteArrayOf(0, 0), content.audioChunks.single())

        // Text part is surfaced as modelText; empty outputTranscription is dropped to null.
        assertEquals("non-audio part should be ignored", content.modelText)
        assertNull(content.outputTranscript)
        assertNull(content.inputTranscript)

        assertFalse(content.turnComplete)
        assertFalse(content.interrupted)
        assertFalse(content.generationComplete)
        assertEquals("IN_PROGRESS", content.interactionStatus)
    }

    // ----- client builders <-> canonical fixtures ------------------------------------------

    @Test
    fun clientFixtureBuilders_matchCanonicalWireMessages() {
        val audioFixture = fixtureObject("client_audio.json")
        val audio = audioFixture.obj("realtimeInput").obj("audio")
        assertEquals("audio/pcm;rate=16000", audio.str("mimeType"))
        val pcm = Base64.getDecoder().decode(audio.str("data"))
        assertEquals(3200, pcm.size)
        assertEquals(0, pcm.size % 2)
        assertEquals(audioFixture, LiveProtocol.audioInputMessage(pcm))

        val videoFixture = fixtureObject("client_video.json")
        val video = videoFixture.obj("realtimeInput").obj("video")
        assertEquals("image/jpeg", video.str("mimeType"))
        val jpeg = Base64.getDecoder().decode(video.str("data"))
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
            jpeg.copyOfRange(0, 3),
        )
        assertEquals(videoFixture, LiveProtocol.videoInputMessage(jpeg))

        val textFixture = fixtureObject("client_text.json")
        val text = textFixture.obj("realtimeInput").str("text")
        assertEquals("What is on my screen?", text)
        assertEquals(textFixture, LiveProtocol.textInputMessage(text))

        val toolResponseFixture = fixtureObject("client_tool_response.json")
        val responses = toolResponseFixture.obj("toolResponse").arr("functionResponses")
        assertEquals(toolResponseFixture, LiveProtocol.toolResponseMessage(responses))
        assertEquals(
            listOf("call_1", "call_2"),
            responses.map { it.jsonObject.str("id") },
        )
        assertEquals(
            listOf("draw_annotation", "get_ui_tree"),
            responses.map { it.jsonObject.str("name") },
        )
        assertTrue(responses.all { it.jsonObject.obj("response").bool("ok") })
        assertFalse(
            "tool response fixture must not use scheduling (invalid in thinking modes)",
            toolResponseFixture.toString().contains("scheduling"),
        )

        assertEquals(
            parseObject("""{"realtimeInput":{"audioStreamEnd":true}}"""),
            LiveProtocol.audioStreamEndMessage(),
        )
    }

    @Test
    fun setupBuilder_producesExpectedWireFieldsForMinimalAndHighThinking() {
        val highSetupFixture = fixtureObject("setup_request_high_thinking.json").obj("setup")
        val tools = highSetupFixture.arr("tools")
        val prompt =
            highSetupFixture
                .obj("systemInstruction")
                .arr("parts")
                .single()
                .jsonObject
                .str("text")

        // Default settings: MINIMAL thinking, Zephyr voice, no proactivity/sessionResumption.
        val minimalMessage = LiveProtocol.buildSetup(AppSettings(), tools, prompt)
        assertEquals(setOf("setup"), minimalMessage.keys)
        val setup = minimalMessage.obj("setup")
        assertEquals("models/gemini-4-live", setup.str("model"))
        assertEquals(
            setOf(
                "model",
                "generationConfig",
                "systemInstruction",
                "tools",
                "inputAudioTranscription",
                "outputAudioTranscription",
                "realtimeInputConfig",
                "contextWindowCompression",
            ),
            setup.keys,
        )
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

        assertEquals(tools, setup.arr("tools"))
        assertEquals(
            prompt,
            setup.obj("systemInstruction").arr("parts").single().jsonObject.str("text"),
        )
        assertEquals(0, setup.obj("inputAudioTranscription").size)
        assertEquals(0, setup.obj("outputAudioTranscription").size)
        assertFalse(setup.obj("realtimeInputConfig").obj("automaticActivityDetection").bool("disabled"))
        assertEquals(
            "TURN_INCLUDES_AUDIO_ACTIVITY_AND_ALL_VIDEO",
            setup.obj("realtimeInputConfig").str("turnCoverage"),
        )
        assertFalse(setup.containsKey("proactivity"))
        assertFalse(setup.containsKey("sessionResumption"))
        assertTrue(setup.obj("contextWindowCompression").containsKey("slidingWindow"))
        assertFalse(minimalMessage.toString().contains("thinkingBudget"))
        assertFalse(minimalMessage.toString().contains("enableAffectiveDialog"))

        // High thinking + proactive video + resumption handle.
        val highMessage =
            LiveProtocol.buildSetup(
                AppSettings(
                    voiceName = "Kore",
                    thinkingLevel = ThinkingLevel.HIGH,
                    proactiveVideo = true,
                ),
                tools,
                prompt,
                sessionResumptionHandle = "mock-handle-001",
            )
        val highSetup = highMessage.obj("setup")
        val highGen = highSetup.obj("generationConfig")
        assertEquals("models/gemini-4-live", highSetup.str("model"))
        assertEquals("HIGH", highGen.obj("thinkingConfig").str("thinkingLevel"))
        assertEquals(
            "Kore",
            highGen
                .obj("speechConfig")
                .obj("voiceConfig")
                .obj("prebuiltVoiceConfig")
                .str("voiceName"),
        )
        assertTrue(highSetup.obj("proactivity").bool("proactiveAudio"))
        assertTrue(highSetup.obj("proactivity").bool("proactiveVideo"))
        assertEquals("mock-handle-001", highSetup.obj("sessionResumption").str("handle"))
        assertEquals(tools, highSetup.arr("tools"))

        // Blank handle and blank tools are omitted, never serialized as null/empty blocks.
        val noToolsOrHandle =
            LiveProtocol.buildSetup(
                AppSettings(),
                JsonArray(emptyList()),
                prompt,
                sessionResumptionHandle = "   ",
            ).obj("setup")
        assertFalse(noToolsOrHandle.containsKey("tools"))
        assertFalse(noToolsOrHandle.containsKey("sessionResumption"))
    }
}
