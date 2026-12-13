package ai.nuphos.phonecontrol

import kotlin.math.hypot

// Adapted from DSH-Android ScreenModel.kt (Apache-2.0). Never relocate a retired target.
internal data class Element(
    val type: String, val resource: String, val text: String, val description: String,
    val x: Int, val y: Int, val editable: Boolean, val clickable: Boolean,
    val scrollable: Boolean, val enabled: Boolean, val checked: Boolean?, val selected: Boolean,
) {
    fun sameTarget(other: Element) = type == other.type && resource == other.resource &&
        description == other.description && editable == other.editable && (editable || text == other.text)
}

internal class StableIds {
    // A manual restart must not reassign an old id to a different control.
    private val prefix = "e" + java.util.UUID.randomUUID().toString().take(8) + "-"
    private var next = 1
    private var window = ""
    private var previous = emptyMap<String, Element>()

    fun assign(current: String, elements: List<Element>): Map<String, Element> {
        val free = if (current == window) previous.toMutableMap() else mutableMapOf()
        val result = linkedMapOf<String, Element>()
        for (element in elements) {
            fun distance(other: Element) =
                hypot(element.x.toDouble() - other.x, element.y.toDouble() - other.y)
            val match = free.filterValues { element.sameTarget(it) && distance(it) <= 48 }
                .minByOrNull { distance(it.value) }
            val id = match?.key ?: "$prefix${next++}"
            free.remove(id)
            result[id] = element
        }
        window = current
        previous = result
        return result
    }
}

internal class ActionGuard {
    private var misses = 0
    val stopped get() = misses >= 3

    fun record(changed: Boolean) {
        misses = if (changed) 0 else misses + 1
    }
}
