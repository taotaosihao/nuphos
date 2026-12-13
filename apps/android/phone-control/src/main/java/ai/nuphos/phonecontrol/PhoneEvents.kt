package ai.nuphos.phonecontrol

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONObject
import java.util.UUID

internal fun chargingStatus(status: Int): Boolean? = when (status) {
    BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> true
    BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
    else -> null
}

internal fun Intent.phoneCharging() =
    chargingStatus(getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN))

internal class PhoneEventFilter {
    var packages: Set<String> = emptySet()
    private var previous: Boolean? = null
    var chargingStates: Set<Boolean> = emptySet()
        set(value) {
            if (value.isEmpty()) previous = null
            field = value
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
}

/** Bound to one live tunnel. No notification contents or offline backlog. */
internal class PhoneEvents(private val context: Application, private val send: (JSONObject) -> Unit) {
    private val filter = PhoneEventFilter()
    private var listening = false
    private val battery = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!listening || intent.action != Intent.ACTION_BATTERY_CHANGED) return
            val charging = intent.phoneCharging() ?: return
            if (filter.changed(charging)) {
                send(JSONObject().put("type", "charging").put("charging", charging)
                    .put("id", UUID.randomUUID().toString()))
            }
        }
    }

    fun update(rules: JSONObject) {
        val packages = rules.getJSONArray("notificationPackages")
        filter.packages = (0 until packages.length()).map { packages.getString(it) }.toSet() - context.packageName
        PhoneNotifications.events = if (filter.packages.isEmpty()) null else this
        val states = rules.getJSONArray("charging")
        filter.chargingStates = (0 until states.length()).map { states.getBoolean(it) }.toSet()
        val charging = filter.chargingStates.isNotEmpty()
        if (charging == listening) return
        listening = charging
        if (charging) {
            context.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.unregisterReceiver(battery)
        }
    }

    fun posted(app: String, key: String, time: Long) {
        val id = filter.notification(app, key, time) ?: return
        send(JSONObject().put("type", "notification").put("id", id).put("packageName", app))
    }

    fun close() {
        if (PhoneNotifications.events === this) PhoneNotifications.events = null
        if (listening) context.unregisterReceiver(battery)
        listening = false
    }
}
