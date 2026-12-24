package dev.droiddive.android.agent

import dev.droiddive.android.control.ScreenController
import dev.droiddive.android.control.ToolResult
import dev.droiddive.android.protocol.ToolCallItem
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Validates model tool-call arguments and dispatches them to [ScreenController].
 *
 * Never logs argument or text values, never throws except to propagate coroutine cancellation, and
 * always returns a ready Gemini FunctionResponse envelope:
 * `{ "id"?: ..., "name": ..., "response": { "ok": ..., "message": ..., ...data } }`.
 */
class AgentToolExecutor(private val screen: ScreenController) {
    suspend fun execute(call: ToolCallItem): JsonObject {
        val result: ToolResult =
            try {
                executeTool(call.name, call.args)
            } catch (e: CancellationException) {
                throw e
            } catch (e: InvalidToolArgumentsException) {
                ToolResult.failure(
                    e.message ?: "Invalid arguments for tool '${call.name}'.",
                    errorData("INVALID_ARGS"),
                )
            } catch (e: Exception) {
                ToolResult.failure(
                    "Tool '${call.name}' failed: ${e.message ?: e.javaClass.simpleName}",
                    errorData("INTERNAL_ERROR"),
                )
            }
        val callId = call.id
        return buildJsonObject {
            if (callId != null) put("id", callId)
            put("name", call.name)
            put("response", result.toResponseJson())
        }
    }

    private suspend fun executeTool(name: String, args: JsonObject): ToolResult =
        when (name) {
            "tap" -> {
                val x = args.requiredInt("x")
                val y = args.requiredInt("y")
                screen.tap(x, y)
            }

            "long_press" -> {
                val x = args.requiredInt("x")
                val y = args.requiredInt("y")
                val durationMs = args.optionalLong("duration_ms") ?: DEFAULT_LONG_PRESS_MS
                screen.longPress(x, y, durationMs)
            }

            "swipe" -> {
                val x1 = args.requiredInt("x1")
                val y1 = args.requiredInt("y1")
                val x2 = args.requiredInt("x2")
                val y2 = args.requiredInt("y2")
                val durationMs = args.optionalLong("duration_ms") ?: DEFAULT_SWIPE_MS
                screen.swipe(x1, y1, x2, y2, durationMs)
            }

            "scroll" -> {
                val direction = args.requiredString("direction").trim().uppercase()
                if (direction !in SCROLL_DIRECTIONS) {
                    throw InvalidToolArgumentsException(
                        "Argument 'direction' must be one of UP, DOWN, LEFT, RIGHT.",
                    )
                }
                val distance = args.optionalInt("distance") ?: DEFAULT_SCROLL_DISTANCE
                screen.scroll(direction, distance)
            }

            "type_text" -> {
                val text = args.requiredText("text")
                val submit = args.optionalBoolean("submit") ?: false
                val clearExisting = args.optionalBoolean("clear_existing") ?: false
                screen.typeText(text, submit, clearExisting)
            }

            "press_key" -> {
                val key = args.requiredString("key").trim().lowercase()
                if (key !in PRESS_KEYS) {
                    throw InvalidToolArgumentsException(
                        "Argument 'key' must be one of ${PRESS_KEYS.joinToString(", ")}.",
                    )
                }
                screen.pressKey(key)
            }

            "open_app" -> {
                val query = args.requiredText("query")
                screen.openApp(query)
            }

            "open_url" -> {
                val url = args.requiredText("url")
                screen.openUrl(url)
            }

            "wait" -> {
                val ms = args.requiredLong("ms")
                screen.waitMillis(ms)
            }

            "get_ui_tree" -> {
                val maxElements = args.optionalInt("max_elements") ?: DEFAULT_MAX_ELEMENTS
                val interactiveOnly = args.optionalBoolean("interactive_only") ?: true
                screen.getUiTree(maxElements, interactiveOnly)
            }

            "tap_text" -> {
                val text = args.requiredText("text")
                val exact = args.optionalBoolean("exact") ?: false
                val index = args.optionalInt("index") ?: 0
                screen.tapText(text, exact, index)
            }

            "tap_element" -> {
                val observationId = args.requiredText("observation_id")
                val elementId = args.requiredText("element_id")
                screen.tapElement(observationId, elementId, args.optionalBoolean("long_press") ?: false)
            }

            "draw_annotation" -> executeDrawAnnotation(args)

            "clear_annotations" -> screen.clearAnnotations()

            else -> ToolResult.failure("Unknown tool '${name}'.", errorData("UNKNOWN_TOOL"))
        }

    private suspend fun executeDrawAnnotation(args: JsonObject): ToolResult {
        val kind = args.requiredString("kind").trim().uppercase()
        if (kind !in ANNOTATION_KINDS) {
            throw InvalidToolArgumentsException("Argument 'kind' must be one of BOX, CIRCLE, ARROW, TEXT.")
        }
        val x = args.requiredInt("x")
        val y = args.requiredInt("y")
        val x2 = args.optionalInt("x2")
        val y2 = args.optionalInt("y2")
        val w = args.optionalInt("w")
        val h = args.optionalInt("h")
        val label = args.optionalString("label")?.trim()?.takeIf { it.isNotEmpty() }

        return when (kind) {
            "BOX" -> screen.drawAnnotation(kind, x, y, null, null, w ?: DEFAULT_BOX_W, h ?: DEFAULT_BOX_H, label)
            "CIRCLE" -> screen.drawAnnotation(kind, x, y, null, null, w ?: DEFAULT_CIRCLE_D, h, label)
            "ARROW" ->
                screen.drawAnnotation(
                    kind,
                    x,
                    y,
                    x2 ?: (x + DEFAULT_ARROW_DELTA).coerceAtMost(MAX_COORD),
                    y2 ?: (y + DEFAULT_ARROW_DELTA).coerceAtMost(MAX_COORD),
                    w,
                    h,
                    label,
                )

            else -> {
                if (label == null) {
                    throw InvalidToolArgumentsException("Argument 'label' is required for TEXT annotations.")
                }
                screen.drawAnnotation(kind, x, y, null, null, w, h, label)
            }
        }
    }

    private fun errorData(code: String): JsonObject =
        buildJsonObject { put("error_code", code) }

    private class InvalidToolArgumentsException(message: String) : Exception(message)

    private fun JsonObject.present(name: String): JsonElement? =
        this[name]?.takeUnless { it is JsonNull }

    private fun JsonObject.requiredElement(name: String): JsonElement =
        present(name) ?: throw InvalidToolArgumentsException("Missing required argument '$name'.")

    private fun JsonObject.requiredInt(name: String): Int = requiredElement(name).asInt(name)

    private fun JsonObject.requiredLong(name: String): Long = requiredElement(name).asLong(name)

    private fun JsonObject.requiredString(name: String): String = requiredElement(name).asString(name)

    private fun JsonObject.requiredText(name: String): String {
        val value = requiredString(name)
        if (value.isBlank()) {
            throw InvalidToolArgumentsException("Argument '$name' must not be blank.")
        }
        return value
    }

    private fun JsonObject.optionalInt(name: String): Int? = present(name)?.asInt(name)

    private fun JsonObject.optionalLong(name: String): Long? = present(name)?.asLong(name)

    private fun JsonObject.optionalString(name: String): String? = present(name)?.asString(name)

    private fun JsonObject.optionalBoolean(name: String): Boolean? = present(name)?.asBoolean(name)

    private fun JsonElement.asInt(name: String): Int {
        if (this !is JsonPrimitive || this.isString) {
            throw InvalidToolArgumentsException("Argument '$name' must be an integer.")
        }
        return content.toIntOrNull()
            ?: throw InvalidToolArgumentsException("Argument '$name' must be an integer.")
    }

    private fun JsonElement.asLong(name: String): Long {
        if (this !is JsonPrimitive || this.isString) {
            throw InvalidToolArgumentsException("Argument '$name' must be an integer.")
        }
        return content.toLongOrNull()
            ?: throw InvalidToolArgumentsException("Argument '$name' must be an integer.")
    }

    private fun JsonElement.asString(name: String): String {
        if (this !is JsonPrimitive || !this.isString) {
            throw InvalidToolArgumentsException("Argument '$name' must be a string.")
        }
        return content
    }

    private fun JsonElement.asBoolean(name: String): Boolean {
        if (this !is JsonPrimitive || this.isString) {
            throw InvalidToolArgumentsException("Argument '$name' must be a boolean.")
        }
        return when (content) {
            "true" -> true
            "false" -> false
            else -> throw InvalidToolArgumentsException("Argument '$name' must be a boolean.")
        }
    }

    private companion object {
        const val DEFAULT_LONG_PRESS_MS = 700L
        const val DEFAULT_SWIPE_MS = 350L
        const val DEFAULT_SCROLL_DISTANCE = 500
        const val DEFAULT_MAX_ELEMENTS = 40
        const val DEFAULT_BOX_W = 200
        const val DEFAULT_BOX_H = 120
        const val DEFAULT_CIRCLE_D = 200
        const val DEFAULT_ARROW_DELTA = 150
        const val MAX_COORD = 1000

        val SCROLL_DIRECTIONS = setOf("UP", "DOWN", "LEFT", "RIGHT")
        val PRESS_KEYS = listOf("back", "home", "recents", "notifications", "quick_settings", "enter")
        val ANNOTATION_KINDS = setOf("BOX", "CIRCLE", "ARROW", "TEXT")
    }
}
