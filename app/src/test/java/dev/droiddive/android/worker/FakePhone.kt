package dev.droiddive.android.worker

import dev.droiddive.android.capture.FrameStatus
import dev.droiddive.android.control.ElementMatch
import dev.droiddive.android.control.ElementMatcher
import dev.droiddive.android.control.ElementSignature
import dev.droiddive.android.control.ForegroundResolver
import dev.droiddive.android.control.ForegroundState
import dev.droiddive.android.control.Front
import dev.droiddive.android.control.ObservationStore
import dev.droiddive.android.control.RawUiNode
import dev.droiddive.android.control.ScreenController
import dev.droiddive.android.control.ScreenFacts
import dev.droiddive.android.control.ScreenReader
import dev.droiddive.android.control.ToolResult
import dev.droiddive.android.control.UiChange
import dev.droiddive.android.control.UiChangeMark
import dev.droiddive.android.control.UiSnapshot
import dev.droiddive.android.control.UiTree
import dev.droiddive.android.control.WindowEntry
import dev.droiddive.android.control.WindowKind
import dev.droiddive.android.control.effectSender
import dev.droiddive.android.worker.model.ModelReply
import dev.droiddive.android.worker.model.ModelRequest
import dev.droiddive.android.worker.model.ModelToolCall
import dev.droiddive.android.worker.model.WorkerModel
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A 1000x1000 phone made of plain data. Effects go through the same sender as the real controller. */
class FakePhone(var app: String = "com.shop", vararg nodes: RawUiNode) : ScreenController, ScreenReader, WorkerScreen {
    var nodes: List<RawUiNode> = nodes.toList()
    var windowId = 1
    var surface: String? = null
    var extraWindows: List<WindowEntry> = emptyList()
    var frame = FrameStatus.SENT
    var hasImage = true

    /** How long one look takes. */
    var lookMs = 0L

    /** Effects that really reached the phone. */
    val sent = ArrayList<String>()

    /** Runs with each effect, for example to change the screen. */
    var onEffect: suspend (String) -> Unit = {}

    /** Runs between the parts of an action, before the next check. */
    var beforeEffect: suspend (String) -> Unit = {}
    var reply: (String) -> ToolResult = { ToolResult.ok(it) }

    private val store = ObservationStore()
    private var changes = 0L

    override val ownPackage = "dev.droiddive.android"

    fun show(vararg nodes: RawUiNode) {
        this.nodes = nodes.toList()
        changes++
    }

    private fun snapshot() = UiSnapshot(
        listOf(RawUiNode(-1, WindowKind.APP, windowId, app, null, null, "Frame", null, right = 1000, bottom = 1000)) +
            nodes.map { it.copy(windowId = windowId, packageName = app) },
        1000,
        1000,
    )

    private fun windows() = listOf(WindowEntry(windowId, WindowKind.APP, 1, true, true, app, 0, 0, 1000, 1000)) + extraWindows

    override fun front(): Front? = ForegroundResolver.front(windows(), ForegroundState(surface ?: app, app), ownPackage)

    override suspend fun read() = ScreenFacts(
        foreground = ForegroundState(surface ?: app, app),
        windows = windows(),
        snapshot = snapshot(),
        geometry = screenGeometry(),
        tapTolerancePx = 20,
        passwordFocused = nodes.any { it.focused && it.password },
    )

    override fun signature(observationId: String, elementId: String): ElementSignature? = store.elements(observationId)?.get(elementId)

    override fun appName(packageName: String) = packageName.substringAfterLast('.')

    override fun mark() = UiChangeMark(changes, 0L)

    override fun protectedBy(): String? = "Bank".takeIf { frame == FrameStatus.BLOCKED }

    override suspend fun observe(since: UiChangeMark?): WorkerObservation {
        if (lookMs > 0) delay(lookMs)
        val picked = snapshot().select(40, interactiveOnly = false)
        val id = store.add(picked.signatures)
        return WorkerObservation(
            observationId = id,
            change = if (since != null && since.sequence == changes) UiChange.NO_CHANGE else UiChange.CHANGED,
            settled = true,
            frame = frame,
            jpeg = if (hasImage) byteArrayOf(1) else null,
            controls = buildJsonObject {
                put("observation_id", id)
                put("package", app)
                put("truncated", picked.truncated)
                put("nodes", UiTree.toJson(picked.nodes))
            },
        )
    }

    private suspend fun effect(name: String): ToolResult {
        beforeEffect(name)
        effectSender()() { sent += name }
        onEffect(name)
        return reply(name)
    }

    override fun screenGeometry() = ScreenController.ScreenGeometry(1000, 1000, 160)

    override suspend fun tap(x: Int, y: Int) = effect("tap $x,$y")

    override suspend fun longPress(x: Int, y: Int, durationMs: Long) = effect("hold $x,$y")

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = effect("swipe")

    override suspend fun scroll(direction: String, distance: Int, x: Int?, y: Int?) = effect("scroll $direction")

    override suspend fun typeText(text: String, submit: Boolean, clearExisting: Boolean): ToolResult {
        val typed = effect("type $text")
        if (submit) effect("enter")
        return typed
    }

    override suspend fun pressKey(key: String) = effect("key $key")

    override suspend fun openApp(query: String) = effect("app $query")

    override suspend fun openUrl(url: String) = effect("url $url")

    override suspend fun waitMillis(ms: Long) = ToolResult.ok("waited")

    override suspend fun getUiTree(maxElements: Int, interactiveOnly: Boolean) = ToolResult.ok("tree")

    override suspend fun tapText(text: String, exact: Boolean, index: Int) = effect("text $text")

    override suspend fun tapElement(observationId: String, elementId: String, longPress: Boolean): ToolResult {
        val now = snapshot()
        val match = ElementMatcher.find(signature(observationId, elementId) ?: return ToolResult.failure("unknown"), now)
        val index = (match as? ElementMatch.Found)?.index ?: return ToolResult.failure("gone")
        val result = effect("tap ${now.label(index)}")
        if (now.raw[index].editable) nodes = nodes.mapIndexed { i, node -> node.copy(focused = i == index - 1) }
        return result
    }

    override suspend fun drawAnnotation(kind: String, x: Int, y: Int, x2: Int?, y2: Int?, w: Int?, h: Int?, label: String?) =
        ToolResult.ok("drawn")

    override suspend fun clearAnnotations() = ToolResult.ok("cleared")
}

fun button(label: String?, top: Int = 500, viewId: String? = null) =
    RawUiNode(0, WindowKind.APP, 1, null, label, null, "android.widget.Button", viewId, clickable = true, left = 400, top = top, right = 600, bottom = top + 50)

fun words(text: String, top: Int = 300) =
    RawUiNode(0, WindowKind.APP, 1, null, text, null, "android.widget.TextView", null, left = 0, top = top, right = 900, bottom = top + 40)

fun field(text: String?, top: Int = 700, focused: Boolean = false, password: Boolean = false, hint: Boolean = false, viewId: String? = "entry") =
    RawUiNode(
        0, WindowKind.APP, 1, null, text, null, "android.widget.EditText", viewId, clickable = true, editable = true,
        focused = focused, left = 0, top = top, right = 390, bottom = top + 50, password = password, showsHint = hint,
    )

fun call(name: String, vararg args: Pair<String, Any>) = ModelReply.Action(
    ModelToolCall(
        name,
        buildJsonObject {
            for ((key, value) in args) {
                put(key, when (value) {
                    is Number -> JsonPrimitive(value)
                    is Boolean -> JsonPrimitive(value)
                    else -> JsonPrimitive(value.toString())
                })
            }
        },
    ),
)

/** Answers from a script; each step may look at the request. */
class FakeModel(vararg script: suspend (ModelRequest) -> ModelReply) : WorkerModel {
    private val steps = script.toList()
    val requests = ArrayList<ModelRequest>()

    override suspend fun decide(request: ModelRequest): ModelReply {
        requests += request
        return steps[minOf(requests.size, steps.size) - 1](request)
    }
}

/** Id of the listed control showing [text]. */
fun ModelRequest.idOf(text: String): String =
    userText.lines().first { it.startsWith("e") && "\"$text\"" in it }.substringBefore(' ')

val DONE: suspend (ModelRequest) -> ModelReply = { call("finish", "status" to "done", "summary" to "Ready", "evidence" to "Cart") }

/** A scrolling list. Give it first; what is [inside] it then has parent 1. */
fun list(top: Int = 100, bottom: Int = 900, viewId: String? = "comments") =
    RawUiNode(0, WindowKind.APP, 1, null, null, null, "RecyclerView", viewId, scrollable = true, left = 0, top = top, right = 1000, bottom = bottom)

fun RawUiNode.inside(parent: Int = 1) = copy(parent = parent)

/** Shows [texts] in a list above a comment box: [visible] at a time, moving on by [step] with each scroll. */
class CommentPhone(texts: List<String>, private val visible: Int = 6, private val step: Int = 4) {
    var texts = texts
    var first = 0
    val phone = FakePhone(app = "com.video")

    init {
        show()
        phone.onEffect = { if (it == "scroll up") scroll() }
    }

    fun scroll() {
        val next = (first + step).coerceAtMost((texts.size - visible).coerceAtLeast(0))
        if (next == first) return
        first = next
        show()
    }

    fun show() {
        val rows = texts.drop(first).take(visible).mapIndexed { i, text -> words(text, top = 110 + i * 100).inside() }
        phone.show(list(), *rows.toTypedArray(), field("Add a comment", top = 920, hint = true))
    }
}
