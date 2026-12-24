package dev.droiddive.android.control

import dev.droiddive.android.overlay.InkShape
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Result of executing one phone-control or annotation action.
 * [data] is merged into the Gemini FunctionResponse alongside `ok` and `message`.
 */
data class ToolResult(
    val ok: Boolean,
    val message: String,
    val data: JsonObject = buildJsonObject { },
) {
    fun toResponseJson(): JsonObject =
        buildJsonObject {
            put("ok", ok)
            put("message", message)
            for ((key, value) in data) put(key, value)
        }

    companion object {
        fun ok(message: String, data: JsonObject = buildJsonObject { }): ToolResult = ToolResult(true, message, data)

        fun failure(message: String, data: JsonObject = buildJsonObject { }): ToolResult = ToolResult(false, message, data)
    }
}

/** Destination for model-requested ink annotations, backed by the overlay layer. */
interface AnnotationSink {
    fun addInk(shape: InkShape)

    fun clearInk()
}

/**
 * Everything the model can do to the phone. Coordinates are normalized to 0..1000 on each axis
 * unless stated otherwise. Implementations must be safe to call from a background coroutine.
 */
interface ScreenController {
    /** Screen geometry in pixels, used for prompt/debug context. */
    data class ScreenGeometry(val widthPx: Int, val heightPx: Int, val densityDpi: Int)

    fun screenGeometry(): ScreenGeometry

    suspend fun tap(x: Int, y: Int): ToolResult

    suspend fun longPress(x: Int, y: Int, durationMs: Long = 700L): ToolResult

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350L): ToolResult

    suspend fun scroll(direction: String, distance: Int = 500, x: Int? = null, y: Int? = null): ToolResult

    suspend fun typeText(text: String, submit: Boolean = false, clearExisting: Boolean = false): ToolResult

    suspend fun pressKey(key: String): ToolResult

    suspend fun openApp(query: String): ToolResult

    suspend fun openUrl(url: String): ToolResult

    suspend fun waitMillis(ms: Long): ToolResult

    suspend fun getUiTree(maxElements: Int = 40, interactiveOnly: Boolean = true): ToolResult

    suspend fun tapText(text: String, exact: Boolean = false, index: Int = 0): ToolResult

    suspend fun drawAnnotation(
        kind: String,
        x: Int,
        y: Int,
        x2: Int? = null,
        y2: Int? = null,
        w: Int? = null,
        h: Int? = null,
        label: String? = null,
    ): ToolResult

    suspend fun clearAnnotations(): ToolResult

    suspend fun tapElement(observationId: String, elementId: String, longPress: Boolean = false): ToolResult =
        ToolResult.failure("Tapping by element id is not supported.")
}
