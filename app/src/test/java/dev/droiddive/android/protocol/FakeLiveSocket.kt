package dev.droiddive.android.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.IOException

/** One connection played by the test. */
class FakeLiveSocket(val listener: LiveClient.Listener) : LiveSocket {
    override var isOpen = false
    override var isSetupComplete = false
    var setup: JsonObject? = null
    var handle: String? = null
    var closed = false
    val sent = mutableListOf<String>()

    override fun connect(setup: JsonObject, sessionResumptionHandle: String?): Boolean {
        this.setup = setup
        handle = sessionResumptionHandle
        isOpen = true
        return true
    }

    private fun record(what: String): Boolean = (isOpen && isSetupComplete).also { if (it) sent.add(what) }

    override fun sendAudio(pcm16: ByteArray) = record("audio")

    override fun sendVideoJpeg(jpeg: ByteArray) = record("video")

    override fun sendText(text: String) = record("text:$text")

    override fun sendContext(text: String, answer: Boolean) = record("context:$text:$answer")

    override fun sendAudioStreamEnd() = record("end")

    override fun sendToolResponses(functionResponses: JsonArray) = record("tools:$functionResponses")

    override fun close(code: Int, reason: String) {
        closed = true
        isOpen = false
    }

    fun ready() {
        isSetupComplete = true
        listener.onSetupComplete()
        listener.onEvent(ServerEvent.SetupComplete)
    }

    fun drop(code: Int? = null, reason: String = "") {
        isOpen = false
        if (code == null) listener.onFailure(IOException("reset")) else listener.onClosed(code, reason)
    }

    fun handle(value: String?) = listener.onEvent(ServerEvent.SessionResumptionUpdate(value, value != null))

    fun call(id: String) =
        listener.onEvent(ServerEvent.ToolCall(listOf(ToolCallItem(id, "open_app", JsonObject(emptyMap())))))
}
