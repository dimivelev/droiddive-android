package dev.droiddive.android.overlay

import dev.droiddive.android.task.PendingRequest
import dev.droiddive.android.task.RequestKind
import dev.droiddive.android.task.RequestedAction

enum class CardAction { APPROVE, REJECT, DONE, OPEN_APP }

/**
 * What a request looks like on the floating bar and in the notification. The words are the app's own, except the
 * [title] of a question.
 */
data class TaskCard(
    val requestId: String,
    /** Says who wrote [title] when it is not the app, or null. */
    val source: String?,
    val title: String,
    /** Label and value pairs read from the screen or from the action itself. */
    val facts: List<Pair<String, String>>,
    /** What will happen, or what to do. */
    val explanation: String,
    /** What happens without an answer. */
    val silence: String,
    val actions: List<CardAction>,
    /** The button for yes. It names what the app will do if that is known and short. */
    val yes: String,
) {
    fun label(action: CardAction): String =
        when (action) {
            CardAction.APPROVE -> yes
            CardAction.REJECT -> "No, don’t"
            CardAction.DONE -> "I did it"
            CardAction.OPEN_APP -> "Type the answer"
        }

    companion object {
        /** ActionGate cuts texts at the same length and ends them with an ellipsis. */
        private const val MAX_FACT_CHARS = 500

        /** A longer name does not fit into a button. It is still in the facts. */
        private const val MAX_NAME_CHARS = 24
        private const val COPIED = "App, button and text are copied from your screen."
        private const val DO_IT = "Yes, do it"
        private val FIELD_ACTIONS = setOf(RequestedAction.TYPE, RequestedAction.TYPE_AND_ENTER, RequestedAction.PRESS_ENTER)
        private val WITHOUT_TARGET =
            setOf(RequestedAction.SCROLL, RequestedAction.PRESS_BACK, RequestedAction.PRESS_HOME, RequestedAction.PRESS_KEY)

        fun of(request: PendingRequest): TaskCard =
            when (request.kind) {
                RequestKind.CONFIRMATION -> approval(request)
                RequestKind.QUESTION ->
                    TaskCard(
                        requestId = request.id,
                        source = "The AI asks:",
                        title = request.prompt.trim(),
                        facts = facts(request),
                        explanation = "Type the answer in DroidDive.",
                        silence = "Then the task stops.",
                        actions = listOf(CardAction.OPEN_APP),
                        yes = DO_IT,
                    )
                RequestKind.DO_IT_YOURSELF ->
                    TaskCard(
                        requestId = request.id,
                        source = null,
                        title = "This step is yours.",
                        facts = facts(request),
                        explanation = request.prompt.trim(),
                        silence = "Then the task stops.",
                        actions = listOf(CardAction.DONE),
                        yes = DO_IT,
                    )
            }

        private fun approval(request: PendingRequest): TaskCard {
            val name = shortName(request.target)
            val app = shortName(request.app)
            val copied = request.action in setOf(RequestedAction.TAP, RequestedAction.LONG_PRESS) &&
                listOf(request.app, request.target, request.text).none { it.isNullOrBlank() } &&
                request.target != PendingRequest.NO_LABEL
            return TaskCard(
                requestId = request.id,
                source = null,
                title = question(request.action, name, app),
                facts = facts(request),
                explanation = listOf(request.prompt.trim(), if (copied) COPIED else "").filter { it.isNotEmpty() }.joinToString(" "),
                silence = "No answer means no.",
                actions = listOf(CardAction.REJECT, CardAction.APPROVE),
                yes = yes(request.action, name),
            )
        }

        private fun question(action: RequestedAction?, name: String?, app: String?): String {
            val where = if (app == null) "" else " in $app"
            return when (action) {
                RequestedAction.TAP -> "Tap ${name ?: "this"}$where?"
                RequestedAction.LONG_PRESS -> "Press and hold ${name ?: "this"}$where?"
                RequestedAction.SWIPE -> "Swipe on ${name ?: "this"}$where?"
                RequestedAction.TYPE -> "Type this$where?"
                RequestedAction.TYPE_AND_ENTER -> "Type this$where and press Enter?"
                RequestedAction.PRESS_ENTER -> "Press Enter$where?"
                RequestedAction.PRESS_BACK -> "Press Back$where?"
                RequestedAction.PRESS_HOME -> "Press Home?"
                RequestedAction.PRESS_KEY -> "Press a system key?"
                RequestedAction.SCROLL -> "Scroll$where?"
                RequestedAction.OPEN_APP -> "Open this app?"
                RequestedAction.OPEN_LINK -> "Open this address?"
                null -> "Do this step$where?"
            }
        }

        /** [name] is null when the screen gives none or when it is too long for a button. */
        private fun yes(action: RequestedAction?, name: String?): String =
            when (action) {
                RequestedAction.OPEN_LINK -> "Yes, open it"
                RequestedAction.TAP -> name?.let { "Yes, tap $it" }
                RequestedAction.LONG_PRESS -> name?.let { "Yes, hold $it" }
                RequestedAction.SWIPE -> name?.let { "Yes, swipe $it" }
                RequestedAction.TYPE -> name?.let { "Yes, type it" }
                RequestedAction.TYPE_AND_ENTER -> name?.let { "Yes, type and press Enter" }
                RequestedAction.PRESS_ENTER -> name?.let { "Yes, press Enter" }
                else -> null
            } ?: DO_IT

        private fun facts(request: PendingRequest): List<Pair<String, String>> {
            val target =
                when (request.action) {
                    in WITHOUT_TARGET -> null
                    RequestedAction.OPEN_LINK -> "Address"
                    // The only name that is not from the screen.
                    RequestedAction.OPEN_APP -> "The AI’s name for it"
                    RequestedAction.TAP, RequestedAction.LONG_PRESS -> "Button"
                    in FIELD_ACTIONS -> "Field"
                    else -> "Button or field"
                }
            return listOfNotNull(
                fact("App", request.app),
                target?.let { fact(it, if (request.target == PendingRequest.NO_LABEL) "It has no name" else request.target) },
                fact("Text", request.text),
            )
        }

        private fun fact(label: String, value: String?): Pair<String, String>? =
            value?.trim()?.takeIf { it.isNotEmpty() }?.let { label to shorten(it) }

        /** A name from the screen that can stand inside a sentence of the app. */
        private fun shortName(value: String?): String? =
            value?.trim()?.takeIf { name ->
                name.isNotEmpty() && name.length <= MAX_NAME_CHARS && name != PendingRequest.NO_LABEL &&
                    // Invisible characters could reverse the order of the words around the name.
                    name.none { it.isISOControl() || it.category == CharCategory.FORMAT }
            }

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

    /** The user can see it only from now on, for the first time or again. It can only make a press wait longer. */
    fun onVisible() {
        shownAtMs = nowMs()
    }

    /** A press meant for whatever was there before the card appeared does not count. */
    fun accepts(id: String): Boolean = id == requestId && nowMs() - shownAtMs >= ARM_DELAY_MS

    companion object {
        const val ARM_DELAY_MS = 700L

        /**
         * MotionEvent.FLAG_IS_ACCESSIBILITY_EVENT, a hidden constant, on Android 12 and later. While a service that
         * can make gestures is on, such as this app's own, Android sets it on every touch, also on those of a real
         * finger (MotionEventInjector.onMotionEvent). A finger keeps the number of its touchscreen; a gesture made by
         * a service has the number of the virtual keyboard, -1. So only both together mean "not a person". On
         * Android 8 to 11 this check does nothing; there the arm delay and the checks before each
         * gesture (ActionGate, dispatchStroke) are the protection.
         */
        private const val FLAG_IS_ACCESSIBILITY_EVENT = 0x800

        fun isInjected(motionEventFlags: Int, deviceId: Int): Boolean =
            motionEventFlags and FLAG_IS_ACCESSIBILITY_EVENT != 0 && deviceId <= 0
    }
}
