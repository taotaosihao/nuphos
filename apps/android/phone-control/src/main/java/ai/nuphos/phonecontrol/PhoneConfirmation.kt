package ai.nuphos.phonecontrol

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal class PhoneConfirmation(val title: String, val details: String) {
    val id = UUID.randomUUID().toString()
    val answer = CompletableDeferred<Boolean>()

    fun intent(context: Context) = Intent(context, PhoneReviewActivity::class.java)
        .setAction(id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    companion object {
        val pending = MutableStateFlow<PhoneConfirmation?>(null)
        const val CHANNEL = "phone_review"
        const val NOTICE = 4102
    }
}

internal suspend fun confirmPhoneAction(context: Context, title: String, details: String): Boolean =
    withContext(Dispatchers.Main.immediate) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val lock = context.getSystemService(KeyguardManager::class.java)
        if (lock.isKeyguardLocked || !PhoneControlService.canNotify(context)) return@withContext false
        val request = PhoneConfirmation(title, details)
        if (!PhoneConfirmation.pending.compareAndSet(null, request)) return@withContext false
        try {
            manager.createNotificationChannel(NotificationChannel(
                PhoneConfirmation.CHANNEL, context.getString(R.string.review_request), NotificationManager.IMPORTANCE_HIGH
            ))
            val open = PendingIntent.getActivity(context, 0, request.intent(context),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            manager.notify(PhoneConfirmation.NOTICE, Notification.Builder(context, PhoneConfirmation.CHANNEL)
                .setSmallIcon(R.drawable.ic_phone)
                .setContentTitle(context.getString(R.string.phone_control_title))
                .setContentText(context.getString(R.string.review_request))
                .setContentIntent(open)
                .setTimeoutAfter(90000)
                .build())
            val approved = withTimeoutOrNull(90000) { request.answer.await() } == true
            approved && !lock.isKeyguardLocked && PhoneAccessibilityService.connected === context
        } finally {
            PhoneConfirmation.pending.value = null
            manager.cancel(PhoneConfirmation.NOTICE)
        }
    }

class PhoneReviewActivity : Activity() {
    private val scope = MainScope()
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val request = PhoneConfirmation.pending.value
        if (request == null || request.id != intent.action) return finish()
        fun decide(approve: Boolean) {
            if (PhoneConfirmation.pending.value === request) request.answer.complete(approve)
            finish()
        }
        dialog = AlertDialog.Builder(this)
            .setTitle(request.title)
            .setMessage(request.details)
            .setNegativeButton(android.R.string.cancel) { _, _ -> decide(false) }
            .setPositiveButton(R.string.confirm_action) { _, _ -> decide(true) }
            .setOnCancelListener { decide(false) }
            .create().apply {
                window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                show()
                getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
            }
        scope.launch {
            PhoneConfirmation.pending.collect { if (it !== request) finish() }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        dialog?.dismiss()
        super.onDestroy()
    }
}
