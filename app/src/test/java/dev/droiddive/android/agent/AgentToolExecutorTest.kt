package dev.droiddive.android.agent

import dev.droiddive.android.control.ScreenController
import dev.droiddive.android.control.ToolResult
import dev.droiddive.android.protocol.ToolCallItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AgentToolExecutorTest {
    private class FakeScreenController : ScreenController {
        data class RecordedCall(val method: String, val args: List<Any?>)

        val calls = mutableListOf<RecordedCall>()
        var result: ToolResult =
            ToolResult.ok("done", buildJsonObject { put("screen_changed", true) })
        var throwOn: String? = null
        var exception: Exception = IllegalStateException("boom")

        private fun record(method: String, vararg args: Any?): ToolResult {
            calls += RecordedCall(method, args.toList())
            if (throwOn == method) throw exception
            return result
        }

        override fun screenGeometry(): ScreenController.ScreenGeometry =
            ScreenController.ScreenGeometry(1080, 2400, 420)

        override suspend fun tap(x: Int, y: Int): ToolResult = record("tap", x, y)

        override suspend fun longPress(x: Int, y: Int, durationMs: Long): ToolResult =
            record("long_press", x, y, durationMs)

        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ToolResult =
            record("swipe", x1, y1, x2, y2, durationMs)

        override suspend fun scroll(direction: String, distance: Int, x: Int?, y: Int?): ToolResult =
            record("scroll", direction, distance)

        override suspend fun typeText(text: String, submit: Boolean, clearExisting: Boolean): ToolResult =
            record("type_text", text, submit, clearExisting)

        override suspend fun pressKey(key: String): ToolResult = record("press_key", key)

        override suspend fun openApp(query: String): ToolResult = record("open_app", query)

        override suspend fun openUrl(url: String): ToolResult = record("open_url", url)

        override suspend fun waitMillis(ms: Long): ToolResult = record("wait", ms)

        override suspend fun getUiTree(maxElements: Int, interactiveOnly: Boolean): ToolResult =
            record("get_ui_tree", maxElements, interactiveOnly)

        override suspend fun tapText(text: String, exact: Boolean, index: Int): ToolResult =
            record("tap_text", text, exact, index)

        override suspend fun drawAnnotation(
            kind: String,
            x: Int,
            y: Int,
            x2: Int?,
            y2: Int?,
            w: Int?,
            h: Int?,
            label: String?,
        ): ToolResult = record("draw_annotation", kind, x, y, x2, y2, w, h, label)

        override suspend fun clearAnnotations(): ToolResult = record("clear_annotations")

        override suspend fun tapElement(observationId: String, elementId: String, longPress: Boolean): ToolResult =
            record("tap_element", observationId, elementId, longPress)
    }

    private fun jsonArgs(vararg pairs: Pair<String, Any?>): JsonObject =
        buildJsonObject {
            for ((key, value) in pairs) {
                when (value) {
                    is Int -> put(key, value)
                    is Long -> put(key, value)
                    is Boolean -> put(key, value)
                    is String -> put(key, value)
                    is JsonPrimitive -> put(key, value)
                    else -> error("Unsupported test arg type for $key")
                }
            }
        }

    private fun call(
        name: String,
        args: JsonObject = buildJsonObject { },
        id: String? = "call-1",
    ): ToolCallItem = ToolCallItem(id = id, name = name, args = args)

    private fun JsonObject.response(): JsonObject = this["response"]!!.jsonObject

    private fun JsonObject.ok(): Boolean = response()["ok"]!!.jsonPrimitive.boolean

    private fun JsonObject.message(): String = response()["message"]!!.jsonPrimitive.content

    private fun JsonObject.errorCode(): String? = response()["error_code"]?.jsonPrimitive?.content

    @Test
    fun tapMapsCoordinatesAndBuildsFunctionResponseEnvelope() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            val result = executor.execute(call("tap", jsonArgs("x" to 120, "y" to 880), id = "call-42"))

            assertEquals(
                FakeScreenController.RecordedCall("tap", listOf(120, 880)),
                screen.calls.single(),
            )
            assertEquals("call-42", result["id"]!!.jsonPrimitive.content)
            assertEquals("tap", result["name"]!!.jsonPrimitive.content)
            assertTrue(result.ok())
            assertEquals("done", result.message())
            assertTrue(result.response()["screen_changed"]!!.jsonPrimitive.boolean)
        }

    @Test
    fun longPressUsesDefaultAndExplicitDuration() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            executor.execute(call("long_press", jsonArgs("x" to 10, "y" to 20)))
            executor.execute(
                call("long_press", jsonArgs("x" to 30, "y" to 40, "duration_ms" to 1500), id = "c2"),
            )

            // Use List<Any?> explicitly: listOf(10, 20, 700L) would infer List<Long> and box 10/20 as Long.
            assertEquals(
                FakeScreenController.RecordedCall("long_press", listOf<Any?>(10, 20, 700L)),
                screen.calls[0],
            )
            assertEquals(
                FakeScreenController.RecordedCall("long_press", listOf<Any?>(30, 40, 1500L)),
                screen.calls[1],
            )
        }

    @Test
    fun swipeMapsEndpointsAndDurationDefaults() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            executor.execute(call("swipe", jsonArgs("x1" to 100, "y1" to 200, "x2" to 300, "y2" to 400)))
            executor.execute(
                call(
                    "swipe",
                    jsonArgs("x1" to 1, "y1" to 2, "x2" to 3, "y2" to 4, "duration_ms" to 800),
                    id = "c2",
                ),
            )

            assertEquals(
                FakeScreenController.RecordedCall("swipe", listOf<Any?>(100, 200, 300, 400, 350L)),
                screen.calls[0],
            )
            assertEquals(
                FakeScreenController.RecordedCall("swipe", listOf<Any?>(1, 2, 3, 4, 800L)),
                screen.calls[1],
            )
        }

    @Test
    fun scrollNormalizesDirectionAndAppliesDefaultDistance() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            val upResult = executor.execute(call("scroll", jsonArgs("direction" to "up")))
            executor.execute(call("scroll", jsonArgs("direction" to "DOWN", "distance" to 300), id = "c2"))

            assertTrue(upResult.ok())
            assertEquals(
                FakeScreenController.RecordedCall("scroll", listOf("UP", 500)),
                screen.calls[0],
            )
            assertEquals(
                FakeScreenController.RecordedCall("scroll", listOf("DOWN", 300)),
                screen.calls[1],
            )
        }

    @Test
    fun typeTextMapsTextAndFlags() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            executor.execute(call("type_text", jsonArgs("text" to "hello world")))
            executor.execute(
                call(
                    "type_text",
                    jsonArgs("text" to "replaced", "submit" to true, "clear_existing" to true),
                    id = "c2",
                ),
            )

            assertEquals(
                FakeScreenController.RecordedCall("type_text", listOf("hello world", false, false)),
                screen.calls[0],
            )
            assertEquals(
                FakeScreenController.RecordedCall("type_text", listOf("replaced", true, true)),
                screen.calls[1],
            )
        }

    @Test
    fun pressKeyMapsEveryAllowedKey() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)
            val keys = listOf("back", "home", "recents", "notifications", "quick_settings", "enter")

            for (key in keys) {
                val result = executor.execute(call("press_key", jsonArgs("key" to key)))
                assertTrue(result.ok())
            }

            assertEquals(keys, screen.calls.map { it.args.single() })
            assertTrue(screen.calls.all { it.method == "press_key" })
        }

    @Test
    fun openAppAndOpenUrlMapTheirArguments() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            executor.execute(call("open_app", jsonArgs("query" to "WhatsApp")))
            executor.execute(call("open_url", jsonArgs("url" to "https://example.com"), id = "c2"))

            assertEquals(
                FakeScreenController.RecordedCall("open_app", listOf("WhatsApp")),
                screen.calls[0],
            )
            assertEquals(
                FakeScreenController.RecordedCall("open_url", listOf("https://example.com")),
                screen.calls[1],
            )
        }

    @Test
    fun waitMapsMilliseconds() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            val result = executor.execute(call("wait", jsonArgs("ms" to 750)))

            assertTrue(result.ok())
            assertEquals(FakeScreenController.RecordedCall("wait", listOf(750L)), screen.calls.single())
        }

    @Test
    fun getUiTreeUsesDefaultsAndHonorsOverrides() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            executor.execute(call("get_ui_tree"))
            executor.execute(
                call(
                    "get_ui_tree",
                    jsonArgs("max_elements" to 15, "interactive_only" to false),
                    id = "c2",
                ),
            )

            assertEquals(
                FakeScreenController.RecordedCall("get_ui_tree", listOf(40, true)),
                screen.calls[0],
            )
            assertEquals(
                FakeScreenController.RecordedCall("get_ui_tree", listOf(15, false)),
                screen.calls[1],
            )
        }

    @Test
    fun tapTextUsesDefaultsAndHonorsOverrides() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            executor.execute(call("tap_text", jsonArgs("text" to "Sign in")))
            executor.execute(
                call(
                    "tap_text",
                    jsonArgs("text" to "Delete", "exact" to true, "index" to 2),
                    id = "c2",
                ),
            )

            assertEquals(
                FakeScreenController.RecordedCall("tap_text", listOf("Sign in", false, 0)),
                screen.calls[0],
            )
            assertEquals(
                FakeScreenController.RecordedCall("tap_text", listOf("Delete", true, 2)),
                screen.calls[1],
            )
        }

    @Test
    fun tapElementMapsIdsAndRequiresBoth() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            executor.execute(call("tap_element", jsonArgs("observation_id" to "o7", "element_id" to "e3")))
            executor.execute(
                call("tap_element", jsonArgs("observation_id" to "o7", "element_id" to "e4", "long_press" to true)),
            )
            val missing = executor.execute(call("tap_element", jsonArgs("element_id" to "e3")))

            assertEquals(
                listOf(
                    FakeScreenController.RecordedCall("tap_element", listOf("o7", "e3", false)),
                    FakeScreenController.RecordedCall("tap_element", listOf("o7", "e4", true)),
                ),
                screen.calls,
            )
            assertEquals("INVALID_ARGS", missing.errorCode())
        }

    @Test
    fun drawAnnotationBoxUsesDefaultAndExplicitSize() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            executor.execute(call("draw_annotation", jsonArgs("kind" to "BOX", "x" to 100, "y" to 200)))
            executor.execute(
                call(
                    "draw_annotation",
                    jsonArgs(
                        "kind" to "box",
                        "x" to 50,
                        "y" to 60,
                        "w" to 300,
                        "h" to 150,
                        "label" to "Tap here",
                    ),
                    id = "c2",
                ),
            )

            assertEquals(
                FakeScreenController.RecordedCall(
                    "draw_annotation",
                    listOf("BOX", 100, 200, null, null, 200, 120, null),
                ),
                screen.calls[0],
            )
            assertEquals(
                FakeScreenController.RecordedCall(
                    "draw_annotation",
                    listOf("BOX", 50, 60, null, null, 300, 150, "Tap here"),
                ),
                screen.calls[1],
            )
        }

    @Test
    fun drawAnnotationHandlesCircleArrowAndTextDefaults() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            executor.execute(
                call("draw_annotation", jsonArgs("kind" to "CIRCLE", "x" to 500, "y" to 500)),
            )
            executor.execute(
                call("draw_annotation", jsonArgs("kind" to "ARROW", "x" to 100, "y" to 200), id = "c2"),
            )
            executor.execute(
                call(
                    "draw_annotation",
                    jsonArgs("kind" to "ARROW", "x" to 900, "y" to 950, "x2" to 1000, "y2" to 1000),
                    id = "c3",
                ),
            )
            executor.execute(
                call(
                    "draw_annotation",
                    jsonArgs("kind" to "TEXT", "x" to 10, "y" to 20, "label" to " Settings "),
                    id = "c4",
                ),
            )

            assertEquals(
                FakeScreenController.RecordedCall(
                    "draw_annotation",
                    listOf("CIRCLE", 500, 500, null, null, 200, null, null),
                ),
                screen.calls[0],
            )
            assertEquals(
                FakeScreenController.RecordedCall(
                    "draw_annotation",
                    listOf("ARROW", 100, 200, 250, 350, null, null, null),
                ),
                screen.calls[1],
            )
            assertEquals(
                FakeScreenController.RecordedCall(
                    "draw_annotation",
                    listOf("ARROW", 900, 950, 1000, 1000, null, null, null),
                ),
                screen.calls[2],
            )
            assertEquals(
                FakeScreenController.RecordedCall(
                    "draw_annotation",
                    listOf("TEXT", 10, 20, null, null, null, null, "Settings"),
                ),
                screen.calls[3],
            )
        }

    @Test
    fun drawAnnotationTextWithoutLabelFailsWithoutCallingScreen() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            val result = executor.execute(call("draw_annotation", jsonArgs("kind" to "TEXT", "x" to 5, "y" to 6)))

            assertFalse(result.ok())
            assertTrue(result.message().contains("label"))
            assertTrue(screen.calls.isEmpty())
        }

    @Test
    fun clearAnnotationsDispatchesToController() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            val result = executor.execute(call("clear_annotations"))

            assertTrue(result.ok())
            assertEquals(
                FakeScreenController.RecordedCall("clear_annotations", emptyList()),
                screen.calls.single(),
            )
        }

    @Test
    fun missingRequiredArgumentsReturnFailureWithoutCallingScreen() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            val tapResult = executor.execute(call("tap", jsonArgs("y" to 50)))
            val waitResult = executor.execute(call("wait"))

            assertFalse(tapResult.ok())
            assertTrue(tapResult.message().contains("'x'"))
            assertEquals("INVALID_ARGS", tapResult.errorCode())
            assertEquals("call-1", tapResult["id"]!!.jsonPrimitive.content)

            assertFalse(waitResult.ok())
            assertTrue(waitResult.message().contains("'ms'"))
            assertEquals("INVALID_ARGS", waitResult.errorCode())
            assertTrue(screen.calls.isEmpty())
        }

    @Test
    fun wrongArgumentTypesAndBlankTextReturnFailureWithoutCallingScreen() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            val stringInt =
                executor.execute(call("tap", jsonArgs("x" to "100", "y" to 50)))
            val stringBool =
                executor.execute(
                    call("get_ui_tree", jsonArgs("interactive_only" to "yes"), id = "c2"),
                )
            val blankText = executor.execute(call("type_text", jsonArgs("text" to "   "), id = "c3"))
            val boolInt = executor.execute(call("wait", jsonArgs("ms" to true), id = "c4"))

            assertFalse(stringInt.ok())
            assertTrue(stringInt.message().contains("integer"))
            assertEquals("INVALID_ARGS", stringInt.errorCode())

            assertFalse(stringBool.ok())
            assertTrue(stringBool.message().contains("boolean"))
            assertEquals("INVALID_ARGS", stringBool.errorCode())

            assertFalse(blankText.ok())
            assertTrue(blankText.message().contains("blank"))
            assertEquals("INVALID_ARGS", blankText.errorCode())

            assertFalse(boolInt.ok())
            assertTrue(boolInt.message().contains("integer"))
            assertTrue(screen.calls.isEmpty())
        }

    @Test
    fun invalidEnumValuesAreRejected() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            val direction = executor.execute(call("scroll", jsonArgs("direction" to "SIDEWAYS")))
            val key = executor.execute(call("press_key", jsonArgs("key" to "power"), id = "c2"))
            val kind =
                executor.execute(
                    call("draw_annotation", jsonArgs("kind" to "TRIANGLE", "x" to 1, "y" to 2), id = "c3"),
                )

            assertFalse(direction.ok())
            assertEquals("INVALID_ARGS", direction.errorCode())
            assertFalse(key.ok())
            assertEquals("INVALID_ARGS", key.errorCode())
            assertFalse(kind.ok())
            assertEquals("INVALID_ARGS", kind.errorCode())
            assertTrue(screen.calls.isEmpty())
        }

    @Test
    fun unknownToolReturnsFailureAndMakesNoCall() =
        runTest {
            val screen = FakeScreenController()
            val executor = AgentToolExecutor(screen)

            val result = executor.execute(call("ask_confirmation", id = "id-9"))

            assertFalse(result.ok())
            assertTrue(result.message().contains("Unknown tool"))
            assertEquals("UNKNOWN_TOOL", result.errorCode())
            assertEquals("ask_confirmation", result["name"]!!.jsonPrimitive.content)
            assertEquals("id-9", result["id"]!!.jsonPrimitive.content)
            assertTrue(screen.calls.isEmpty())
        }

    @Test
    fun controllerExceptionBecomesFailureResponseAndExecutorStaysUsable() =
        runTest {
            val screen = FakeScreenController()
            screen.throwOn = "tap"
            screen.exception = IllegalStateException("accessibility not connected")
            val executor = AgentToolExecutor(screen)

            val failed = executor.execute(call("tap", jsonArgs("x" to 1, "y" to 2), id = "boom-id"))

            assertFalse(failed.ok())
            assertTrue(failed.message().contains("accessibility not connected"))
            assertEquals("INTERNAL_ERROR", failed.errorCode())
            assertEquals("boom-id", failed["id"]!!.jsonPrimitive.content)
            assertEquals("tap", failed["name"]!!.jsonPrimitive.content)

            screen.throwOn = null
            screen.result = ToolResult.failure("not found", buildJsonObject { put("error_code", "NOT_FOUND") })
            val next = executor.execute(call("tap_text", jsonArgs("text" to "Save"), id = null))
            assertFalse(next.ok())
            assertEquals("NOT_FOUND", next.errorCode())
            assertFalse(next.containsKey("id"))
        }

    @Test
    fun nullIdIsOmittedFromEnvelopeAndResponseDataIsMerged() =
        runTest {
            val screen = FakeScreenController()
            screen.result =
                ToolResult.ok(
                    "tree",
                    buildJsonObject {
                        put("count", 2)
                        put("truncated", false)
                    },
                )
            val executor = AgentToolExecutor(screen)

            val result = executor.execute(call("get_ui_tree", id = null))

            assertFalse(result.containsKey("id"))
            assertEquals("get_ui_tree", result["name"]!!.jsonPrimitive.content)
            assertTrue(result.ok())
            assertEquals("tree", result.message())
            assertEquals(2, result.response()["count"]!!.jsonPrimitive.content.toInt())
            assertFalse(result.response()["truncated"]!!.jsonPrimitive.boolean)
        }

    @Test
    fun cancellationExceptionIsRethrownNotConvertedToFailure() =
        runTest {
            val screen = FakeScreenController()
            screen.throwOn = "wait"
            screen.exception = CancellationException("cancelled")
            val executor = AgentToolExecutor(screen)

            try {
                executor.execute(call("wait", jsonArgs("ms" to 500)))
                fail("Expected CancellationException to propagate")
            } catch (e: CancellationException) {
                assertEquals("cancelled", e.message)
            }
            assertEquals(1, screen.calls.size)
        }
}
