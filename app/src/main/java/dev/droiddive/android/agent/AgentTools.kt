package dev.droiddive.android.agent

import dev.droiddive.android.data.ThinkingLevel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Gemini 4 Live function declarations for every phone-control and annotation tool.
 *
 * All coordinates are normalized integers in 0..1000 (x left->right, y top->bottom).
 * Tool behavior is synchronous (`BLOCKING`) for MINIMAL thinking (the default fast mode) and
 * asynchronous (`NON_BLOCKING`) for LOW/MEDIUM/HIGH thinking, as required by gemini-4-live.
 */
object AgentToolCatalog {
    private val TOOL_NAMES: Set<String> =
        linkedSetOf(
            "tap",
            "long_press",
            "swipe",
            "scroll",
            "type_text",
            "press_key",
            "open_app",
            "open_url",
            "wait",
            "get_ui_tree",
            "tap_text",
            "tap_element",
            "draw_annotation",
            "clear_annotations",
        )

    private val TASK_TOOL_NAMES: Set<String> =
        linkedSetOf(
            "start_task",
            "update_task",
            "respond_confirmation",
            "get_task_status",
            "stop_task",
            "open_app",
            "press_key",
        )

    fun names(): Set<String> = TOOL_NAMES

    /** The tools when a separate task model controls the phone. */
    fun taskNames(): Set<String> = TASK_TOOL_NAMES

    fun declarations(thinkingLevel: ThinkingLevel): JsonArray {
        val behavior = if (thinkingLevel == ThinkingLevel.MINIMAL) "BLOCKING" else "NON_BLOCKING"
        return buildJsonArray {
            add(
                declaration(
                    name = "tap",
                    description =
                        "Tap once at normalized coordinates (0-1000) on the screen. Use only when no listed " +
                            "control fits: prefer tap_element with an id from get_ui_tree, or tap_text for a " +
                            "visible label. Otherwise pass the exact center of the target. Automatically snaps to the nearest accessible control within about 28dp " +
                            "and reports the actual hit target and coordinates (snapped, actual_x, actual_y, " +
                            "target); trust those. Raw image-coordinate estimates are a last resort. Verify the " +
                            "resulting screen before assuming it worked.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put(
                                "x",
                                intProperty(
                                    "Normalized horizontal coordinate: 0 is the left edge, 1000 is the right edge.",
                                    0,
                                    1000,
                                ),
                            )
                            put(
                                "y",
                                intProperty(
                                    "Normalized vertical coordinate: 0 is the top edge, 1000 is the bottom edge.",
                                    0,
                                    1000,
                                ),
                            )
                        },
                    required = listOf("x", "y"),
                ),
            )
            add(
                declaration(
                    name = "long_press",
                    description =
                        "Press and hold the screen at normalized coordinates (0-1000), for example to open a " +
                            "context menu, select an item, or drag a handle. Prefer get_ui_tree node centers; " +
                            "automatically snaps to the nearest accessible control within about 28dp and " +
                            "reports the actual hit target and coordinates (snapped, actual_x, actual_y, " +
                            "target). Raw image-coordinate estimates are a last resort.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("x", intProperty("Normalized horizontal coordinate, 0-1000.", 0, 1000))
                            put("y", intProperty("Normalized vertical coordinate, 0-1000.", 0, 1000))
                            put(
                                "duration_ms",
                                intProperty("Hold duration in milliseconds (300-2000). Default 700.", 300, 2000),
                            )
                        },
                    required = listOf("x", "y"),
                ),
            )
            add(
                declaration(
                    name = "swipe",
                    description =
                        "Swipe or drag a finger from (x1,y1) to (x2,y2) in normalized coordinates (0-1000). " +
                            "Use for drag-and-drop, sliders, unlocking, or custom gestures; use scroll for " +
                            "normal page scrolling.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("x1", intProperty("Start horizontal coordinate, 0-1000.", 0, 1000))
                            put("y1", intProperty("Start vertical coordinate, 0-1000.", 0, 1000))
                            put("x2", intProperty("End horizontal coordinate, 0-1000.", 0, 1000))
                            put("y2", intProperty("End vertical coordinate, 0-1000.", 0, 1000))
                            put(
                                "duration_ms",
                                intProperty(
                                    "Gesture duration in milliseconds (80-2000). Default 350.",
                                    80,
                                    2000,
                                ),
                            )
                        },
                    required = listOf("x1", "y1", "x2", "y2"),
                ),
            )
            add(
                declaration(
                    name = "scroll",
                    description =
                        "Scroll the screen content. direction is the direction the finger swipes: UP moves the " +
                            "finger up from lower to upper screen, so content scrolls down and reveals items " +
                            "below; DOWN moves the finger down, so content scrolls up; LEFT swipes left to reveal " +
                            "content on the right; RIGHT swipes right to reveal content on the left. distance is " +
                            "how far the finger travels in normalized units (100-900, default 500).",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put(
                                "direction",
                                enumProperty(
                                    listOf("UP", "DOWN", "LEFT", "RIGHT"),
                                    "Direction the finger swipes (UP = finger moves up, content scrolls down).",
                                ),
                            )
                            put(
                                "distance",
                                intProperty("Finger travel distance in normalized units (100-900). Default 500.", 100, 900),
                            )
                        },
                    required = listOf("direction"),
                ),
            )
            add(
                declaration(
                    name = "type_text",
                    description =
                        "Type text into the currently focused text field; call this after tapping the field. " +
                            "By default the text is added to what is there; set clear_existing to replace it. Set submit to press Enter or the IME " +
                            "action after typing. Never use for passwords, PINs, card numbers, or other secrets.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("text", stringProperty("Text to type into the focused field."))
                            put(
                                "submit",
                                boolProperty("Press Enter or the IME action after typing. Default false."),
                            )
                            put(
                                "clear_existing",
                                boolProperty("Clear the focused field before typing. Default false."),
                            )
                        },
                    required = listOf("text"),
                ),
            )
            add(
                declaration(
                    name = "press_key",
                    description =
                        "Press a system navigation key or IME action: back, home, recents, notifications, " +
                            "quick_settings, or enter.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put(
                                "key",
                                enumProperty(
                                    listOf("back", "home", "recents", "notifications", "quick_settings", "enter"),
                                    "Key or system action to press.",
                                ),
                            )
                        },
                    required = listOf("key"),
                ),
            )
            add(
                declaration(
                    name = "open_app",
                    description =
                        "Open an installed app by its user-facing name (for example \"Chrome\" or \"WhatsApp\") " +
                            "or by Android package name.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put(
                                "query",
                                stringProperty("App name as the user said it, or an Android package name."),
                            )
                        },
                    required = listOf("query"),
                ),
            )
            add(
                declaration(
                    name = "open_url",
                    description =
                        "Open an http:// or https:// URL in the browser or default handler. Other schemes are " +
                            "rejected.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("url", stringProperty("Absolute http:// or https:// URL to open."))
                        },
                    required = listOf("url"),
                ),
            )
            add(
                declaration(
                    name = "wait",
                    description =
                        "Wait longer for slow loading, then return a new observation. Every action already " +
                            "waits for the screen to settle, so use this only when content is still loading.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("ms", intProperty("Wait time in milliseconds (100-5000).", 100, 5000))
                        },
                    required = listOf("ms"),
                ),
            )
            add(
                declaration(
                    name = "get_ui_tree",
                    description =
                        "Return an observation_id and the visible text and controls, each with an id such as " +
                            "e5, normalized bounds, center coordinates and state. Call this before tapping " +
                            "icons or unlabeled elements, then use tap_element. If truncated is true, some " +
                            "controls are missing: scroll or raise max_elements. Use when text is small or unclear, or before tap_text. Default " +
                            "interactive_only is true; set it to false to include non-interactive text.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put(
                                "max_elements",
                                intProperty(
                                    "Maximum number of elements to return (5-80). Default 40.",
                                    5,
                                    80,
                                ),
                            )
                            put(
                                "interactive_only",
                                boolProperty(
                                    "Return only interactive controls (clickable, editable, scrollable). Default true.",
                                ),
                            )
                        },
                    required = emptyList(),
                ),
            )
            add(
                declaration(
                    name = "tap_text",
                    description =
                        "Find a visible control by its visible text or content description and tap it. " +
                            "Preferred whenever a label is readable. Falls back to a gesture at the node " +
                            "center if needed. Set exact=true for an exact match instead of case-insensitive " +
                            "substring matching; index selects among multiple matches.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("text", stringProperty("Visible label or content description to match and tap."))
                            put(
                                "exact",
                                boolProperty("Require an exact match instead of substring matching. Default false."),
                            )
                            put(
                                "index",
                                intProperty(
                                    "Which matching control to tap when several match (0-9). Default 0.",
                                    0,
                                    9,
                                ),
                            )
                        },
                    required = listOf("text"),
                ),
            )
            add(
                declaration(
                    name = "tap_element",
                    description =
                        "Tap a control by its id from the latest observation. This is the most reliable way " +
                            "to tap. Ids are valid only with the observation_id they came with. If the control " +
                            "is gone or ambiguous the tap is refused; use the new observation instead.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put(
                                "observation_id",
                                stringProperty("observation_id returned with the control list."),
                            )
                            put("element_id", stringProperty("Id of the control in that list, for example e5."))
                            put("long_press", boolProperty("Press and hold instead of tapping. Default false."))
                        },
                    required = listOf("observation_id", "element_id"),
                ),
            )
            add(
                declaration(
                    name = "draw_annotation",
                    description =
                        "Draw temporary overlay ink to highlight or explain something; it performs no input. " +
                            "BOX uses x,y as top-left with w,h (defaults 200,120); CIRCLE uses x,y as center with " +
                            "w as diameter (default 200); ARROW goes from x,y to x2,y2 (defaults x+150,y+150); " +
                            "TEXT writes label at x,y. label is an optional short caption. Coordinates are " +
                            "normalized 0-1000. Keep ink minimal and never include secrets.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put(
                                "kind",
                                enumProperty(
                                    listOf("BOX", "CIRCLE", "ARROW", "TEXT"),
                                    "Annotation shape.",
                                ),
                            )
                            put(
                                "x",
                                intProperty(
                                    "Anchor x (0-1000): left for BOX, center for CIRCLE, start for ARROW/TEXT.",
                                    0,
                                    1000,
                                ),
                            )
                            put(
                                "y",
                                intProperty(
                                    "Anchor y (0-1000): top for BOX, center for CIRCLE, start for ARROW/TEXT.",
                                    0,
                                    1000,
                                ),
                            )
                            put("x2", intProperty("Arrow end x (0-1000). Defaults to x+150.", 0, 1000))
                            put("y2", intProperty("Arrow end y (0-1000). Defaults to y+150.", 0, 1000))
                            put(
                                "w",
                                intProperty(
                                    "Width for BOX or diameter for CIRCLE, in normalized units. Default 200.",
                                    1,
                                    1000,
                                ),
                            )
                            put("h", intProperty("Height for BOX, in normalized units. Default 120.", 1, 1000))
                            put("label", stringProperty("Optional short caption; required for TEXT."))
                        },
                    required = listOf("kind", "x", "y"),
                ),
            )
            add(
                declaration(
                    name = "clear_annotations",
                    description =
                        "Erase all ink annotations from the overlay. Call when finished explaining or before " +
                            "moving to an unrelated screen.",
                    behavior = behavior,
                    properties = buildJsonObject { },
                    required = emptyList(),
                ),
            )
        }
    }

    /** See [taskNames]. Every one of these calls is answered at once. */
    fun taskDeclarations(thinkingLevel: ThinkingLevel): JsonArray {
        val behavior = if (thinkingLevel == ThinkingLevel.MINIMAL) "BLOCKING" else "NON_BLOCKING"
        return buildJsonArray {
            add(
                declaration(
                    name = "start_task",
                    description =
                        "Hand a job on the phone, or a question about the screen, to the task model, which sees " +
                            "and operates the phone. Returns a task_id at once; the job has then only started. " +
                            "Its result comes later as a final event. Only one task can be active. Call this only " +
                            "for something the user just asked for.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put(
                                "goal",
                                stringProperty(
                                    "What the user wants, complete and in the user's own words, with names, texts " +
                                        "and numbers exactly as said. Add nothing the user did not say.",
                                ),
                            )
                            put(
                                "constraints",
                                stringProperty("Limits the user gave, for example 'do not send it yet'. Omit if none."),
                            )
                            put(
                                "mode",
                                enumProperty(
                                    listOf("act", "look"),
                                    "act operates the phone, and also scrolls and opens things to read or summarize them. look only answers " +
                                        "a question about what is on the screen right now and touches nothing.",
                                ),
                            )
                        },
                    required = listOf("goal", "mode"),
                ),
            )
            add(
                declaration(
                    name = "update_task",
                    description =
                        "Pass on what the user just said about the active task: a change, the answer to its " +
                            "question (with request_id), or 'continue' for a paused task. A finished task cannot " +
                            "be updated; start a new one.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("task_id", stringProperty("Id of the active task."))
                            put("instruction", stringProperty("The change or answer, in the user's own words."))
                            put("request_id", stringProperty("Id of the question that this answers. Omit otherwise."))
                        },
                    required = listOf("task_id", "instruction"),
                ),
            )
            add(
                declaration(
                    name = "respond_confirmation",
                    description =
                        "Pass on the user's clear yes or no to an approval request. Call it only after the user " +
                            "heard the whole request and answered it. The app checks the user's own words; " +
                            "anything but a plain yes or no leaves the request open.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("request_id", stringProperty("Id of the open approval request."))
                            put("decision", enumProperty(listOf("approve", "decline"), "What the user said."))
                        },
                    required = listOf("request_id", "decision"),
                ),
            )
            add(
                declaration(
                    name = "get_task_status",
                    description = "Return the state and step of the task, and the id of an open request.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("task_id", stringProperty("Id of the task. Omit for the present one."))
                        },
                    required = emptyList(),
                ),
            )
            add(
                declaration(
                    name = "stop_task",
                    description =
                        "Stop the task. Call it at once when the user wants to stop. It has stopped only when " +
                            "its final event says so.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("task_id", stringProperty("Id of the task. Omit for the present one."))
                        },
                    required = emptyList(),
                ),
            )
            add(
                declaration(
                    name = "open_app",
                    description =
                        "Open an app when the user asks for just that. Works only while no task is active. For " +
                            "anything to do inside the app, use start_task instead.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put(
                                "query",
                                stringProperty("App name as the user said it, or an Android package name."),
                            )
                        },
                    required = listOf("query"),
                ),
            )
            add(
                declaration(
                    name = "press_key",
                    description =
                        "Press Back or Home when the user asks for just that. Works only while no task is active.",
                    behavior = behavior,
                    properties =
                        buildJsonObject {
                            put("key", enumProperty(listOf("back", "home"), "Key to press."))
                        },
                    required = listOf("key"),
                ),
            )
        }
    }

    private fun declaration(
        name: String,
        description: String,
        behavior: String,
        properties: JsonObject,
        required: List<String>,
    ): JsonObject =
        buildJsonObject {
            put("name", name)
            put("description", description)
            put("behavior", behavior)
            put(
                "parameters",
                buildJsonObject {
                    put("type", "OBJECT")
                    put("properties", properties)
                    put(
                        "required",
                        buildJsonArray {
                            for (field in required) add(JsonPrimitive(field))
                        },
                    )
                },
            )
        }

    private fun intProperty(description: String, minimum: Int, maximum: Int): JsonObject =
        buildJsonObject {
            put("type", "INTEGER")
            put("minimum", minimum)
            put("maximum", maximum)
            put("description", description)
        }

    private fun stringProperty(description: String): JsonObject =
        buildJsonObject {
            put("type", "STRING")
            put("description", description)
        }

    private fun boolProperty(description: String): JsonObject =
        buildJsonObject {
            put("type", "BOOLEAN")
            put("description", description)
        }

    private fun enumProperty(values: List<String>, description: String): JsonObject =
        buildJsonObject {
            put("type", "STRING")
            put("format", "enum")
            put(
                "enum",
                buildJsonArray {
                    for (value in values) add(JsonPrimitive(value))
                },
            )
            put("description", description)
        }
}
