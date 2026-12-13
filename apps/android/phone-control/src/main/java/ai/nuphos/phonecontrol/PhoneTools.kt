package ai.nuphos.phonecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

internal class PhoneTools(private val display: PhoneDisplaySession) {
    private var ids = StableIds()
    private val ocrIds = StableIds("t", 12.0)
    private var publishedOcr: PhoneScreen? = null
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
        val unattended = request.opt("unattended") == true
        try {
            if (PhoneExtras.handles(tool)) {
                requirePhoneUnlocked(service)
                return PhoneExtras.call(service, tool, args, unattended = unattended,
                    virtual = display.state is PhoneDisplayState.Virtual)
            }
            if (tool.startsWith("file_") || tool.startsWith("archive_")) {
                requirePhoneUnlocked(service)
                return PhoneFiles.call(service, tool, args)
            }
            when (tool) {
                "battery", "app_list", "app_info", "notification_read", "notification_reply" -> {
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
                        "app_list" -> PhoneApps.list(service, args)
                        "app_info" -> PhoneApps.info(service, args)
                        else -> PhoneNotifications.call(service, tool, args)
                    }
                }
            }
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
                    rememberOcr(null)
                }
                val ocr = booleanArgument(args, "ocr")
                val tree = read(screen, displayId)
                val page = readOcr(service, screen, tree, displayId, ocr)
                rememberOcr(page)
                needsRead = false
                display.readCompleted()
                return PhoneExperience.annotate(service, page.app, page.json())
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
            val mainIntent = tool in setOf("app_open_link", "app_send_intent", "share_to_app")
            if (virtual && mainIntent) return failure("virtual_intent_unsupported")
            val key = if (tool == "back") "back" else if (tool == "screen_key") args.getString("key") else null
            if (key != null && key !in editorKeys && key !in globalKeys) return failure("invalid_arguments")
            if (virtual && key != null && key !in editorKeys && key != "back") return failure("virtual_key_unsupported")
            val emptyDisplay = virtual && tool == "app_start" && display.packageOn(displayId) == null
            val tree = if (emptyDisplay) null else read(screen, displayId)
            val id = args.opt("id")?.let { it as? String ?: error("invalid_arguments") }
            val oldOcr = tree?.let { now -> publishedOcr?.takeIf(now::sameWindow) }
            val ocrClick = tool == "click" && id != null && oldOcr?.elements?.get(id)?.ocr == true
            val before = when {
                ocrClick -> readOcr(service, screen, checkNotNull(tree), displayId, option = true)
                oldOcr != null -> tree.withOcr(oldOcr.elements.filterValues { it.ocr }, oldOcr.ocrStatus)
                else -> tree
            }
            val target = id?.let { before?.nodes?.get(it) }
            val line = if (ocrClick) before?.elements?.get(id)?.takeIf { it.ocr } else null
            val needsTarget = tool in setOf("click", "scroll", "screen_set_wheel") || (tool == "input" && id != null)
            if (needsTarget && target == null && line == null) {
                val page = if (ocrClick) checkNotNull(before) else readOcr(service, screen, checkNotNull(tree), displayId)
                return staleTarget(page)
            }
            var detail: JSONObject? = null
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
                "app_open_link", "app_send_intent", "share_to_app" -> {
                    val share = if (tool == "share_to_app") PhoneApps.share(service, args)
                        ?: return failure("user_declined") else null
                    try {
                        val intent = share?.intent ?: PhoneApps.publicIntent(tool, args)
                        coroutineContext.ensureActive()
                        display.requireCurrent(displayId, unattended)
                        check(PhoneAccessibilityService.connected === service) { "accessibility_off" }
                        screen.requireUnlocked()
                        needsRead = true
                        service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) {
                        share?.discard()
                        throw e
                    }
                    detail = JSONObject().put("submitted", true)
                }
                "click" -> {
                    if (line != null) {
                        val page = checkNotNull(before)
                        if (!screen.canTap(page, line.x, line.y)) {
                            rememberOcr(null)
                            return staleTarget(checkNotNull(tree))
                        }
                        needsRead = true
                        dispatch(service, displayId, Path().apply { moveTo(line.x.toFloat(), line.y.toFloat()) }, 55)
                    } else {
                        needsRead = true
                        screen.click(checkNotNull(target))
                    }
                }
                "input" -> {
                    val text = args.get("text") as? String ?: return failure("invalid_arguments")
                    val append = flag(args, "append")
                    val submit = flag(args, "submit")
                    val field = target ?: screen.focusedField() ?: return failure("no_focused_input")
                    require(field.isEditable && !isProtectedField(field))
                    if (id == null && screen.focusedField() != field) return failure("no_focused_input")
                    needsRead = true
                    screen.replaceText(field, text, append)
                    if (submit) {
                        val submitted = screen.pressImeAction(field, search = false)
                        detail = JSONObject().put("submitted", submitted)
                        if (!submitted) detail.put("error", "ime_action_unavailable")
                    }
                }
                "screen_set_wheel" -> {
                    val value = (args.get("value") as? String)?.trim() ?: return failure("invalid_arguments")
                    require(value.isNotEmpty() && value.length <= 256)
                    val wheel = checkNotNull(target).let(::findWheel) ?: return failure("wheel_unavailable")
                    detail = screen.setWheel(wheel, value) { needsRead = true }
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
                    val duration = args.opt("durationMs")?.let { (it as? Number)?.toLong() ?: error("invalid_arguments") }
                        ?.coerceIn(50L, 5_000L) ?: 350L
                    val path = Path().apply {
                        moveTo(args.getInt("x1").toFloat(), args.getInt("y1").toFloat())
                        lineTo(args.getInt("x2").toFloat(), args.getInt("y2").toFloat())
                    }
                    check(screen.root()?.windowId == checkNotNull(before).window) { "stale_target" }
                    needsRead = true
                    dispatch(service, displayId, path, duration)
                }
                "back", "screen_key" -> {
                    val pressed = checkNotNull(key)
                    if (pressed in editorKeys) {
                        val field = screen.focusedField() ?: return failure("no_focused_input")
                        needsRead = true
                        val accepted = if (pressed == "delete") screen.deleteBackward(field)
                        else screen.pressImeAction(field, search = pressed == "search")
                        detail = JSONObject().put("submitted", accepted)
                        if (!accepted) detail.put("error", if (pressed == "delete") "delete_unavailable" else "ime_action_unavailable")
                    } else {
                        check(screen.root()?.windowId == checkNotNull(before).window) { "stale_target" }
                        needsRead = true
                        if (virtual) display.back(displayId)
                        else check(service.performGlobalAction(globalKeys.getValue(pressed))) { "key_rejected" }
                        if (pressed == "lock_screen") return JSONObject().put("submitted", true)
                    }
                }
                else -> return failure("unsupported_tool")
            }
            if (virtual && tool == "app_start") {
                // The task can be visible to Shizuku before accessibility publishes its window.
                // Only wait for that window. Never repeat the launch or read a different display.
                val deadline = SystemClock.elapsedRealtime() + 2500
                while (screen.root() == null && SystemClock.elapsedRealtime() < deadline) delay(100)
            } else {
                delay(if (tool == "app_start" || mainIntent) 650 else 250)
            }
            val after = readOcr(service, screen, read(screen, displayId), displayId)
            rememberOcr(after)
            needsRead = false
            val result = after.json(before)
            if (detail != null) for (name in detail.keys()) result.put(name, detail.get(name))
            val launched = tool != "app_start" || after.app == args.optString("package")
            val progressed = launched && (before == null || after.madeProgressFrom(before))
            guard.record(progressed)
            // Let the current turn compose a reviewed app_note without persisting taps or field values.
            if (progressed && tool == "click" && before != null && before.app == after.app && id != null) {
                before.elements[id]?.resource?.takeIf { it.isNotBlank() }?.let { result.put("usedResource", it) }
            }
            if (before?.app != after.app) PhoneExperience.annotate(service, after.app, result)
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

    private fun staleTarget(page: PhoneScreen): JSONObject {
        rememberOcr(page)
        guard.record(false)
        return page.json().put("error", if (guard.stopped) "no_progress" else "stale_target")
    }

    private fun rememberOcr(page: PhoneScreen?) {
        publishedOcr = page?.takeIf { it.elements.values.any(Element::ocr) }
        if (publishedOcr == null) ocrIds.assign("", emptyList())
    }

    private suspend fun readOcr(
        service: PhoneAccessibilityService, screen: ScreenActions, page: PhoneScreen,
        displayId: Int, option: Boolean? = null,
    ): PhoneScreen {
        val virtual = displayId != Display.DEFAULT_DISPLAY
        if (!needsScreenOcr(page.elements.values, option)) return page
        if (Build.VERSION.SDK_INT < 34) return page.withOcr(emptyMap(), "requires_android_14")
        if (page.hasPassword) return page.withOcr(emptyMap(), "password_field")
        val area = screen.windowArea(page) ?: return page.withOcr(emptyMap(), "unavailable")
        val recognized = try {
            windowJpeg(service, page.window)?.let { recognizeScreenLines(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        } ?: return page.withOcr(emptyMap(), "unavailable")
        if (virtual) display.verifyTask(displayId)
        check(screen.windowArea(page) == area) { "stale_target" }
        if (area.imagePoint(0, 0, recognized.width, recognized.height) == null) {
            return page.withOcr(emptyMap(), "unavailable")
        }
        val lines = recognized.lines.mapNotNull { line ->
            val (x, y) = area.imagePoint(line.x, line.y, recognized.width, recognized.height) ?: return@mapNotNull null
            Element("OCRText", "", line.text, "", x, y, editable = false, clickable = true,
                scrollable = false, enabled = true, checked = null, selected = false, ocr = true)
        }
        return page.withOcr(ocrIds.assign("${page.app}/${page.window}", lines), "ok")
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
                    rememberOcr(null)
                    return page.json().put("match", match.key)
                }
            }
            delay(150)
        } while (SystemClock.elapsedRealtime() < deadline)
        return failure("timeout")
    }

    private suspend fun dispatch(service: PhoneAccessibilityService, displayId: Int, path: Path, duration: Long) {
        val gesture = GestureDescription.Builder().setDisplayId(displayId)
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
        val timeout = maxOf(2000, duration + 1500)
        val completed = if (displayId != Display.DEFAULT_DISPLAY) {
            withContext(NonCancellable) { swipe(service, gesture, timeout) }
        } else swipe(service, gesture, timeout)
        check(completed) { "Gesture interrupted" }
    }

    private suspend fun swipe(service: AccessibilityService, gesture: GestureDescription, timeout: Long): Boolean =
        withTimeoutOrNull(timeout) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) = continuation.resume(true)
                    override fun onCancelled(gestureDescription: GestureDescription) = continuation.resume(false)
                }
                if (!service.dispatchGesture(gesture, callback, null)) continuation.resume(false)
            }
        } ?: false

    private fun booleanArgument(args: JSONObject, key: String) =
        args.opt(key)?.let { it as? Boolean ?: error("invalid_arguments") }

    private fun flag(args: JSONObject, key: String) = booleanArgument(args, key) ?: false

    private companion object {
        val editorKeys = setOf("enter", "search", "delete")
        val globalKeys = mapOf(
            "back" to AccessibilityService.GLOBAL_ACTION_BACK,
            "home" to AccessibilityService.GLOBAL_ACTION_HOME,
            "recents" to AccessibilityService.GLOBAL_ACTION_RECENTS,
            "notifications" to AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS,
            "quick_settings" to AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS,
            "lock_screen" to AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN,
        )
    }
}
