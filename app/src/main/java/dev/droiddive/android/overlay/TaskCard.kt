package dev.droiddive.android.overlay

import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind

enum class CardAction { APPROVE, REJECT, DONE, OPEN_APP }

/** What a request looks like on the HUD. */
data class TaskCard(
    val requestId: String,
    val title: String,
    val prompt: String,
    /** Label and value pairs read from the screen by the app. */
    val facts: List<Pair<String, String>>,
    val actions: List<CardAction>,
) {
    companion object {
        /** ActionGate cuts texts at the same length and ends them with an ellipsis. */
        private const val MAX_FACT_CHARS = 500

        fun of(request: PendingRequest): TaskCard =
            TaskCard(
                requestId = request.id,
                title =
                    when (request.kind) {
                        RequestKind.CONFIRMATION -> "Allow this action?"
                        RequestKind.QUESTION -> "The task has a question"
                        RequestKind.DO_IT_YOURSELF -> "Please do this step yourself"
                    },
                prompt = request.prompt.trim(),
                facts =
                    listOf("App" to request.app, "Button or field" to request.target, "Text" to request.text)
                        .mapNotNull { (label, value) ->
                            value?.trim()?.takeIf { it.isNotEmpty() }?.let { label to shorten(it) }
                        },
                actions =
                    when (request.kind) {
                        RequestKind.CONFIRMATION -> listOf(CardAction.REJECT, CardAction.APPROVE)
                        RequestKind.QUESTION -> listOf(CardAction.OPEN_APP)
                        RequestKind.DO_IT_YOURSELF -> listOf(CardAction.DONE)
                    },
            )

        /** Says that something is hidden, so nobody approves a long text believing they saw all of it. */
        private fun shorten(text: String): String =
            if (text.length < MAX_FACT_CHARS || (text.length == MAX_FACT_CHARS && !text.endsWith("…"))) {
                text
            } else {
                "${text.take(MAX_FACT_CHARS).trimEnd('…', ' ')}… (only the start is shown)"
            }
    }
}

/** Decides whether a press on the HUD can come from the user. */
class CardPressGuard(private val nowMs: () -> Long) {
    private var requestId: String? = null
    private var shownAtMs = 0L

    fun onShown(id: String?) {
        if (id == requestId) return
        requestId = id
        shownAtMs = nowMs()
    }

    /** A press meant for whatever was there before the card appeared does not count. */
    fun accepts(id: String): Boolean = id == requestId && nowMs() - shownAtMs >= ARM_DELAY_MS

    companion object {
        const val ARM_DELAY_MS = 700L

        /**
         * MotionEvent.FLAG_IS_ACCESSIBILITY_EVENT, a hidden constant: Android sets it on touches made
         * by an accessibility service, such as this app's own gestures, on Android 12 and later. On
         * Android 8 to 11 this check does nothing; there the arm delay and the checks before each
         * gesture (ActionGate, dispatchStroke) are the protection.
         */
        private const val FLAG_IS_ACCESSIBILITY_EVENT = 0x800

        fun isInjected(motionEventFlags: Int): Boolean = motionEventFlags and FLAG_IS_ACCESSIBILITY_EVENT != 0
    }
}
