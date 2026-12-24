package dev.droiddive.android.control

import kotlin.math.abs

/**
 * How to recognise an element again after the screen may have moved. [peerContexts] lists the
 * surrounding text of every element with the same [identity], in screen order, and [ordinal] is
 * this element's place in that list.
 */
data class ElementSignature(
    val identity: Identity,
    val context: String?,
    val peerContexts: List<String?>,
    val ordinal: Int,
    val bounds: NormalizedBounds,
    /** Title of the screen it was on, so the same button on another screen is not accepted. */
    val title: String?,
) {
    data class Identity(
        val windowId: Int,
        val packageName: String?,
        val className: String?,
        val viewId: String?,
        val label: String?,
    )
}

sealed interface ElementMatch {
    data class Found(val index: Int) : ElementMatch
    data object Gone : ElementMatch
    data object Ambiguous : ElementMatch
}

/**
 * Finds an observed element on the current screen, and refuses rather than guesses. Window, title
 * and surrounding text must all be unchanged: "Delete" next to another question, or "Send" in
 * another chat, is a different button. The cost is a refusal when only a clock or counter beside
 * the element changed; looking again fixes that, and a coordinate tap covers constant change.
 */
object ElementMatcher {
    /** Largest edge shift, in 0..1000 units, still treated as "the same place". */
    const val SAME_PLACE_UNITS = 20

    fun find(target: ElementSignature, now: UiSnapshot): ElementMatch {
        val peers = now.peers(target.identity)
        if (peers.isEmpty() || now.title(target.identity.windowId) != target.title) return ElementMatch.Gone
        val contexts = peers.map { now.context(it) }
        val sameContext = peers.indices.filter { contexts[it] == target.context }

        // Without a label or view id, class alone proves little: demand same surroundings and place.
        if (target.identity.label == null && target.identity.viewId == null) {
            val here = sameContext.filter { samePlace(target.bounds, now.bounds(peers[it])) }
            return when (here.size) {
                0 -> ElementMatch.Gone
                1 -> ElementMatch.Found(peers[here[0]])
                else -> ElementMatch.Ambiguous
            }
        }

        val contextWasUnique = target.peerContexts.count { it == target.context } == 1
        if (contextWasUnique) {
            return when (sameContext.size) {
                0 -> ElementMatch.Gone
                1 -> ElementMatch.Found(peers[sameContext[0]])
                else -> ElementMatch.Ambiguous
            }
        }

        // Identical twins: accept only if the whole group is unchanged and this one did not move.
        // An equal list alone is not enough, since scrolling by one row can produce it too.
        val index = peers.getOrNull(target.ordinal)
        if (contexts == target.peerContexts && index != null && samePlace(target.bounds, now.bounds(index))) {
            return ElementMatch.Found(index)
        }
        return ElementMatch.Ambiguous
    }

    private fun samePlace(a: NormalizedBounds, b: NormalizedBounds): Boolean =
        abs(a.left - b.left) <= SAME_PLACE_UNITS &&
            abs(a.top - b.top) <= SAME_PLACE_UNITS &&
            abs(a.right - b.right) <= SAME_PLACE_UNITS &&
            abs(a.bottom - b.bottom) <= SAME_PLACE_UNITS
}

/** Remembers the last few observations so element ids can be resolved. Thread-safe. */
class ObservationStore(private val capacity: Int = 4) {
    private var counter = 0L
    private val entries = LinkedHashMap<String, Map<String, ElementSignature>>()

    @Synchronized
    fun add(elements: Map<String, ElementSignature>): String {
        val id = "o${++counter}"
        entries[id] = elements
        while (entries.size > capacity) entries.remove(entries.keys.first())
        return id
    }

    /** Null when the observation is unknown or too old. */
    @Synchronized
    fun elements(observationId: String): Map<String, ElementSignature>? = entries[observationId.trim()]
}
