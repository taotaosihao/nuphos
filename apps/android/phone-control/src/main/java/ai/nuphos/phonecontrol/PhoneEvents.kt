package ai.nuphos.phonecontrol

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal fun chargingStatus(status: Int): Boolean? = when (status) {
    BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> true
    BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
    else -> null
}

internal fun Intent.phoneCharging() =
    chargingStatus(getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN))

internal data class BatteryThreshold(val percent: Int, val direction: String) {
    fun crossed(previous: Int, current: Int): Boolean = if (direction == "below") {
        previous > percent && current <= percent
    } else {
        previous < percent && current >= percent
    }
}

internal class PhoneEventFilter {
    var packages: Set<String> = emptySet()
    var appPackages: Set<String> = emptySet()
    private var previous: Boolean? = null
    private var previousLevel: Int? = null
    private var previousApp: String? = null
    var chargingStates: Set<Boolean> = emptySet()
        set(value) {
            field = value
            resetBatteryWhenUnused()
        }
    var batteryThresholds: Set<BatteryThreshold> = emptySet()
        set(value) {
            field = value
            resetBatteryWhenUnused()
        }

    private fun resetBatteryWhenUnused() {
        if (chargingStates.isEmpty() && batteryThresholds.isEmpty()) {
            previous = null
            previousLevel = null
        }
    }

    fun notification(app: String, key: String, posted: Long): String? {
        if (app !in packages) return null
        return UUID.nameUUIDFromBytes("$app:$key:$posted".toByteArray()).toString()
    }

    // The sticky battery broadcast after subscribing or reconnecting is a baseline.
    fun changed(charging: Boolean): Boolean {
        val old = previous
        previous = charging
        return old != null && old != charging && charging in chargingStates
    }

    fun batteryCrossings(level: Int): List<BatteryThreshold> {
        val previous = previousLevel
        previousLevel = level
        if (previous == null) return emptyList()
        return batteryThresholds.filter { it.crossed(previous, level) }
    }

    fun setForegroundApp(app: String?) {
        previousApp = app
    }

    fun appOpened(app: String): Boolean {
        val previous = previousApp
        previousApp = app
        return app != previous && app in appPackages
    }
}

/** Bound to one live tunnel. Only subscribed selectors and transitions leave the phone. */
internal class PhoneEvents(private val context: Application, private val send: (JSONObject) -> Unit) {
    private val filter = PhoneEventFilter()
    private val handler = Handler(Looper.getMainLooper())
    private val connections = PhoneConnections(context, ::sendEvent)
    private val geofences = PhoneGeofences(context) { fence ->
        sendEvent(JSONObject().put("type", "geofence").put("ruleId", fence.ruleId)
            .put("revision", fence.revision).put("entering", fence.entering))
    }
    private var listeningBattery = false
    private val battery = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!listeningBattery || intent.action != Intent.ACTION_BATTERY_CHANGED) return
            val charging = intent.phoneCharging()
            if (charging != null && filter.changed(charging)) {
                sendEvent(JSONObject().put("type", "charging").put("charging", charging))
            }
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
            if (scale <= 0 || level !in 0..scale) return
            for (threshold in filter.batteryCrossings((level.toLong() * 100 / scale).toInt())) {
                sendEvent(JSONObject().put("type", "battery").put("percent", threshold.percent)
                    .put("direction", threshold.direction))
            }
        }
    }
    private var displayStates = emptySet<String>()
    private val display = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = when (intent.action) {
                Intent.ACTION_SCREEN_ON -> "on"
                Intent.ACTION_SCREEN_OFF -> "off"
                Intent.ACTION_USER_PRESENT -> "unlock"
                else -> return
            }
            if (!isInitialStickyBroadcast && state in displayStates) {
                sendEvent(JSONObject().put("type", "display").put("state", state))
            }
        }
    }
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private var headsetStates = emptySet<Boolean>()
    private var lastHeadset: Boolean? = null
    private val headset = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) = headsetChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) = headsetChanged()
    }

    fun update(rules: JSONObject) {
        val additional = rules.optJSONArray("events") ?: JSONArray()
        val selectors = (0 until additional.length())
            .map { additional.getJSONObject(it) }.groupBy { it.getString("type") }
        val packages = rules.getJSONArray("notificationPackages")
        filter.packages = (0 until packages.length()).map { packages.getString(it) }.toSet() - context.packageName
        if (filter.packages.isNotEmpty()) PhoneNotifications.events = this
        else if (PhoneNotifications.events === this) PhoneNotifications.events = null
        val states = rules.getJSONArray("charging")
        filter.chargingStates = (0 until states.length()).map { states.getBoolean(it) }.toSet()
        filter.batteryThresholds = selectors["battery"].orEmpty().map {
            BatteryThreshold(it.getInt("percent"), it.getString("direction"))
        }.toSet()
        val listen = filter.chargingStates.isNotEmpty() || filter.batteryThresholds.isNotEmpty()
        if (listen && !listeningBattery) {
            context.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        } else if (!listen && listeningBattery) {
            context.unregisterReceiver(battery)
        }
        listeningBattery = listen
        updateDisplay(selectors["display"].orEmpty().map { it.getString("state") }.toSet())
        updateHeadset(selectors["headset"].orEmpty().map { it.getBoolean("plugged") }.toSet())
        updateApps(selectors["app_open"].orEmpty().map { it.getString("packageName") }.toSet())
        connections.update(selectors["wifi"].orEmpty(), selectors["bluetooth"].orEmpty())
        geofences.update(selectors["geofence"].orEmpty().map(PhoneGeofence::from).toSet())
    }

    private fun updateDisplay(states: Set<String>) {
        val wasListening = displayStates.isNotEmpty()
        displayStates = states
        if (states.isNotEmpty() && !wasListening) {
            context.registerReceiver(display, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }, Context.RECEIVER_NOT_EXPORTED)
        } else if (states.isEmpty() && wasListening) {
            context.unregisterReceiver(display)
        }
    }

    private fun wiredHeadset() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            it.type == AudioDeviceInfo.TYPE_USB_HEADSET
    }

    private fun headsetChanged() {
        if (headsetStates.isEmpty()) return
        val plugged = wiredHeadset()
        val previous = lastHeadset
        lastHeadset = plugged
        if (previous != null && plugged != previous && plugged in headsetStates) {
            sendEvent(JSONObject().put("type", "headset").put("plugged", plugged))
        }
    }

    private fun updateHeadset(states: Set<Boolean>) {
        val wasListening = headsetStates.isNotEmpty()
        headsetStates = states
        if (states.isNotEmpty() && !wasListening) {
            lastHeadset = wiredHeadset()
            audio.registerAudioDeviceCallback(headset, handler)
        } else if (states.isEmpty() && wasListening) {
            audio.unregisterAudioDeviceCallback(headset)
            lastHeadset = null
        }
    }

    private fun updateApps(packages: Set<String>) {
        if (packages.isNotEmpty() && filter.appPackages.isEmpty()) {
            filter.setForegroundApp(PhoneAccessibilityService.connected?.let(::foregroundApp))
            appEvents = this
        } else if (packages.isEmpty() && appEvents === this) {
            appEvents = null
            filter.setForegroundApp(null)
        }
        filter.appPackages = packages
    }

    fun refreshPermissions() {
        connections.refreshPermissions()
        geofences.refreshPermissions()
    }

    fun posted(app: String, key: String, time: Long) {
        val id = filter.notification(app, key, time) ?: return
        send(JSONObject().put("type", "notification").put("id", id).put("packageName", app))
    }

    private fun sendEvent(event: JSONObject) {
        send(event.put("id", UUID.randomUUID().toString()))
    }

    fun close() {
        if (PhoneNotifications.events === this) PhoneNotifications.events = null
        if (listeningBattery) context.unregisterReceiver(battery)
        listeningBattery = false
        updateDisplay(emptySet())
        updateHeadset(emptySet())
        updateApps(emptySet())
        connections.close()
        geofences.update(emptySet())
    }

    companion object {
        private var appEvents: PhoneEvents? = null

        private fun foregroundApp(service: PhoneAccessibilityService): String? =
            service.windowsOnAllDisplays[Display.DEFAULT_DISPLAY].orEmpty().firstOrNull {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
            }?.root?.packageName?.toString()

        fun appWindowChanged(service: PhoneAccessibilityService, event: AccessibilityEvent) {
            val phone = appEvents ?: return
            if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                event.displayId != Display.DEFAULT_DISPLAY
            ) return
            val app = event.packageName?.toString() ?: return
            if (app != foregroundApp(service) || !phone.filter.appOpened(app)) return
            phone.sendEvent(JSONObject().put("type", "app_open").put("packageName", app))
        }

        fun appWindowUnavailable() {
            appEvents?.filter?.setForegroundApp(null)
        }
    }
}
