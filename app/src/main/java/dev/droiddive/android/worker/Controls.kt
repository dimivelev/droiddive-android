package dev.droiddive.android.worker

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** The control list of one observation, read from get_ui_tree data. */
class Controls(json: JsonObject?) {
    class Item(val id: String, val center: Pair<Int, Int>?, val texts: List<String>, val line: String, val editable: Boolean)

    val items: List<Item> = (json?.get("nodes") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::item) }
    val truncated: Boolean = json?.flag("truncated") ?: false
    val app: String? = json?.text("package")

    /** The same for two looks at one screen, although a counter, a time or a draft in a field changed. */
    val outline: String = items.joinToString("\n") { if (it.editable) "field" else outline(it.texts.joinToString(" ")) }

    operator fun get(id: String): Item? = items.firstOrNull { it.id == id }

    /** True when [quote] is really on the screen. Spaces and case do not matter. */
    fun shows(quote: String): Boolean {
        val wanted = normalize(quote)
        return wanted.length >= MIN_QUOTE && items.any { item -> item.texts.any { wanted in normalize(it) } }
    }

    private fun item(node: JsonObject): Item? {
        val id = node.text("id") ?: return null
        val text = node.text("text")
        val description = node.text("desc")
        val center = (node["center"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }?.takeIf { it.size == 2 }
        val line = buildString {
            append(id).append(' ').append(node.text("cls")?.substringAfterLast('.') ?: "View")
            // Quoted as JSON strings, so that text on the screen cannot imitate another line.
            if (text != null) append(' ').append(JsonPrimitive(text))
            if (description != null && description != text) append(" desc=").append(JsonPrimitive(description))
            if (center != null) append(" at ").append(center[0]).append(',').append(center[1])
            for (state in STATES) if (node.flag(state) == true) append(' ').append(state)
            if (node.flag("enabled") == false) append(" disabled")
            node.text("window")?.takeIf { it != "app" }?.let { append(" in ").append(it) }
        }
        return Item(id, center?.let { it[0] to it[1] }, listOfNotNull(text, description), line, node.flag("editable") == true)
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.flag(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

    private fun normalize(text: String): String = text.lowercase().replace(SPACES, " ").trim()

    companion object {
        /** [text] without numbers and their units, such as "3 min" or "12 likes". */
        fun outline(text: String): String = text.replace(NUMBERS, "#")

        private const val MIN_QUOTE = 2
        private val NUMBERS = Regex("\\d[\\d.,:]*\\s?\\p{L}*")
        private val STATES = listOf("clickable", "editable", "scrollable", "focused", "checked")
        private val SPACES = Regex("\\s+")
    }
}
