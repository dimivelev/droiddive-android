package dev.droiddive.android.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AgentPhase {
    IDLE,
    CONNECTING,
    LIVE,
    THINKING,
    SPEAKING,
    ERROR,
}

enum class TranscriptRole {
    USER,
    AGENT,
    SYSTEM,
    TOOL,
}

data class TranscriptEntry(
    val id: Long,
    val role: TranscriptRole,
    val text: String,
    val timestampMs: Long,
)

data class AgentUiState(
    val phase: AgentPhase = AgentPhase.IDLE,
    val micMuted: Boolean = false,
    val screenSharing: Boolean = false,
    val captions: String = "",
    val transcripts: List<TranscriptEntry> = emptyList(),
    val activeTool: String? = null,
    val lastError: String? = null,
    val framesSent: Int = 0,
    val sessionStartedAtMs: Long? = null,
)

/**
 * Process-wide observable state shared by the Compose UI, the foreground service and the HUD.
 * Thread-safe: all mutations go through [update].
 */
object AgentRuntime {
    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    private var nextEntryId: Long = 1L
    private var openRole: TranscriptRole? = null

    @Synchronized
    fun setPhase(phase: AgentPhase) {
        _state.update { it.copy(phase = phase) }
    }

    @Synchronized
    fun beginSession() {
        nextEntryId = 1L
        openRole = null
        _state.value =
            AgentUiState(
                phase = AgentPhase.CONNECTING,
                screenSharing = true,
                sessionStartedAtMs = System.currentTimeMillis(),
            )
    }

    @Synchronized
    fun endSession(error: String? = null) {
        openRole = null
        _state.update {
            it.copy(
                phase = if (error == null) AgentPhase.IDLE else AgentPhase.ERROR,
                lastError = error,
                screenSharing = false,
                activeTool = null,
                captions = if (error == null) "" else it.captions,
            )
        }
    }

    @Synchronized
    fun setMicMuted(muted: Boolean) {
        _state.update { it.copy(micMuted = muted) }
    }

    @Synchronized
    fun setActiveTool(name: String?) {
        _state.update { it.copy(activeTool = name) }
    }

    @Synchronized
    fun setError(message: String?) {
        _state.update {
            if (message == null) it.copy(lastError = null) else it.copy(lastError = message, phase = AgentPhase.ERROR)
        }
    }

    @Synchronized
    fun incrementFrameCount() {
        _state.update { it.copy(framesSent = it.framesSent + 1) }
    }

    /**
     * Appends a streaming transcript fragment. Consecutive fragments with the same role are merged
     * into one timeline entry until [sealTranscript] is called (e.g. at turn completion).
     */
    @Synchronized
    fun appendTranscript(role: TranscriptRole, fragment: String) {
        if (fragment.isEmpty()) return
        val now = System.currentTimeMillis()
        val current = _state.value
        val last = current.transcripts.lastOrNull()
        if (last != null && openRole == role && last.role == role) {
            val merged = last.copy(text = last.text + fragment, timestampMs = now)
            val updated = current.transcripts.dropLast(1) + merged
            _state.value =
                current.copy(
                    transcripts = updated,
                    captions = if (role == TranscriptRole.AGENT) merged.text else current.captions,
                )
        } else {
            val entry = TranscriptEntry(nextEntryId++, role, fragment, now)
            openRole = role
            _state.value =
                current.copy(
                    transcripts = current.transcripts + entry,
                    captions = if (role == TranscriptRole.AGENT) entry.text else current.captions,
                )
        }
    }

    /** Forces the next [appendTranscript] to start a new timeline entry. */
    @Synchronized
    fun sealTranscript() {
        openRole = null
    }

    /** Clears the error banner without disturbing the rest of the state. */
    @Synchronized
    fun dismissError() {
        _state.update { it.copy(lastError = null, phase = if (it.phase == AgentPhase.ERROR) AgentPhase.IDLE else it.phase) }
    }

    @Synchronized
    internal fun resetForTest() {
        nextEntryId = 1L
        openRole = null
        _state.value = AgentUiState()
    }
}
