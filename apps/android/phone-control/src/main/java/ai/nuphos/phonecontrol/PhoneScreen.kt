package ai.nuphos.phonecontrol

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject

internal class PhoneScreen(
    val app: String,
    val window: Int,
    val elements: Map<String, Element>,
    val nodes: Map<String, AccessibilityNodeInfo>,
) {
    fun changedFrom(before: PhoneScreen) =
        app != before.app || window != before.window || elements != before.elements

    fun json(before: PhoneScreen? = null): JSONObject {
        val page = JSONObject().put("package", app).put("window", window)
        val entries = JSONArray()
        for ((id, item) in elements) {
            if (before?.elements?.get(id) == item) continue
            entries.put(JSONObject().apply {
                put("id", id)
                put("type", item.type)
                if (item.resource.isNotEmpty()) put("resource", item.resource)
                if (item.text.isNotEmpty()) put("text", item.text.take(1024))
                if (item.description.isNotEmpty()) put("description", item.description.take(512))
                put("x", item.x)
                put("y", item.y)
                if (item.editable) put("editable", true)
                if (item.clickable) put("clickable", true)
                if (item.scrollable) put("scrollable", true)
                if (!item.enabled) put("enabled", false)
                if (item.checked != null) put("checked", item.checked)
                if (item.selected) put("selected", true)
            })
        }
        if (before != null) {
            page.put("changed", changedFrom(before))
            page.put("removed", JSONArray(before.elements.keys - elements.keys))
        }
        return page.put("nodes", entries)
    }
}

internal suspend fun capture(root: AccessibilityNodeInfo, ids: StableIds): PhoneScreen {
    val nodes = mutableListOf<AccessibilityNodeInfo>()
    val elements = mutableListOf<Element>()
    val bounds = Rect()
    var visited = 0
    suspend fun visit(node: AccessibilityNodeInfo, depth: Int) {
        if (++visited % 16 == 0) yield()
        if (node.isPassword) return
        if (node.isVisibleToUser) {
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (node.isClickable || node.isEditable || node.isScrollable || text.isNotBlank() || desc.isNotBlank()) {
                node.getBoundsInScreen(bounds)
                elements.add(Element(
                    node.className.toString().substringAfterLast('.'), node.viewIdResourceName.orEmpty(),
                    text, desc, bounds.centerX(), bounds.centerY(), node.isEditable, node.isClickable,
                    node.isScrollable, node.isEnabled, if (node.isCheckable) node.isChecked else null, node.isSelected
                ))
                nodes.add(node)
            }
        }
        if (depth >= 50) return
        for (i in 0 until node.childCount) {
            if (visited >= 1200 || nodes.size >= 300) break
            node.getChild(i)?.let { visit(it, depth + 1) }
        }
    }
    visit(root, 0)
    val app = root.packageName.toString()
    val assigned = ids.assign("$app/${root.windowId}", elements)
    return PhoneScreen(app, root.windowId, assigned, assigned.keys.zip(nodes).toMap())
}
