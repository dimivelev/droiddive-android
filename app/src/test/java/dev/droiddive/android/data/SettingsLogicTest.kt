package dev.droiddive.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for AppSettings defaults and SettingsValidation (normalization, clamping, API key
 * format, voice list). Depends only on AppSettings.kt and JUnit4; Android Keystore behavior is
 * verified on-device and is intentionally not tested here.
 */
class SettingsLogicTest {
    // Built at runtime so the source tree never contains an AIza-style key literal.
    private val keyPrefix = "AI" + "za"

    private fun fakeKey(totalLength: Int, fill: Char = 'x'): String {
        require(totalLength >= keyPrefix.length)
        return keyPrefix + fill.toString().repeat(totalLength - keyPrefix.length)
    }

    private fun assertFpsEquals(expected: Float, actual: Float) {
        assertEquals(expected.toDouble(), actual.toDouble(), 0.0)
    }

    private fun normalize(
        model: String = AppSettings.DEFAULT_MODEL,
        voiceName: String = AppSettings.DEFAULT_VOICE,
        thinkingLevel: ThinkingLevel = ThinkingLevel.MINIMAL,
        screenFps: Float = AppSettings.DEFAULT_SCREEN_FPS,
        jpegQuality: Int = AppSettings.DEFAULT_JPEG_QUALITY,
        maxFrameLongSide: Int = AppSettings.DEFAULT_FRAME_LONG_SIDE,
        proactiveVideo: Boolean = false,
        strictSafety: Boolean = true,
        customInstructions: String = "",
        hapticFeedback: Boolean = true,
    ): AppSettings =
        SettingsValidation.normalize(
            AppSettings(
                model = model,
                voiceName = voiceName,
                thinkingLevel = thinkingLevel,
                screenFps = screenFps,
                jpegQuality = jpegQuality,
                maxFrameLongSide = maxFrameLongSide,
                proactiveVideo = proactiveVideo,
                strictSafety = strictSafety,
                customInstructions = customInstructions,
                hapticFeedback = hapticFeedback,
            ),
        )

    @Test
    fun defaultSettingsMatchContract() {
        val settings = AppSettings()
        assertEquals("gemini-4-live", settings.model)
        assertEquals("Zephyr", settings.voiceName)
        assertEquals(ThinkingLevel.MINIMAL, settings.thinkingLevel)
        assertFpsEquals(1.0f, settings.screenFps)
        assertEquals(70, settings.jpegQuality)
        assertEquals(1280, settings.maxFrameLongSide)
        assertFalse(settings.proactiveVideo)
        assertTrue(settings.strictSafety)
        assertEquals("", settings.customInstructions)
        assertTrue(settings.hapticFeedback)
    }

    @Test
    fun thinkingLevelExposesAllContractValues() {
        assertEquals(
            listOf("MINIMAL", "LOW", "MEDIUM", "HIGH"),
            ThinkingLevel.entries.map { it.name },
        )
    }

    @Test
    fun voicesIncludeRequiredLiveVoices() {
        val required = listOf("Zephyr", "Puck", "Charon", "Kore", "Fenrir", "Aoede", "Leda", "Orus")
        for (voice in required) {
            assertTrue("VOICES is missing $voice", voice in SettingsValidation.VOICES)
        }
    }

    @Test
    fun voicesAreBoundedDistinctAndNonBlank() {
        val voices = SettingsValidation.VOICES
        assertTrue("VOICES must have at most 20 entries", voices.size <= 20)
        assertTrue("VOICES must have several entries", voices.size >= 8)
        assertEquals("VOICES must not contain duplicates", voices.size, voices.toSet().size)
        assertTrue("VOICES must not contain blank names", voices.all { it.isNotBlank() })
        assertTrue(AppSettings.DEFAULT_VOICE in voices)
    }

    @Test
    fun normalizeKeepsOfficialModel() {
        assertEquals("gemini-4-live", normalize(model = "gemini-4-live").model)
        assertEquals("gemini-4-live", normalize(model = "  gemini-4-live  ").model)
    }

    @Test
    fun normalizeFallsBackForInvalidModel() {
        val invalid =
            listOf(
                "",
                "   ",
                "gemini-3-live",
                "models/gemini-4-live",
                "gemini-4-live-001",
                "GEMINI-4-LIVE",
                "gemini-4-pro",
                "gemini-4-live\u0000",
            )
        for (model in invalid) {
            assertEquals("model=$model", "gemini-4-live", normalize(model = model).model)
        }
    }

    @Test
    fun normalizeAcceptsEveryListedVoice() {
        for (voice in SettingsValidation.VOICES) {
            assertEquals(voice, normalize(voiceName = voice).voiceName)
        }
    }

    @Test
    fun normalizeTrimsKnownVoice() {
        assertEquals("Puck", normalize(voiceName = "  Puck\n").voiceName)
    }

    @Test
    fun normalizeFallsBackForUnknownVoice() {
        val invalid = listOf("", "   ", "unknown", "alloy", "zephyr", "puck", "Puck2")
        for (voice in invalid) {
            assertEquals("voice='$voice'", "Zephyr", normalize(voiceName = voice).voiceName)
        }
    }

    @Test
    fun normalizeClampsScreenFps() {
        assertFpsEquals(0.5f, normalize(screenFps = -3.0f).screenFps)
        assertFpsEquals(0.5f, normalize(screenFps = 0.0f).screenFps)
        assertFpsEquals(0.5f, normalize(screenFps = 0.49f).screenFps)
        assertFpsEquals(0.5f, normalize(screenFps = 0.5f).screenFps)
        assertFpsEquals(0.75f, normalize(screenFps = 0.75f).screenFps)
        assertFpsEquals(1.0f, normalize(screenFps = 1.0f).screenFps)
        assertFpsEquals(1.0f, normalize(screenFps = 1.01f).screenFps)
        assertFpsEquals(1.0f, normalize(screenFps = 30.0f).screenFps)
        assertFpsEquals(0.5f, normalize(screenFps = Float.NEGATIVE_INFINITY).screenFps)
        assertFpsEquals(1.0f, normalize(screenFps = Float.POSITIVE_INFINITY).screenFps)
        assertFpsEquals(1.0f, normalize(screenFps = Float.NaN).screenFps)
    }

    @Test
    fun normalizeClampsJpegQuality() {
        assertEquals(40, normalize(jpegQuality = -5).jpegQuality)
        assertEquals(40, normalize(jpegQuality = 0).jpegQuality)
        assertEquals(40, normalize(jpegQuality = 39).jpegQuality)
        assertEquals(40, normalize(jpegQuality = 40).jpegQuality)
        assertEquals(60, normalize(jpegQuality = 60).jpegQuality)
        assertEquals(70, normalize(jpegQuality = 70).jpegQuality)
        assertEquals(70, normalize().jpegQuality)
        assertEquals(85, normalize(jpegQuality = 85).jpegQuality)
        assertEquals(85, normalize(jpegQuality = 86).jpegQuality)
        assertEquals(85, normalize(jpegQuality = 500).jpegQuality)
    }

    @Test
    fun normalizeClampsMaxFrameLongSide() {
        assertEquals(512, normalize(maxFrameLongSide = -1).maxFrameLongSide)
        assertEquals(512, normalize(maxFrameLongSide = 0).maxFrameLongSide)
        assertEquals(512, normalize(maxFrameLongSide = 511).maxFrameLongSide)
        assertEquals(512, normalize(maxFrameLongSide = 512).maxFrameLongSide)
        assertEquals(1024, normalize(maxFrameLongSide = 1024).maxFrameLongSide)
        assertEquals(1280, normalize(maxFrameLongSide = 1280).maxFrameLongSide)
        assertEquals(1280, normalize().maxFrameLongSide)
        assertEquals(1280, normalize(maxFrameLongSide = 1281).maxFrameLongSide)
        assertEquals(1280, normalize(maxFrameLongSide = 10_000).maxFrameLongSide)
    }

    @Test
    fun normalizeTruncatesCustomInstructionsTo1500Chars() {
        val exact = "a".repeat(1500)
        assertEquals(exact, normalize(customInstructions = exact).customInstructions)
        val tooLong = "b".repeat(1600)
        val normalized = normalize(customInstructions = tooLong).customInstructions
        assertEquals(1500, normalized.length)
        assertEquals("b".repeat(1500), normalized)
        assertEquals("", normalize(customInstructions = "").customInstructions)
        val short = "Only use the camera when I ask."
        assertEquals(short, normalize(customInstructions = short).customInstructions)
    }

    @Test
    fun normalizePreservesValidUserChoices() {
        val input =
            AppSettings(
                model = "gemini-4-live",
                voiceName = "Kore",
                thinkingLevel = ThinkingLevel.HIGH,
                screenFps = 0.5f,
                jpegQuality = 72,
                maxFrameLongSide = 1280,
                proactiveVideo = true,
                strictSafety = false,
                customInstructions = "Be brief.",
                hapticFeedback = false,
            )
        assertEquals(input, SettingsValidation.normalize(input))
    }

    @Test
    fun normalizeIsIdempotent() {
        val messy =
            AppSettings(
                model = "not-a-model",
                voiceName = "not-a-voice",
                thinkingLevel = ThinkingLevel.MEDIUM,
                screenFps = 99.0f,
                jpegQuality = 999,
                maxFrameLongSide = 1,
                proactiveVideo = true,
                strictSafety = true,
                customInstructions = "x".repeat(2000),
                hapticFeedback = false,
            )
        val once = SettingsValidation.normalize(messy)
        assertEquals(once, SettingsValidation.normalize(once))
        assertEquals("gemini-4-live", once.model)
        assertEquals("Zephyr", once.voiceName)
        assertEquals(ThinkingLevel.MEDIUM, once.thinkingLevel)
        assertFpsEquals(1.0f, once.screenFps)
        assertEquals(85, once.jpegQuality)
        assertEquals(512, once.maxFrameLongSide)
        assertEquals(1500, once.customInstructions.length)
        assertTrue(once.proactiveVideo)
        assertFalse(once.hapticFeedback)
    }

    @Test
    fun validApiKeyFormatsAreAccepted() {
        assertTrue(SettingsValidation.isValidApiKeyFormat(fakeKey(20)))
        assertTrue(SettingsValidation.isValidApiKeyFormat(fakeKey(39)))
        assertTrue(SettingsValidation.isValidApiKeyFormat(fakeKey(512)))
        assertTrue(SettingsValidation.isValidApiKeyFormat(fakeKey(39, '_')))
        assertTrue(SettingsValidation.isValidApiKeyFormat(fakeKey(39, '-')))
        assertTrue(SettingsValidation.isValidApiKeyFormat(fakeKey(39, '7')))
    }

    @Test
    fun apiKeyToleratesSurroundingWhitespace() {
        val key = fakeKey(39)
        assertTrue(SettingsValidation.isValidApiKeyFormat("  $key  "))
        assertTrue(SettingsValidation.isValidApiKeyFormat("\n\t $key \r\n"))
        assertTrue(SettingsValidation.isValidApiKeyFormat("\u00A0$key\u00A0"))
    }

    @Test
    fun apiKeyLengthBoundsAreEnforcedAfterTrimming() {
        assertFalse(SettingsValidation.isValidApiKeyFormat(fakeKey(19)))
        assertFalse(SettingsValidation.isValidApiKeyFormat(fakeKey(513)))
        assertFalse(SettingsValidation.isValidApiKeyFormat(""))
        assertFalse(SettingsValidation.isValidApiKeyFormat("   \n\t "))
        // Padding whitespace must not make a short key pass.
        assertFalse(SettingsValidation.isValidApiKeyFormat("   " + fakeKey(19) + "   "))
    }

    @Test
    fun googlesNewerKeysAreAccepted() {
        for (length in listOf(53, 87)) assertTrue(SettingsValidation.isValidApiKeyFormat("AQ." + "Ab8_-x".repeat(20).take(length - 3)))
        assertFalse(SettingsValidation.isValidApiKeyFormat("AQ.short"))
        assertFalse(SettingsValidation.isValidApiKeyFormat("AQ" + "x".repeat(50)))
        assertFalse(SettingsValidation.isValidApiKeyFormat("AQ." + "x".repeat(20) + " " + "x".repeat(20)))
    }

    @Test
    fun apiKeyMustStartWithGeminiPrefix() {
        assertFalse(SettingsValidation.isValidApiKeyFormat("AIzb" + "x".repeat(35)))
        assertFalse(SettingsValidation.isValidApiKeyFormat("aiza" + "x".repeat(35)))
        assertFalse(SettingsValidation.isValidApiKeyFormat("x" + fakeKey(38)))
        assertFalse(SettingsValidation.isValidApiKeyFormat("AIz"))
    }

    @Test
    fun apiKeyRejectsInternalWhitespaceAndControlCharacters() {
        val base = fakeKey(39)
        val head = base.substring(0, 10)
        val tail = base.substring(11)
        assertFalse(SettingsValidation.isValidApiKeyFormat(head + " " + tail))
        assertFalse(SettingsValidation.isValidApiKeyFormat(head + "\t" + tail))
        assertFalse(SettingsValidation.isValidApiKeyFormat(head + "\n" + tail))
        assertFalse(SettingsValidation.isValidApiKeyFormat(head + "\r" + tail))
        assertFalse(SettingsValidation.isValidApiKeyFormat(head + "\u00A0" + tail))
        assertFalse(SettingsValidation.isValidApiKeyFormat(head + "\u0000" + tail))
        assertFalse(SettingsValidation.isValidApiKeyFormat(head + "\u001F" + tail))
        assertFalse(SettingsValidation.isValidApiKeyFormat(head + "\u0085" + tail))
        // Control characters are not tolerated as surrounding whitespace.
        assertFalse(SettingsValidation.isValidApiKeyFormat("\u0000$base"))
        assertFalse(SettingsValidation.isValidApiKeyFormat("$base\u007F"))
    }
}
