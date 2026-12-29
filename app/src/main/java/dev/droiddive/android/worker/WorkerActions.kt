package dev.droiddive.android.worker

import dev.droiddive.android.control.PhoneAction
import dev.droiddive.android.task.TaskMode
import dev.droiddive.android.worker.model.ModelToolCall
import dev.droiddive.android.worker.model.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/** What the worker model decided, after its arguments were checked. */
sealed interface WorkerAction {
    data class Phone(val action: PhoneAction, val needsConfirmation: Boolean) : WorkerAction

    /** Reads a list to its end. [at] is the centre of the element that was named. */
    data class ReadAll(val at: Pair<Int, Int>?) : WorkerAction

    data class Wait(val ms: Long) : WorkerAction

    data class AskUser(val question: String) : WorkerAction

    /** [evidence] is text the model claims to see on the last screen. */
    data class Finish(val done: Boolean, val summary: String, val evidence: String) : WorkerAction
}

class InvalidActionException(message: String) : Exception(message)

/** The tools offered to the worker model, and the check of what it sends back. */
object WorkerActions {
    val specs: List<ToolSpec> = listOf(
        acting("tap", "Tap a control. Give element, or x and y only if no listed control fits.", place()),
        acting("long_press", "Press and hold a control. Give element, or x and y.", place()),
        acting(
            "swipe",
            "Move a finger from x1,y1 to x2,y2. Use scroll for lists and pages.",
            mapOf("x1" to coordinate(), "y1" to coordinate(), "x2" to coordinate(), "y2" to coordinate()),
            listOf("x1", "y1", "x2", "y2"),
        ),
        acting(
            "scroll",
            "Show more content. down shows what is further down, up what is further up.",
            mapOf(
                "direction" to choice("down", "up", "left", "right"),
                "element" to string("Id of the list to scroll. Leave out to scroll the middle of the screen."),
            ),
            listOf("direction"),
        ),
        spec(
            "read_all",
            "Read a long list or page, such as comments, from here down to its end in one step. It scrolls by itself and gives you all texts.",
            mapOf(
                "element" to string("Id of the list, or of a text in it. Leave out to read the list in the middle of the screen."),
                "note" to note(),
            ),
            emptyList(),
        ),
        acting(
            "type",
            "Type text into a text field. Never type passwords, PINs, codes or card numbers.",
            mapOf(
                "element" to string("Id of the text field. Leave out only if the field already has the focus."),
                "text" to string("Text to type."),
                "mode" to choice("replace", "append"),
                "submit" to flag("Press Enter after typing. Default false."),
            ),
            listOf("text", "mode"),
        ),
        acting(
            "press_key",
            "Press a system key.",
            mapOf("key" to choice("back", "home", "recents", "notifications", "quick_settings", "enter")),
            listOf("key"),
        ),
        acting("open_app", "Open an installed app by its name.", mapOf("name" to string("App name.")), listOf("name")),
        acting("open_url", "Open a web address.", mapOf("url" to string("Full http or https address.")), listOf("url")),
        spec(
            "wait",
            "Wait while the screen is still loading.",
            mapOf("ms" to number("Milliseconds, 100 to 5000.", 100, 5000), "note" to note()),
            listOf("ms"),
        ),
        spec(
            "ask_user",
            "Ask the user one short question when the goal is unclear, several things fit it, or you are stuck. Never ask for a password, PIN or code.",
            mapOf("question" to string("The question."), "note" to note()),
            listOf("question"),
        ),
        spec(
            "finish",
            "End the task. Use done only when a screen proved it, otherwise failed.",
            mapOf(
                "status" to choice("done", "failed"),
                "summary" to string("One short sentence for the user. If the user wanted to know something, the full answer, up to 200 words."),
                "evidence" to string("Text copied exactly from the latest screen that proves the result. Empty if the proof was on an earlier screen."),
            ),
            listOf("status", "summary", "evidence"),
        ),
    )

    private val lookSpecs = specs.filter { it.name in setOf("wait", "ask_user", "finish") }

    fun specs(mode: TaskMode): List<ToolSpec> = if (mode == TaskMode.LOOK) lookSpecs else specs

    /** Throws [InvalidActionException] with a message for the model. [controls] is the latest list. */
    fun parse(call: ModelToolCall, observationId: String?, controls: Controls, mode: TaskMode = TaskMode.ACT): WorkerAction {
        if (mode == TaskMode.LOOK && lookSpecs.none { it.name == call.name }) {
            throw InvalidActionException("This task may only look at the screen. Use wait, ask_user or finish.")
        }
        val args = Arguments(call.arguments)
        fun element(id: String): PhoneAction.TapElement {
            if (observationId == null || controls[id] == null) throw InvalidActionException("There is no element \"$id\" on the latest screen.")
            return PhoneAction.TapElement(observationId, id)
        }

        val action: PhoneAction = when (call.name) {
            "tap", "long_press" -> {
                val long = call.name == "long_press"
                val id = args.text("element")
                when {
                    id != null -> element(id).copy(longPress = long)
                    long -> PhoneAction.LongPress(args.coordinate("x"), args.coordinate("y"))
                    else -> PhoneAction.Tap(args.coordinate("x"), args.coordinate("y"))
                }
            }
            "swipe" -> PhoneAction.Swipe(args.coordinate("x1"), args.coordinate("y1"), args.coordinate("x2"), args.coordinate("y2"))
            "scroll" -> {
                val area = args.text("element")?.let { id ->
                    element(id)
                    controls[id]?.center
                }
                // The controller names the way the finger moves, which is the opposite.
                val finger = when (args.requiredText("direction").lowercase()) {
                    "down" -> "up"
                    "up" -> "down"
                    "right" -> "left"
                    "left" -> "right"
                    else -> throw InvalidActionException("direction must be down, up, left or right.")
                }
                PhoneAction.Scroll(finger, x = area?.first, y = area?.second)
            }
            "type" -> {
                val replace = when (args.requiredText("mode").lowercase()) {
                    "replace" -> true
                    "append" -> false
                    else -> throw InvalidActionException("mode must be replace or append.")
                }
                PhoneAction.Type(args.requiredText("text"), args.flag("submit"), replace, args.text("element")?.let(::element))
            }
            "press_key" -> {
                val key = args.requiredText("key").lowercase()
                if (key !in KEYS) throw InvalidActionException("key must be one of ${KEYS.joinToString()}.")
                PhoneAction.PressKey(key)
            }
            "open_app" -> PhoneAction.OpenApp(args.requiredText("name"))
            "open_url" -> PhoneAction.OpenUrl(args.requiredText("url"))
            "read_all" -> return WorkerAction.ReadAll(
                args.text("element")?.let { id ->
                    element(id)
                    controls[id]?.center
                },
            )
            "wait" -> return WorkerAction.Wait(args.number("ms").toLong().coerceIn(100L, 5_000L))
            "ask_user" -> return WorkerAction.AskUser(args.requiredText("question"))
            "finish" -> {
                val done = when (args.requiredText("status").lowercase()) {
                    "done" -> true
                    "failed" -> false
                    else -> throw InvalidActionException("status must be done or failed.")
                }
                return WorkerAction.Finish(done, args.requiredText("summary"), args.text("evidence").orEmpty())
            }
            else -> throw InvalidActionException("There is no tool \"${call.name.take(40)}\".")
        }
        return WorkerAction.Phone(action, args.flag("needs_confirmation"))
    }

    /** What the model wants to remember from this step, or null. */
    fun note(call: ModelToolCall): String? = Arguments(call.arguments).text("note")

    private val KEYS = listOf("back", "home", "recents", "notifications", "quick_settings", "enter")

    private class Arguments(private val json: JsonObject) {
        private fun value(name: String): JsonPrimitive? = (json[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }

        fun text(name: String): String? = value(name)?.content?.takeIf { it.isNotBlank() }

        fun requiredText(name: String): String = text(name) ?: throw InvalidActionException("$name is missing.")

        fun number(name: String): Int =
            value(name)?.doubleOrNull?.takeIf { it.isFinite() }?.roundToInt() ?: throw InvalidActionException("$name must be a number.")

        fun coordinate(name: String): Int = number(name).also {
            if (it !in 0..1000) throw InvalidActionException("$name must be between 0 and 1000.")
        }

        fun flag(name: String): Boolean = value(name)?.booleanOrNull ?: false
    }

    // ---- Schemas -------------------------------------------------------------------------------

    private fun acting(name: String, description: String, fields: Map<String, JsonObject>, required: List<String> = emptyList()) =
        spec(
            name,
            description,
            fields + mapOf(
                "expect" to string("What should be visible afterwards, in a few words."),
                "note" to note(),
                "needs_confirmation" to
                    flag("Set true if this sends, publishes, buys, calls, deletes, installs, accepts terms or changes an account."),
            ),
            required,
        )

    private fun spec(name: String, description: String, fields: Map<String, JsonObject>, required: List<String>) = ToolSpec(
        name,
        description,
        buildJsonObject {
            put("type", "object")
            put("properties", JsonObject(fields))
            put("required", JsonArray(required.map(::JsonPrimitive)))
        },
    )

    private fun note() = string(
        "What you learned from this screen and need later, such as a number, a price, or that a part of the goal is proved done. " +
            "You will not see this screen again.",
    )

    private fun place() = mapOf(
        "element" to string("Id from the latest list, such as e5."),
        "x" to coordinate(),
        "y" to coordinate(),
    )

    private fun coordinate() = number("0 is left or top, 1000 is right or bottom.", 0, 1000)

    private fun string(description: String) = buildJsonObject {
        put("type", "string")
        put("description", description)
    }

    private fun flag(description: String) = buildJsonObject {
        put("type", "boolean")
        put("description", description)
    }

    private fun number(description: String, min: Int, max: Int) = buildJsonObject {
        put("type", "integer")
        put("description", description)
        put("minimum", min)
        put("maximum", max)
    }

    private fun choice(vararg values: String) = buildJsonObject {
        put("type", "string")
        put("enum", JsonArray(values.map(::JsonPrimitive)))
    }
}
