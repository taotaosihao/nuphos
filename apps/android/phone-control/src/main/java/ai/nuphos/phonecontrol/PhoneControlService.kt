package ai.nuphos.phonecontrol

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import kotlinx.coroutines.flow.MutableStateFlow

internal class PhoneControlService : Service() {
    private var tunnel: PhoneTunnel? = null
    private var display: PhoneDisplaySession? = null
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            tunnel?.networkAvailable()
        }
    }

    override fun onCreate() {
        super.onCreate()
        connectivity.registerDefaultNetworkCallback(network, Handler(mainLooper))
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == STOP) {
            PhoneControlHost.setControlEnabled(this, false)
            stop(R.string.offline)
        } else if (action == TAKEOVER || action == GIVE_BACK || action == VERIFY_ISOLATION) {
            val session = display
            if (session == null) stopSelf(startId)
            else when (action) {
                TAKEOVER -> session.takeOver()
                GIVE_BACK -> session.giveBack()
                VERIFY_ISOLATION -> session.setIsolationVerified(intent.getBooleanExtra(VERIFY_ISOLATION, false))
            }
        } else if (action == null && tunnel == null && PhoneControlHost.isControlEnabled(this)) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.phone_control_title), NotificationManager.IMPORTANCE_LOW)
            )
            val request = PhonePairing(this).tunnelRequest()
            if (!canNotify(this)) stop(R.string.notify_required)
            else if (request == null) stop(R.string.pair_again)
            else {
                val useVirtual = intent?.getBooleanExtra(USE_VIRTUAL, false)
                    ?: PhoneControlHost.getVirtualDisplayPreference(this)
                val session = PhoneDisplaySession(
                    applicationContext, useVirtual,
                    ::updateDisplay, { reason -> tunnel?.cancelDisplayCall(reason) },
                )
                display = session
                status.value = R.string.connecting
                startForeground(ID, notification(status.value))
                tunnel = PhoneTunnel(application, request, ::update, ::stop, session).also { it.connect() }
                session.start()
            }
        } else if (tunnel == null) stopSelf(startId)
        return if (tunnel != null) START_STICKY else START_NOT_STICKY
    }

    private fun updateDisplay(next: PhoneDisplayState) {
        if (tunnel == null && next != PhoneDisplayState.Off) {
            if (status.value == R.string.offline && next is PhoneDisplayState.Unavailable) {
                status.value = displayMessage(next) ?: R.string.offline
            }
            return
        }
        displayState.value = next
        if (tunnel != null && canNotify(this)) notifications.notify(ID, notification(status.value))
    }

    private fun update(message: Int) {
        if (!canNotify(this)) return stop(R.string.notify_required)
        if (status.value == message) return
        status.value = message
        notifications.notify(ID, notification(message))
    }

    private fun notification(message: Int): Notification {
        val stop = PendingIntent.getService(this, 0,
            Intent(this, PhoneControlService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val show = launchIntent?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_phone)
            .setContentTitle(getString(R.string.phone_control_title))
            .setContentText(getString(if (message == R.string.online) displayMessage(displayState.value) ?: message else message))
            .apply { if (show != null) setContentIntent(show) }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop_control), stop).build())
        displayState.value.handoff?.let { move ->
            val action = if (move == PhoneDisplayState.Move.TO_MAIN) TAKEOVER else GIVE_BACK
            val handoff = PendingIntent.getService(this, 0, Intent(this, PhoneControlService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(null, getString(handoffLabel(move)), handoff)
                .setAuthenticationRequired(true).build())
        }
        return builder.build()
    }

    private fun stop(message: Int) {
        if (message == R.string.pair_again) PhoneControlHost.setControlEnabled(this, false)
        tunnel?.disconnect()
        tunnel = null
        display?.close()
        display = null
        status.value = message
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        connectivity.unregisterNetworkCallback(network)
        tunnel?.disconnect()
        if (tunnel != null) status.value = R.string.offline
        tunnel = null
        display?.close()
        display = null
        super.onDestroy()
    }

    companion object {
        private const val ID = 4101
        private const val CHANNEL = "phone_control"
        private const val STOP = "stop"
        const val TAKEOVER = "takeover"
        const val GIVE_BACK = "give_back"
        const val VERIFY_ISOLATION = "verify_isolation"
        const val USE_VIRTUAL = "use_virtual"
        val status = MutableStateFlow(R.string.offline)
        val displayState = MutableStateFlow<PhoneDisplayState>(PhoneDisplayState.Off)
        fun active(message: Int) = message == R.string.online || message == R.string.connecting ||
            message == R.string.reconnecting || message == R.string.unlock_required ||
            message == R.string.accessibility_required

        fun canNotify(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
                manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
    }
}
