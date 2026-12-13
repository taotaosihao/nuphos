package ai.nuphos.phonecontrol

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

internal data class PhoneConnectionSelector(val connected: Boolean, val name: String?)

internal fun Set<PhoneConnectionSelector>.observedConnection(connected: Boolean, name: String?): PhoneConnectionSelector? {
    val observed = PhoneConnectionSelector(connected, name)
    val unnamed = PhoneConnectionSelector(connected, null)
    return when {
        observed in this -> observed
        unnamed in this -> unnamed
        else -> null
    }
}

internal class PhoneConnections(
    private val context: Context,
    private val send: (JSONObject) -> Unit,
) {
    private val network by lazy { context.getSystemService(ConnectivityManager::class.java) }
    private val handler = Handler(Looper.getMainLooper())
    private var wifiRules = emptySet<PhoneConnectionSelector>()
    private var bluetoothRules = emptySet<PhoneConnectionSelector>()
    private var wifi: WifiMonitor? = null
    private var listeningBluetooth = false

    private fun bluetoothAllowed() = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED

    private val bluetooth = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            if (!listeningBluetooth || !bluetoothAllowed()) return
            val connected = when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> true
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> false
                else -> return
            }
            val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            val name = if (bluetoothRules.any { it.connected == connected && it.name != null }) {
                runCatching { device.name }.getOrNull()
            } else null
            val selected = bluetoothRules.observedConnection(connected, name) ?: return
            send(JSONObject().put("type", "bluetooth").put("connected", connected).put("deviceName", selected.name))
        }
    }

    // Seed networks already connected before registration. Subsequent callbacks reflect transitions.
    @Suppress("DEPRECATION")
    private inner class WifiMonitor(val includeNames: Boolean) : ConnectivityManager.NetworkCallback(
        if (includeNames) ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO else 0,
    ) {
        private val connected = network.allNetworks.filter {
            network.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }.associateWithTo(mutableMapOf<Network, String?>()) { null }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (wifi !== this) return
            val ssid = if (includeNames) (capabilities.transportInfo as? WifiInfo)?.ssid?.removeSurrounding("\"")
                ?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" } else null
            val known = network in connected
            val previous = connected[network]
            connected[network] = ssid ?: previous
            if (!known) {
                wifiChanged(true, ssid)
            } else if (previous != null && ssid != null && ssid != previous) {
                wifiChanged(false, previous)
                wifiChanged(true, ssid)
            }
        }

        override fun onLost(network: Network) {
            if (wifi !== this || network !in connected) return
            wifiChanged(false, connected.remove(network))
        }
    }

    private fun wifiChanged(connected: Boolean, ssid: String?) {
        val name = ssid?.takeIf { context.hasPreciseBackgroundLocation() }
        val selected = wifiRules.observedConnection(connected, name) ?: return
        send(JSONObject().put("type", "wifi").put("connected", connected).put("ssid", selected.name))
    }

    fun update(wifi: List<JSONObject>, bluetooth: List<JSONObject>) {
        wifiRules = selectors(wifi, "ssid")
        bluetoothRules = selectors(bluetooth, "deviceName")
        refreshPermissions()
    }

    private fun selectors(rules: List<JSONObject>, field: String) = rules.map {
        PhoneConnectionSelector(it.getBoolean("connected"), it.opt(field) as? String)
    }.toSet()

    fun refreshPermissions() {
        val includeNames = wifiRules.any { it.name != null } && context.hasPreciseBackgroundLocation()
        val currentWifi = wifi
        if (currentWifi != null && (wifiRules.isEmpty() || currentWifi.includeNames != includeNames)) {
            network.unregisterNetworkCallback(currentWifi)
            wifi = null
        }
        if (wifi == null && wifiRules.isNotEmpty()) {
            val next = WifiMonitor(includeNames)
            val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            network.registerNetworkCallback(request, next, handler)
            wifi = next
        }

        val listen = bluetoothRules.isNotEmpty() && bluetoothAllowed()
        if (listen && !listeningBluetooth) {
            // ACL actions are protected broadcasts originating from the Bluetooth process.
            context.registerReceiver(bluetooth, IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }, Context.RECEIVER_EXPORTED)
        } else if (!listen && listeningBluetooth) {
            context.unregisterReceiver(bluetooth)
        }
        listeningBluetooth = listen
    }

    fun close() = update(emptyList(), emptyList())
}
