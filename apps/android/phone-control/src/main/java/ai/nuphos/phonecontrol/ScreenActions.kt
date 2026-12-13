package ai.nuphos.phonecontrol

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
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

    private fun readField(field: AccessibilityNodeInfo): String {
        requireCurrent(field)
        check(field.isFocused && field.isEditable && !field.isPassword) { "Input field unavailable" }
        return if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
    }

    suspend fun replaceText(field: AccessibilityNodeInfo, text: String) {
        requireCurrent(field)
        if (!field.isFocused) field.performAction(ACTION_FOCUS)
        val before = readField(field)
        if (before == text) return
        field.performAction(ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        })
        // Editors may publish the text after the action returns.
        repeat(4) {
            delay(150)
            val current = readField(field)
            if (current == text) return
            check(current == before) { "Text changed partially; result unknown" }
        }
        // Android's clipboard is shared by the phone's displays.
        check(displayId == Display.DEFAULT_DISPLAY) { "virtual_text_rejected" }

        // A paste must replace the entire original text, never append to it.
        if (before.isNotEmpty()) {
            check(field.performAction(ACTION_SET_SELECTION, Bundle().apply {
                putInt(ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(ACTION_ARGUMENT_SELECTION_END_INT, before.length)
            })) { "Cannot select original text" }
        }
        val saved = clipboard.primaryClip
        val clip = ClipData.newPlainText("Nuphos Phone Control", text)
        check(readField(field) == before) { "Input changed; result unknown" }
        check(before.isEmpty() || (field.textSelectionStart == 0 && field.textSelectionEnd == before.length)) {
            "Cannot verify selection"
        }
        clipboard.setPrimaryClip(clip)
        try {
            check(field.performAction(ACTION_PASTE)) { "Paste rejected" }
            repeat(4) {
                delay(150)
                if (readField(field) == text) return
            }
            error("Cannot verify paste; result unknown")
        } finally {
            val current = clipboard.primaryClip
            if (current?.description?.label == clip.description.label && current.getItemAt(0).text == text) {
                if (saved != null) clipboard.setPrimaryClip(saved) else clipboard.clearPrimaryClip()
            }
        }
    }
}

internal fun requirePhoneUnlocked(context: Context) {
    check(!context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) { "Device locked" }
}
