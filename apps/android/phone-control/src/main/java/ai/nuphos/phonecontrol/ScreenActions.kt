package ai.nuphos.phonecontrol

import android.accessibilityservice.InputMethod
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.graphics.Region
import android.os.Bundle
import android.text.InputType
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT
import android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
import android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS
import android.view.accessibility.AccessibilityNodeInfo.ACTION_PASTE
import android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT
import android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.delay

// Text entry adapted from DSH-Android core/capability/TextInput.kt (Apache-2.0).
// Only a confirmed unchanged field may receive a second write.
class ScreenActions(
    private val context: Context,
    private val displayId: Int = Display.DEFAULT_DISPLAY,
    private val activeRoot: () -> AccessibilityNodeInfo?,
) {
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    fun requireUnlocked() = requirePhoneUnlocked(context)

    fun root(): AccessibilityNodeInfo? {
        requireUnlocked()
        return activeRoot()
    }

    fun requireCurrent(node: AccessibilityNodeInfo) {
        check(root()?.windowId == node.windowId && node.refresh() && node.isVisibleToUser && node.isEnabled) {
            "Element is no longer available"
        }
        if (displayId != Display.DEFAULT_DISPLAY) {
            check(node.window?.displayId == displayId) { "stale_target" }
        }
    }

    fun click(node: AccessibilityNodeInfo) {
        requireCurrent(node)
        check(node.performAction(ACTION_CLICK)) { "Click rejected" }
    }

    internal fun focusedField(): AccessibilityNodeInfo? = root()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        ?.takeIf { it.isFocused && it.isEditable && !isProtectedField(it) && it.isEnabled && it.isVisibleToUser }

    private fun inputMethod(field: AccessibilityNodeInfo): InputMethod? {
        // The service-wide input connection is for the user's display only.
        if (displayId != Display.DEFAULT_DISPLAY || field != focusedField()) return null
        val method = (context as? PhoneAccessibilityService)?.inputMethod ?: return null
        val editor = method.currentInputEditorInfo ?: return null
        return method.takeIf { editor.packageName == field.packageName?.toString() && !passwordEditor(editor.inputType) }
    }

    internal fun pressImeAction(field: AccessibilityNodeInfo, search: Boolean): Boolean {
        readField(field)
        val method = inputMethod(field)
        val connection = method?.currentInputConnection
        if (!search && field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return true
        if (connection == null) {
            return search && field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        val declared = (method.currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val action = when {
            search -> EditorInfo.IME_ACTION_SEARCH
            declared == EditorInfo.IME_ACTION_UNSPECIFIED || declared == EditorInfo.IME_ACTION_NONE -> EditorInfo.IME_ACTION_DONE
            else -> declared
        }
        connection.performEditorAction(action)
        return true
    }

    internal fun windowArea(page: PhoneScreen): ScreenArea? {
        val window = pageWindow(page) ?: return null
        val rect = Rect().also(window::getBoundsInScreen)
        if (rect.isEmpty) return null
        return ScreenArea(rect.left, rect.top, rect.width(), rect.height())
    }

    internal fun canTap(page: PhoneScreen, x: Int, y: Int): Boolean {
        val window = pageWindow(page) ?: return false
        val region = Region().also(window::getRegionInScreen)
        if (!region.contains(x, y)) return false
        val windows = (context as? PhoneAccessibilityService)?.windowsOnAllDisplays?.get(displayId) ?: return false
        return windows.none { above ->
            above.layer > window.layer && Region().also(above::getRegionInScreen).contains(x, y)
        }
    }

    private fun pageWindow(page: PhoneScreen): AccessibilityWindowInfo? = root()
        ?.takeIf { it.windowId == page.window && it.packageName?.toString() == page.app }?.window
        ?.takeIf { it.displayId == displayId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }

    private fun readField(field: AccessibilityNodeInfo): String {
        requireCurrent(field)
        check(field.isFocused && field.isEditable && !isProtectedField(field)) {
            "Input field unavailable"
        }
        return if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
    }

    internal suspend fun deleteBackward(field: AccessibilityNodeInfo): Boolean {
        val original = readField(field)
        val start = field.textSelectionStart
        val end = field.textSelectionEnd
        if (start !in 0..original.length || end !in 0..original.length || (start == 0 && end == 0)) return false
        val from = if (start == end) original.offsetByCodePoints(start, -1) else minOf(start, end)
        replaceText(field, original.removeRange(from, maxOf(start, end)))
        selectText(field, from, from)
        return true
    }

    suspend fun replaceText(field: AccessibilityNodeInfo, text: String, append: Boolean = false) {
        requireCurrent(field)
        if (!field.isFocused) field.performAction(ACTION_FOCUS)
        val before = readField(field)
        val expected = if (append) before + text else text
        if (before == expected) return
        field.performAction(ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, expected)
        })
        // Editors may publish the text after the action returns.
        if (awaitText(field, before, expected)) return
        // Android's clipboard is shared by the phone's displays.
        check(displayId == Display.DEFAULT_DISPLAY) { "virtual_text_rejected" }

        // A paste must replace the entire original text, never append to it.
        if (before.isNotEmpty()) check(selectText(field, 0, before.length)) { "Cannot select original text" }
        requireSelection(field, before)
        inputMethod(field)?.currentInputConnection?.let { connection ->
            connection.commitText(expected, 1, null)
            if (awaitText(field, before, expected)) return
            // An editor can move the cursor while leaving the original text unchanged.
            if (before.isNotEmpty()) check(selectText(field, 0, before.length)) { "Cannot select original text" }
        }
        val saved = clipboard.primaryClip
        val clip = ClipData.newPlainText("Nuphos Phone Control", expected)
        requireSelection(field, before)
        clipboard.setPrimaryClip(clip)
        try {
            check(field.performAction(ACTION_PASTE)) { "Paste rejected" }
            check(awaitText(field, before, expected)) { "Cannot verify paste; result unknown" }
        } finally {
            val current = clipboard.primaryClip
            if (current?.description?.label == clip.description.label && current.getItemAt(0).text == expected) {
                if (saved != null) clipboard.setPrimaryClip(saved) else clipboard.clearPrimaryClip()
            }
        }
    }

    private fun selectText(field: AccessibilityNodeInfo, start: Int, end: Int): Boolean =
        field.performAction(ACTION_SET_SELECTION, Bundle().apply {
            putInt(ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(ACTION_ARGUMENT_SELECTION_END_INT, end)
        })

    private fun requireSelection(field: AccessibilityNodeInfo, before: String) {
        check(readField(field) == before) { "Input changed; result unknown" }
        check(before.isEmpty() || (field.textSelectionStart == 0 && field.textSelectionEnd == before.length)) {
            "Cannot verify selection"
        }
    }

    private suspend fun awaitText(field: AccessibilityNodeInfo, before: String, expected: String): Boolean {
        repeat(4) {
            delay(150)
            val current = readField(field)
            if (current == expected) return true
            check(current == before) { "Text changed partially; result unknown" }
        }
        return false
    }
}

internal fun isProtectedField(node: AccessibilityNodeInfo) = node.isPassword || passwordEditor(node.inputType)

private fun passwordEditor(inputType: Int): Boolean {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        else -> false
    }
}

internal fun requirePhoneUnlocked(context: Context) {
    check(!context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) { "Device locked" }
}
