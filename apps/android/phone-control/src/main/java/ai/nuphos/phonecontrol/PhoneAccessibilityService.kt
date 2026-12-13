package ai.nuphos.phonecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class PhoneAccessibilityService : AccessibilityService() {
    private var ball: ScreenBall? = null

    internal fun updateBall() {
        ball?.close()
        ball = null
        if (PhoneControlHost.screenBallEnabled(this)) {
            val next = ScreenBall(this)
            next.show()
            ball = next
            next.foreground(appVisible)
        }
    }

    override fun onServiceConnected() {
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        connected = this
        updateBall()
        PhoneControlHost.ensureRunningIfEnabled(this)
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
        ball?.close()
        ball = null
        if (connected === this) {
            connected = null
            PhoneEvents.appWindowUnavailable()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        ball?.close()
        ball = null
        if (connected === this) {
            connected = null
            PhoneEvents.appWindowUnavailable()
        }
        super.onDestroy()
    }

    override fun onInterrupt() = Unit
    override fun onAccessibilityEvent(event: AccessibilityEvent) = PhoneEvents.appWindowChanged(this, event)

    companion object {
        private var appVisible = false

        fun appVisibilityChanged(visible: Boolean) {
            appVisible = visible
            connected?.ball?.foreground(visible)
        }

        @Volatile
        var connected: PhoneAccessibilityService? = null
            private set
    }
}
