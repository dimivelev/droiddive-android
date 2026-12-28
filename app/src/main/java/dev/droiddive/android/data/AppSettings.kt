package dev.droiddive.android.data

/**
 * Reasoning/thinking depth requested from Gemini 4 Live.
 *
 * Defaults to [MINIMAL] (the model's fast mode; synchronous tools stay usable).
 */
enum class ThinkingLevel {
    MINIMAL,
    LOW,
    MEDIUM,
    HIGH,
}

/** When DroidDive shows a card and waits for a yes. What it refuses, and secrets, do not depend on this. */
enum class AskFirst {
    /** Never: a step that cannot be taken back is done without a question. */
    NEVER,

    /** Before steps that send, publish, call, cost money, delete, install or change permissions or the account. */
    IMPORTANT,

    /** Also when only a word or an icon without a name looks risky. */
    ALWAYS,
}

/**
 * User-configurable DroidDive settings.
 *
 * Defaults are the safe product defaults: official `gemini-4-live` model, 1 FPS screen frames at
 * JPEG quality 70 / long side 1280 (higher-fidelity frames for better tap/vision accuracy),
 * strict safety on, no custom instructions, haptics on.
 *
 * Values read from storage or entered by the UI should be passed through
 * [SettingsValidation.normalize] before use.
 */
data class AppSettings(
    val model: String = DEFAULT_MODEL,
    val voiceName: String = DEFAULT_VOICE,
    val thinkingLevel: ThinkingLevel = ThinkingLevel.MINIMAL,
    val screenFps: Float = DEFAULT_SCREEN_FPS,
    val jpegQuality: Int = DEFAULT_JPEG_QUALITY,
    val maxFrameLongSide: Int = DEFAULT_FRAME_LONG_SIDE,
    val proactiveVideo: Boolean = false,
    val strictSafety: Boolean = true,
    val askFirst: AskFirst = AskFirst.IMPORTANT,
    val customInstructions: String = "",
    val hapticFeedback: Boolean = true,
) {
    companion object {
        /** The only model path supported by DroidDive (sent over Live API as `models/gemini-4-live`). */
        const val DEFAULT_MODEL: String = "gemini-4-live"
        const val DEFAULT_VOICE: String = "Zephyr"

        const val MIN_SCREEN_FPS: Float = 0.5f
        const val MAX_SCREEN_FPS: Float = 1.0f
        const val DEFAULT_SCREEN_FPS: Float = 1.0f

        const val MIN_JPEG_QUALITY: Int = 40
        const val MAX_JPEG_QUALITY: Int = 85
        const val DEFAULT_JPEG_QUALITY: Int = 70

        const val MIN_FRAME_LONG_SIDE: Int = 512
        const val MAX_FRAME_LONG_SIDE: Int = 1280
        const val DEFAULT_FRAME_LONG_SIDE: Int = 1280

        const val MAX_CUSTOM_INSTRUCTIONS: Int = 1500

        const val API_KEY_PREFIX: String = "AIza"

        /** Google AI Studio makes only these since May 2026. Google does not document their form, so little is checked. */
        const val NEW_API_KEY_PREFIX: String = "AQ."
        val API_KEY_PREFIXES: List<String> = listOf(API_KEY_PREFIX, NEW_API_KEY_PREFIX)
        const val MIN_API_KEY_LENGTH: Int = 20
        const val MAX_API_KEY_LENGTH: Int = 512
    }
}

/**
 * Pure validation/normalization helpers shared by storage, UI and the session, kept free of
 * Android dependencies so they can be unit-tested on the JVM.
 */
object SettingsValidation {
    /**
     * Gemini Live prebuilt voice names (16 of the official Live prebuilt voices).
     *
     * The first eight are the classic Live voices required by the settings contract; the rest are
     * additional stable Live prebuilt voices. Kept at <= 20 entries for a compact picker.
     */
    val VOICES: List<String> =
        listOf(
            "Zephyr",
            "Puck",
            "Charon",
            "Kore",
            "Fenrir",
            "Aoede",
            "Leda",
            "Orus",
            "Callirrhoe",
            "Autonoe",
            "Enceladus",
            "Iapetus",
            "Umbriel",
            "Algieba",
            "Despina",
            "Erinome",
        )

    /**
     * Returns a safe, validated copy of [settings]:
     * - `model` must be exactly `gemini-4-live` (after trimming), otherwise falls back to it;
     * - `voiceName` must be one of [VOICES] (after trimming), otherwise falls back to `Zephyr`;
     * - `screenFps` is clamped to 0.5..1.0 (NaN falls back to the 1.0 default);
     * - `jpegQuality` is clamped to 40..85;
     * - `maxFrameLongSide` is clamped to 512..1280;
     * - `customInstructions` is truncated to 1500 characters;
     * - all remaining fields are preserved.
     *
     * Idempotent: `normalize(normalize(x)) == normalize(x)`.
     */
    fun normalize(settings: AppSettings): AppSettings {
        val model =
            settings.model.trim().let { if (it == AppSettings.DEFAULT_MODEL) it else AppSettings.DEFAULT_MODEL }
        val voice =
            settings.voiceName.trim().let { if (it in VOICES) it else AppSettings.DEFAULT_VOICE }
        val fps =
            if (settings.screenFps.isNaN()) {
                AppSettings.DEFAULT_SCREEN_FPS
            } else {
                settings.screenFps.coerceIn(AppSettings.MIN_SCREEN_FPS, AppSettings.MAX_SCREEN_FPS)
            }
        val quality = settings.jpegQuality.coerceIn(AppSettings.MIN_JPEG_QUALITY, AppSettings.MAX_JPEG_QUALITY)
        val longSide =
            settings.maxFrameLongSide.coerceIn(
                AppSettings.MIN_FRAME_LONG_SIDE,
                AppSettings.MAX_FRAME_LONG_SIDE,
            )
        val instructions = settings.customInstructions.take(AppSettings.MAX_CUSTOM_INSTRUCTIONS)

        return settings.copy(
            model = model,
            voiceName = voice,
            screenFps = fps,
            jpegQuality = quality,
            maxFrameLongSide = longSide,
            customInstructions = instructions,
        )
    }

    /**
     * Checks the shape of a Gemini API key: surrounding whitespace is tolerated, but the trimmed
     * key must be 20..512 characters, start with `AIza` or `AQ.`, and contain no whitespace or control
     * characters. Does not perform any network verification and never logs the key.
     */
    fun isValidApiKeyFormat(key: String): Boolean {
        val trimmed = key.trim { isKeyWhitespace(it) }
        if (trimmed.length !in AppSettings.MIN_API_KEY_LENGTH..AppSettings.MAX_API_KEY_LENGTH) return false
        if (AppSettings.API_KEY_PREFIXES.none { trimmed.startsWith(it) }) return false
        return trimmed.all { ch -> !isKeyWhitespace(ch) && !isKeyControl(ch) }
    }

    private fun isKeyWhitespace(ch: Char): Boolean =
        ch.isWhitespace() || Character.isSpaceChar(ch)

    private fun isKeyControl(ch: Char): Boolean =
        ch.code < 0x20 || ch.code == 0x7F || ch.code in 0x80..0x9F
}
