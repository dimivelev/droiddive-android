package dev.droiddive.android.runtime

import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.TaskState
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
    /** The worker's task, for the user's eyes only; never sent to the voice model. */
    val task: TaskState? = null,
    /** An action of the voice model that waits for the user's approval. */
    val directRequest: PendingRequest? = null,
    /** The voice connection dropped and is being made again. The session and its task go on. */
    val voiceLost: Boolean = false,
    /** Tasks go to the task model, and the voice model never gets the screen. */
    val taskModel: Boolean = false,
    /** Asks the app to step back, because a task that voice started cannot see behind it. */
    val leaveApp: Boolean = false,
    /** DroidDive's own page is in front and shows everything that the floating bar does. */
    val pageInFront: Boolean = false,
)

/**
 * Process-wide observable state shared by the Compose UI, the foreground service and the HUD.
 * Thread-safe: all mutations go through [update].
 */
object AgentRuntime {
    private val CONNECTED_PHASES = setOf(AgentPhase.LIVE, AgentPhase.THINKING, AgentPhase.SPEAKING)

    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    private var nextEntryId: Long = 1L
    private var openRole: TranscriptRole? = null

    @Synchronized
    fun setPhase(phase: AgentPhase) {
        // Late reports from the old connection must not make a lost voice look live.
        _state.update { if (it.voiceLost && phase in CONNECTED_PHASES) it else it.copy(phase = phase) }
    }

    @Synchronized
    fun setVoiceLost(lost: Boolean) {
        _state.update {
            // A connection that breaks while the session ends changes nothing.
            if (it.voiceLost == lost || (lost && it.phase !in CONNECTED_PHASES && it.phase != AgentPhase.CONNECTING)) {
                it
            } else {
                it.copy(
                    voiceLost = lost,
                    phase = if (lost) AgentPhase.CONNECTING else AgentPhase.LIVE,
                    activeTool = null,
                )
            }
        }
    }

    @Synchronized
    fun setLeaveApp(leave: Boolean) {
        _state.update { it.copy(leaveApp = leave) }
    }

    @Synchronized
    fun setTaskModel(inUse: Boolean) {
        _state.update { it.copy(taskModel = inUse) }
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
                pageInFront = _state.value.pageInFront,
            )
    }

    @Synchronized
    fun setPageInFront(inFront: Boolean) {
        _state.update { it.copy(pageInFront = inFront) }
    }

    @Synchronized
    fun endSession(error: String? = null) {
        openRole = null
        _state.update {
            it.copy(
                phase = if (error == null) AgentPhase.IDLE else AgentPhase.ERROR,
                lastError = error,
                screenSharing = false,
                voiceLost = false,
                leaveApp = false,
                activeTool = null,
                task = it.task?.takeIf { task -> task.phase.isTerminal },
                directRequest = null,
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
    fun setTask(task: TaskState?) {
        _state.update { it.copy(task = task) }
    }

    @Synchronized
    fun setDirectRequest(request: PendingRequest?) {
        _state.update { it.copy(directRequest = request) }
    }

    /** Adds a complete line from the app itself to the timeline. */
    @Synchronized
    fun addNote(text: String) {
        sealTranscript()
        appendTranscript(TranscriptRole.SYSTEM, text)
        sealTranscript()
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
