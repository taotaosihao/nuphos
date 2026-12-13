package ai.nuphos.phonecontrol

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject

internal fun Context.hasPreciseBackgroundLocation(): Boolean =
    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
        checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

internal data class PhoneGeofence(
    val ruleId: String,
    val revision: Int,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Float,
    val entering: Boolean,
) {
    companion object {
        fun from(data: JSONObject) = PhoneGeofence(
            data.getString("ruleId"), data.getInt("revision"),
            data.getDouble("latitude"), data.getDouble("longitude"),
            data.getDouble("radiusMeters").toFloat(), data.getBoolean("entering"),
        )
    }
}

internal fun insideGeofence(distance: Float, accuracy: Float, radius: Float): Boolean? = when {
    distance + accuracy <= radius -> true
    distance - accuracy > radius -> false
    else -> null
}

/** Evaluates subscribed areas on-device. The first reliable fix is only a baseline. */
internal class PhoneGeofences(private val context: Context, private val crossed: (PhoneGeofence) -> Unit) {
    private val manager by lazy { context.getSystemService(LocationManager::class.java) }
    private var fences = emptySet<PhoneGeofence>()
    private val inside = mutableMapOf<PhoneGeofence, Boolean>()
    private var listener: LocationListener? = null
    private var provider: String? = null

    fun update(next: Set<PhoneGeofence>) {
        fences = next
        inside.keys.retainAll(next)
        refreshPermissions()
    }

    @SuppressLint("MissingPermission")
    fun refreshPermissions() {
        val next = if (fences.isNotEmpty() && context.hasPreciseBackgroundLocation()) {
            listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .firstOrNull { manager.isProviderEnabled(it) }
        } else null
        if (next == provider) return
        listener?.let { manager.removeUpdates(it) }
        listener = null
        provider = null
        inside.clear()
        if (next == null) return

        var lastFix = SystemClock.elapsedRealtimeNanos()
        val monitor = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (listener !== this || !context.hasPreciseBackgroundLocation() || !location.hasAccuracy() ||
                    location.elapsedRealtimeNanos <= lastFix
                ) return
                lastFix = location.elapsedRealtimeNanos
                evaluate(location)
            }
        }
        try {
            manager.requestLocationUpdates(next, 30_000L, 0f, monitor, Looper.getMainLooper())
        } catch (_: SecurityException) {
            return // Permission was revoked between the check and registration.
        }
        listener = monitor
        provider = next
    }

    private fun evaluate(location: Location) {
        val result = FloatArray(1)
        for (fence in fences) {
            Location.distanceBetween(location.latitude, location.longitude, fence.latitude, fence.longitude, result)
            val state = insideGeofence(result[0], location.accuracy, fence.radiusMeters) ?: continue
            val previous = inside.put(fence, state)
            if (previous != null && state != previous && state == fence.entering) crossed(fence)
        }
    }
}
