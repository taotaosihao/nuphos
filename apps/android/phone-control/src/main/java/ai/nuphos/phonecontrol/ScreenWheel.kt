package ai.nuphos.phonecontrol

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import org.json.JSONObject

internal fun isWheel(node: AccessibilityNodeInfo) =
    node.className?.toString()?.substringAfterLast('.') == "NumberPicker"

internal fun wheelNumber(text: String): Long? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    val digits = trimmed.map { ch -> if (ch == '−') '-' else ch.digitToIntOrNull()?.digitToChar() ?: ch }
    return digits.joinToString("").toLongOrNull()
}

internal fun findWheel(target: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    var node: AccessibilityNodeInfo? = target
    repeat(6) {
        val current = node ?: return null
        if (isWheel(current)) return current
        node = current.parent
    }
    return null
}

private fun wheelValue(wheel: AccessibilityNodeInfo): String? {
    if (!wheel.refresh()) return null
    fun label(node: AccessibilityNodeInfo) = node.text?.toString()?.trim()?.takeIf(String::isNotEmpty)
        ?: node.contentDescription?.toString()?.trim()?.takeIf(String::isNotEmpty)
    for (index in 0 until wheel.childCount) {
        val child = wheel.getChild(index) ?: continue
        if (child.isVisibleToUser && !isProtectedField(child) && (child.isEditable || child.isSelected)) {
            label(child)?.let { return it }
        }
    }
    return label(wheel)
}

internal suspend fun ScreenActions.setWheel(
    wheel: AccessibilityNodeInfo, requested: String, beforeAction: () -> Unit,
): JSONObject {
    requireCurrent(wheel)
    val previous = wheelValue(wheel) ?: return JSONObject().put("error", "wheel_unreadable")
    val wanted = wheelNumber(requested)
    val from = wheelNumber(previous)
    var forward = wanted == null || from == null || wanted >= from
    var reversed = false
    var value = previous
    var steps = 0
    val seen = mutableSetOf(previous)
    val deadline = SystemClock.elapsedRealtime() + 12_000
    fun result(error: String? = null) = JSONObject().put("value", value).put("previous", previous)
        .put("steps", steps).apply { if (error != null) put("error", error) }

    while (steps < 60 && SystemClock.elapsedRealtime() < deadline) {
        if (value == requested || (wanted != null && wheelNumber(value) == wanted)) return result()
        requireCurrent(wheel)
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (wheel.actionList.none { it.id == action }) {
            if (reversed) return result("wheel_at_end")
            reversed = true
            forward = !forward
            seen.clear()
            continue
        }
        beforeAction()
        steps++
        val accepted = wheel.performAction(action)
        var next = value
        if (accepted) {
            for (attempt in 1..5) {
                delay(100)
                requireCurrent(wheel)
                next = wheelValue(wheel) ?: return result("wheel_unreadable")
                if (next != value) break
            }
        }
        if (next == value || !seen.add(next)) {
            if (reversed) return result(if (steps == 2 && value == previous) "wheel_not_moving" else "wheel_at_end")
            reversed = true
            forward = !forward
            seen.clear()
            seen.add(next)
        }
        value = next
    }
    return if (value == requested || (wanted != null && wheelNumber(value) == wanted)) result()
    else result("wheel_not_reached")
}
