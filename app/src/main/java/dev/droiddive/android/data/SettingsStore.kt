package dev.droiddive.android.data

import android.content.Context
import android.content.SharedPreferences
import dev.droiddive.android.BuildConfig
import dev.droiddive.android.worker.model.KeyCipher
import dev.droiddive.android.worker.model.WorkerSettings
import dev.droiddive.android.worker.model.WorkerStorage

/**
 * Persists [AppSettings], the encrypted Gemini API key and the [worker] settings in private SharedPreferences.
 *
 * Decisions:
 * - Prefs file `droiddive_prefs` (`MODE_PRIVATE`), using `applicationContext` to avoid leaking an
 *   Activity/Service context.
 * - Settings use individual keys (robust defaults if a key is missing or has the wrong type);
 *   every value is passed through [SettingsValidation.normalize] on both save and load.
 * - The API key is only ever stored encrypted by [KeystoreCipher] under `api_key_enc` as a
 *   versioned `v1:<iv>:<ciphertext>` payload. No plaintext key is written, logged, or included in
 *   exception messages. Decryption failures (lost/invalidated Keystore key, tampering) yield
 *   `null`/`false` instead of crashing, so the UI can ask for the key again.
 * - Invalid keys are rejected by [saveApiKey] with `IllegalArgumentException` via `require`.
 * - A legacy plaintext `api_key` entry, if ever present, is deleted on construction.
 */
class SettingsStore(context: Context) {
    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The worker model's endpoint, keys and consent. Its keys never pass through [saveApiKey]. */
    val worker: WorkerSettings =
        WorkerSettings(
            storage =
                object : WorkerStorage {
                    override fun get(name: String): String? = readStringOrNull(name)

                    override fun put(name: String, value: String?) = prefs.edit().putString(name, value).apply()

                    override fun names(): Set<String> = prefs.all.keys.toSet()
                },
            cipher =
                object : KeyCipher {
                    override fun encrypt(plain: String): String? = KeystoreCipher.encrypt(plain)

                    override fun decrypt(payload: String): String? = KeystoreCipher.decrypt(payload)
                },
            allowLocalHttp = BuildConfig.DEBUG,
        )

    init {
        removeLegacyPlaintextKey()
    }

    /** Loads persisted settings, filling missing/invalid values with safe defaults. */
    @Synchronized
    fun load(): AppSettings {
        val raw =
            AppSettings(
                model = readString(KEY_MODEL, AppSettings.DEFAULT_MODEL),
                voiceName = readString(KEY_VOICE_NAME, AppSettings.DEFAULT_VOICE),
                thinkingLevel = readThinkingLevel(),
                screenFps = readFloat(KEY_SCREEN_FPS, AppSettings.DEFAULT_SCREEN_FPS),
                jpegQuality = readInt(KEY_JPEG_QUALITY, AppSettings.DEFAULT_JPEG_QUALITY),
                maxFrameLongSide = readInt(KEY_MAX_FRAME_LONG_SIDE, AppSettings.DEFAULT_FRAME_LONG_SIDE),
                proactiveVideo = readBoolean(KEY_PROACTIVE_VIDEO, false),
                strictSafety = readBoolean(KEY_STRICT_SAFETY, true),
                askFirst = AskFirst.entries.firstOrNull { it.name == readString(KEY_ASK_FIRST, "") } ?: AskFirst.IMPORTANT,
                customInstructions = readString(KEY_CUSTOM_INSTRUCTIONS, ""),
                hapticFeedback = readBoolean(KEY_HAPTIC_FEEDBACK, true),
            )
        return SettingsValidation.normalize(raw)
    }

    /** Normalizes and persists [settings]. Does not touch the stored API key. */
    @Synchronized
    fun save(settings: AppSettings) {
        val normalized = SettingsValidation.normalize(settings)
        prefs.edit()
            .putString(KEY_MODEL, normalized.model)
            .putString(KEY_VOICE_NAME, normalized.voiceName)
            .putString(KEY_THINKING_LEVEL, normalized.thinkingLevel.name)
            .putFloat(KEY_SCREEN_FPS, normalized.screenFps)
            .putInt(KEY_JPEG_QUALITY, normalized.jpegQuality)
            .putInt(KEY_MAX_FRAME_LONG_SIDE, normalized.maxFrameLongSide)
            .putBoolean(KEY_PROACTIVE_VIDEO, normalized.proactiveVideo)
            .putBoolean(KEY_STRICT_SAFETY, normalized.strictSafety)
            .putString(KEY_ASK_FIRST, normalized.askFirst.name)
            .putString(KEY_CUSTOM_INSTRUCTIONS, normalized.customInstructions)
            .putBoolean(KEY_HAPTIC_FEEDBACK, normalized.hapticFeedback)
            .apply()
    }

    /**
     * Returns the decrypted, trimmed API key, or `null` if none is stored / it cannot be
     * decrypted (missing, corrupted, or invalidated Keystore key). Never throws.
     */
    @Synchronized
    fun getApiKey(): String? {
        val encrypted = readStringOrNull(KEY_API_KEY_ENC)
        if (encrypted.isNullOrBlank()) return null
        val decrypted =
            (
                try {
                    KeystoreCipher.decrypt(encrypted)
                } catch (_: Throwable) {
                    null
                }
            ) ?: return null
        val trimmed = decrypted.trim()
        return trimmed.ifEmpty { null }
    }

    /**
     * Validates, encrypts, and stores [apiKey], replacing any previous key.
     *
     * @throws IllegalArgumentException if the trimmed key fails
     *   [SettingsValidation.isValidApiKeyFormat].
     * @throws IllegalStateException if Android Keystore fails to encrypt the key.
     */
    @Synchronized
    fun saveApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        require(SettingsValidation.isValidApiKeyFormat(trimmed)) { "Invalid API key format" }
        val encrypted =
            KeystoreCipher.encrypt(trimmed)
                ?: run {
                    // Do not leave a stale key behind if the new one could not be written.
                    prefs.edit().remove(KEY_API_KEY_ENC).apply()
                    throw IllegalStateException("Unable to encrypt API key")
                }
        prefs.edit().putString(KEY_API_KEY_ENC, encrypted).apply()
    }

    /** Removes the stored encrypted API key. */
    @Synchronized
    fun clearApiKey() {
        prefs.edit().remove(KEY_API_KEY_ENC).apply()
    }

    /** True only if a non-blank API key is stored and successfully decrypts. */
    @Synchronized
    fun hasApiKey(): Boolean {
        val stored = readStringOrNull(KEY_API_KEY_ENC) ?: return false
        // Decrypting can take long on some phones, and the screen asks for this on every press of Start.
        checkedKey?.let { (text, usable) -> if (text == stored) return usable }
        return (getApiKey() != null).also { checkedKey = stored to it }
    }

    /** The last stored key as it is kept, encrypted, and whether it could be decrypted. */
    private var checkedKey: Pair<String, Boolean>? = null

    /** True once the user has begun to set DroidDive up. */
    var setupStarted: Boolean
        get() = readBoolean(KEY_SETUP_STARTED, false)
        set(value) = prefs.edit().putBoolean(KEY_SETUP_STARTED, value).apply()

    /** True after the first conversation, or if everything was already there before the first run existed. */
    var firstRunDone: Boolean
        get() = readBoolean(KEY_FIRST_RUN_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_FIRST_RUN_DONE, value).apply()

    private fun removeLegacyPlaintextKey() {
        try {
            if (prefs.contains(LEGACY_API_KEY_KEY)) {
                prefs.edit().remove(LEGACY_API_KEY_KEY).apply()
            }
        } catch (_: Throwable) {
            // Never fail construction because of best-effort legacy cleanup.
        }
    }

    private fun readThinkingLevel(): ThinkingLevel {
        val name = readString(KEY_THINKING_LEVEL, ThinkingLevel.MINIMAL.name).trim()
        return ThinkingLevel.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: ThinkingLevel.MINIMAL
    }

    private fun readString(key: String, default: String): String =
        try {
            prefs.getString(key, default) ?: default
        } catch (_: ClassCastException) {
            default
        }

    private fun readStringOrNull(key: String): String? =
        try {
            prefs.getString(key, null)
        } catch (_: ClassCastException) {
            null
        }

    private fun readInt(key: String, default: Int): Int =
        try {
            prefs.getInt(key, default)
        } catch (_: ClassCastException) {
            default
        }

    private fun readFloat(key: String, default: Float): Float =
        try {
            prefs.getFloat(key, default)
        } catch (_: ClassCastException) {
            default
        }

    private fun readBoolean(key: String, default: Boolean): Boolean =
        try {
            prefs.getBoolean(key, default)
        } catch (_: ClassCastException) {
            default
        }

    companion object {
        const val PREFS_NAME: String = "droiddive_prefs"
        const val KEY_API_KEY_ENC: String = "api_key_enc"

        private const val LEGACY_API_KEY_KEY = "api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_VOICE_NAME = "voice_name"
        private const val KEY_THINKING_LEVEL = "thinking_level"
        private const val KEY_SCREEN_FPS = "screen_fps"
        private const val KEY_JPEG_QUALITY = "jpeg_quality"
        private const val KEY_MAX_FRAME_LONG_SIDE = "max_frame_long_side"
        private const val KEY_PROACTIVE_VIDEO = "proactive_video"
        private const val KEY_STRICT_SAFETY = "strict_safety"
        private const val KEY_ASK_FIRST = "ask_first"
        private const val KEY_CUSTOM_INSTRUCTIONS = "custom_instructions"
        private const val KEY_HAPTIC_FEEDBACK = "haptic_feedback"
        private const val KEY_SETUP_STARTED = "setup_started"
        private const val KEY_FIRST_RUN_DONE = "first_run_done"
    }
}
