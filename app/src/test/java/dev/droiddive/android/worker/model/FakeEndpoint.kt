package dev.droiddive.android.worker.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.util.concurrent.CopyOnWriteArrayList

/** A local chat-completions server. [answer] gets each parsed request body. */
class FakeEndpoint(private val answer: (JsonObject) -> MockResponse) : AutoCloseable {
    class Seen(val request: RecordedRequest, val body: JsonObject)

    val seen = CopyOnWriteArrayList<Seen>()
    private val server =
        MockWebServer().apply {
            dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
                        seen += Seen(request, body)
                        return answer(body)
                    }
                }
            start()
        }
    val url: String = "http://127.0.0.1:${server.port}/v1"

    fun form(model: String = "m") = EndpointForm(EndpointPreset.CUSTOM, customUrl = url, model = model)

    fun endpoint(form: EndpointForm = form()): Endpoint =
        (EndpointRules.resolve(form, allowLocalHttp = true) as EndpointResult.Valid).endpoint

    override fun close() = server.close()

    companion object {
        fun reply(code: Int, body: String, vararg headers: Pair<String, String>): MockResponse =
            MockResponse.Builder().code(code).body(body).apply { headers.forEach { addHeader(it.first, it.second) } }.build()

        fun text(content: String) = message("\"content\":${JsonPrimitive(content)}")

        fun tap(id: String = "e2", extra: String = "", usage: String = "{}") =
            message("\"tool_calls\":[${call("tap", "{\"element_id\":\"$id\"}")}]$extra", usage)

        fun call(name: String, arguments: String) =
            "{\"id\":\"c\",\"type\":\"function\",\"function\":{\"name\":\"$name\",\"arguments\":${JsonPrimitive(arguments)}}}"

        fun message(fields: String, usage: String = "{}", finish: String = "stop") =
            reply(200, "{\"choices\":[{\"finish_reason\":\"$finish\",\"message\":{\"role\":\"assistant\",$fields}}],\"usage\":$usage}")
    }
}

val JsonObject.hasTools: Boolean get() = "tools" in this
val JsonObject.hasImage: Boolean get() = "image_url" in toString()
val JsonObject.effort: String? get() = (this["reasoning_effort"] as? JsonPrimitive)?.content
val JsonObject.toolChoice: String? get() = (this["tool_choice"] as? JsonPrimitive)?.content
