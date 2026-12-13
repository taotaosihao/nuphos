package ai.nuphos.phonecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.os.BatteryManager
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import kotlin.coroutines.resume

internal class PhoneTools(private val display: PhoneDisplaySession) {
    private var ids = StableIds()
    private var guard = ActionGuard()
    private var needsRead = false

    private fun failure(reason: String) = JSONObject().put("error", reason)

    suspend fun call(request: JSONObject): JSONObject {
        val tool = request.optString("tool")
        val service = PhoneAccessibilityService.connected
        if (tool == "status") return JSONObject().put("accessibility", service != null)
            .put("screen", display.state.screen)
            .put("reason", display.state.refusal)
            .put("virtualPreview", display.previewAvailable && service != null)
            .put("unattendedUi", display.canRunUnattended && service != null)
        if (service == null) return failure("accessibility_off")
        if (display.state is PhoneDisplayState.Manual) return failure("manual_control")
        if (tool == "virtual_preview") return virtualPreview(service)
        if (PhoneConfirmation.pending.value != null) return failure("busy")
        val args = request.optJSONObject("arguments") ?: JSONObject()
        try {
            when (tool) {
                "battery", "file_read", "file_write", "notification_read", "notification_reply" -> {
                    requirePhoneUnlocked(service)
                    return when (tool) {
                        "battery" -> {
                            val battery = service.getSystemService(BatteryManager::class.java)
                            val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                            // Use the same status as charging events. Some ROMs delay isCharging().
                            val charging = service.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                                ?.phoneCharging()
                            JSONObject().put("percent", if (percent in 0..100) percent else JSONObject.NULL)
                                .put("charging", charging ?: JSONObject.NULL)
                        }
                        "file_read", "file_write" -> PhoneFiles.call(service, tool, args)
                        else -> PhoneNotifications.call(service, tool, args)
                    }
                }
            }
            val unattended = request.opt("unattended") == true
            return display.withScreen(unattended, reading = tool == "screen_read") { id ->
                val screen = ScreenActions(service, id) {
                    display.requireCurrent(id, unattended)
                    val expected = display.packageOn(id)
                    if (id == Display.DEFAULT_DISPLAY) service.rootOn(id)
                    else service.rootOn(id)?.takeIf { it.packageName?.toString() == expected }
                }
                screen.requireUnlocked()
                screenTool(service, screen, tool, args, id, unattended)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: JSONException) {
            return failure("invalid_arguments")
        } catch (e: RuntimeException) {
            return failure(if (e is IllegalStateException) e.message ?: "unavailable" else "invalid_arguments")
        }
    }

    private suspend fun virtualPreview(service: PhoneAccessibilityService): JSONObject = try {
        val image = display.capture()
        check(PhoneAccessibilityService.connected === service) { "accessibility_off" }
        phonePreviewImage(image)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: IllegalStateException) {
        failure(e.message ?: "virtual_preview_unavailable")
    }

    private suspend fun screenTool(
        service: PhoneAccessibilityService, screen: ScreenActions, tool: String, args: JSONObject,
        displayId: Int, unattended: Boolean,
    ): JSONObject {
        val virtual = displayId != Display.DEFAULT_DISPLAY
        try {
            if (tool == "screen_read") {
                if ((display.state as? PhoneDisplayState.Virtual)?.readRequired == true) {
                    ids = StableIds()
                    guard = ActionGuard()
                }
                val page = read(screen, displayId)
                needsRead = false
                display.readCompleted()
                return page.json()
            }
            if (needsRead) return failure("result_unknown")
            if (guard.stopped) return failure("no_progress")
            if (tool == "screenshot") {
                if (virtual) display.verifyTask(displayId)
                return phoneScreenshot(service, screen, args.getString("package"))
            }
            if (tool == "wait") {
                if (virtual) display.verifyTask(displayId)
                return waitFor(screen, args, virtual)
            }
            val emptyDisplay = virtual && tool == "app_start" && display.packageOn(displayId) == null
            val before = if (emptyDisplay) null else read(screen, displayId)
            val id = args.optString("id")
            val target = before?.nodes?.get(id)
            if (tool in listOf("click", "input", "scroll") && target == null) {
                guard.record(false)
                return checkNotNull(before).json().put("error", if (guard.stopped) "no_progress" else "stale_target")
            }
            when (tool) {
                "app_start" -> {
                    val targetPackage = args.getString("package")
                    if (virtual && targetPackage == service.packageName) return failure("virtual_display_app_in_use")
                    val intent = service.packageManager.getLaunchIntentForPackage(targetPackage)
                        ?: return failure("app_not_found")
                    if (virtual) {
                        val component = intent.component ?: return failure("app_not_found")
                        display.requireCurrent(displayId, unattended)
                        screen.requireUnlocked()
                        display.launch(displayId, component)
                        needsRead = true
                    } else {
                        needsRead = true
                        service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                "click" -> {
                    needsRead = true
                    screen.click(checkNotNull(target))
                }
                "input" -> {
                    val text = args.get("text") as? String ?: return failure("invalid_arguments")
                    require(checkNotNull(target).isEditable && !target.isPassword)
                    needsRead = true
                    screen.replaceText(target, text)
                }
                "scroll" -> {
                    val action = when (args.getString("direction")) {
                        "forward" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        "backward" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        else -> return failure("invalid_arguments")
                    }
                    screen.requireCurrent(checkNotNull(target))
                    require(target.isScrollable)
                    needsRead = true
                    check(target.performAction(action)) { "Scroll rejected" }
                }
                "swipe" -> {
                    val path = Path().apply {
                        moveTo(args.getInt("x1").toFloat(), args.getInt("y1").toFloat())
                        lineTo(args.getInt("x2").toFloat(), args.getInt("y2").toFloat())
                    }
                    val gesture = GestureDescription.Builder()
                        .setDisplayId(displayId)
                        .addStroke(GestureDescription.StrokeDescription(path, 0, 350)).build()
                    check(screen.root()?.windowId == checkNotNull(before).window) { "stale_target" }
                    needsRead = true
                    val completed = if (virtual) withContext(NonCancellable) { swipe(service, gesture) }
                    else swipe(service, gesture)
                    check(completed) { "Gesture interrupted" }
                }
                "back" -> {
                    check(screen.root()?.windowId == checkNotNull(before).window) { "stale_target" }
                    needsRead = true
                    if (virtual) display.back(displayId)
                    else check(service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) { "Back rejected" }
                }
                else -> return failure("unsupported_tool")
            }
            if (virtual && tool == "app_start") {
                // The task can be visible to Shizuku before accessibility publishes its window.
                // Only wait for that window. Never repeat the launch or read a different display.
                val deadline = SystemClock.elapsedRealtime() + 2500
                while (screen.root() == null && SystemClock.elapsedRealtime() < deadline) delay(100)
            } else {
                delay(if (tool == "app_start") 650 else 250)
            }
            val after = read(screen, displayId)
            needsRead = false
            val result = after.json(before)
            val launched = tool != "app_start" || after.app == args.optString("package")
            guard.record(launched && (before == null || after.changedFrom(before)))
            if (!launched) result.put("error", "app_not_foreground")
            if (guard.stopped) result.put("error", "no_progress")
            return result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: JSONException) {
            return failure("invalid_arguments")
        } catch (_: ActivityNotFoundException) {
            needsRead = false
            return failure("app_not_found")
        } catch (e: RuntimeException) {
            if (needsRead) {
                guard.record(false)
                return failure("result_unknown").put("reason", e.message)
            }
            return failure(if (e is IllegalStateException) e.message ?: "unavailable" else "invalid_arguments")
        }
    }

    private suspend fun read(screen: ScreenActions, displayId: Int): PhoneScreen {
        val virtual = displayId != Display.DEFAULT_DISPLAY
        if (virtual) display.verifyTask(displayId)
        val root = checkNotNull(screen.root()) { "window_unavailable" }
        val page = capture(root, ids)
        if (virtual) check(screen.root()?.windowId == page.window) { "stale_target" }
        return page
    }

    private suspend fun waitFor(screen: ScreenActions, args: JSONObject, virtual: Boolean): JSONObject {
        val text = args.optString("text")
        val resource = args.optString("resource")
        require(text.isNotBlank() || resource.isNotBlank())
        val deadline = SystemClock.elapsedRealtime() + args.optLong("timeoutMs", 5000).coerceIn(100, 30000)
        do {
            val root = screen.root()
            if (root != null) {
                val page = capture(root, ids)
                val match = page.elements.entries.firstOrNull { (_, node) ->
                    (text.isEmpty() || node.text.contains(text) || node.description.contains(text)) &&
                        (resource.isEmpty() || node.resource == resource)
                }
                if (match != null) {
                    if (virtual) check(screen.root()?.windowId == page.window) { "stale_target" }
                    return page.json().put("match", match.key)
                }
            }
            delay(150)
        } while (SystemClock.elapsedRealtime() < deadline)
        return failure("timeout")
    }

    private suspend fun swipe(service: AccessibilityService, gesture: GestureDescription): Boolean =
        withTimeoutOrNull(2000) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) = continuation.resume(true)
                    override fun onCancelled(gestureDescription: GestureDescription) = continuation.resume(false)
                }
                if (!service.dispatchGesture(gesture, callback, null)) continuation.resume(false)
            }
        } ?: false
}
