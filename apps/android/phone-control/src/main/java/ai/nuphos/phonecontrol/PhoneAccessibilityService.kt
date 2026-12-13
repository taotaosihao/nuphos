package ai.nuphos.phonecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class PhoneAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        connected = this
    }

    internal fun rootOn(displayId: Int): AccessibilityNodeInfo? {
        check(connected === this) { "accessibility_off" }
        // Reading a field can update it before the cached tree sees the change.
        clearCache()
        if (displayId == Display.DEFAULT_DISPLAY) {
            return rootInActiveWindow?.takeIf { it.window?.displayId == displayId }
        }
        // Display-scoped window lookup adapted from DSH-Android's DshAccessibilityService (Apache-2.0).
        return windowsOnAllDisplays[displayId]?.firstOrNull {
            it.displayId == displayId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                (it.isActive || it.isFocused)
        }?.root
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (connected === this) connected = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (connected === this) connected = null
        super.onDestroy()
    }

    override fun onInterrupt() = Unit
    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit

    companion object {
        @Volatile
        var connected: PhoneAccessibilityService? = null
            private set
    }
}
