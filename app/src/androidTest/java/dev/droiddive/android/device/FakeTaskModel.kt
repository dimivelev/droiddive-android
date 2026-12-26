package dev.droiddive.android.device

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** What the app told the task model in one request. */
class ModelView(val text: String, val jpeg: ByteArray?) {
    private val screen = text.substringAfter("SCREEN NOW")
    val app: String? = Regex("(?m)^App: (\\S+)$").find(screen)?.groupValues?.get(1)

    fun shows(label: String): Boolean = "\"$label\"" in screen

    /** The id of the control with exactly this text or description, or null. */
    fun id(label: String): String? =
        Regex("(?m)^(e\\d+) \\S+ (?:desc=)?${Regex.escape("\"$label\"")}").find(screen)?.groupValues?.get(1)

    fun textField(): String? = Regex("(?m)^(e\\d+) .* editable").find(screen)?.groupValues?.get(1)
}

class ModelCall(val name: String, val arguments: JsonObject)

fun call(name: String, vararg arguments: Pair<String, Any>) =
    ModelCall(
        name,
        JsonObject(arguments.associate { (key, value) -> key to if (value is Boolean) JsonPrimitive(value) else JsonPrimitive("$value") }),
    )

/** Stands in for DeepSeek: the same HTTP interface, but [decide] chooses the next action. */
class FakeTaskModel : AutoCloseable {
    @Volatile
    var decide: (ModelView) -> ModelCall = { call("finish", "status" to "failed", "summary" to "no script", "evidence" to "") }

    /** Answers with this HTTP error instead, if set. */
    @Volatile
    var error: Int? = null
    val views = CopyOnWriteArrayList<ModelView>()

    private val server =
        MockWebServer().apply {
            dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
                }
            start()
        }
    val address: String = "http://127.0.0.1:${server.port}/v1"

    private fun answer(request: RecordedRequest): MockResponse {
        error?.let { return MockResponse.Builder().code(it).body("{}").build() }
        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        val content = body["messages"]!!.jsonArray.last().jsonObject["content"]!!
        val parts = (content as? JsonArray)?.map { it.jsonObject }
        val image = parts?.firstNotNullOfOrNull { it["image_url"]?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull }
        val view =
            ModelView(
                text = parts?.firstNotNullOfOrNull { it["text"]?.jsonPrimitive?.contentOrNull } ?: content.jsonPrimitive.content,
                jpeg = image?.let { Base64.getDecoder().decode(it.substringAfter("base64,")) },
            )
        views += view
        val next = decide(view)
        val reply =
            buildJsonObject {
                putJsonArray("choices") {
                    addJsonObject {
                        put("finish_reason", "tool_calls")
                        putJsonObject("message") {
                            put("role", "assistant")
                            putJsonArray("tool_calls") {
                                addJsonObject {
                                    put("id", "call_${views.size}")
                                    put("type", "function")
                                    putJsonObject("function") {
                                        put("name", next.name)
                                        put("arguments", next.arguments.toString())
                                    }
                                }
                            }
                        }
                    }
                }
            }
        return MockResponse.Builder().addHeader("Content-Type", "application/json").body(reply.toString()).build()
    }

    override fun close() = server.close()
}
