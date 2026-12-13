package ai.nuphos.phonecontrol

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

class PhoneNotifications : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.user == Process.myUserHandle() && sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) {
            events?.posted(sbn.packageName, sbn.key, sbn.postTime)
        }
    }

    override fun onListenerConnected() {
        listener = this
    }

    override fun onListenerDisconnected() {
        if (listener === this) listener = null
    }

    override fun onDestroy() {
        if (listener === this) listener = null
        super.onDestroy()
    }

    private fun matches(item: StatusBarNotification, app: String) =
        item.packageName == app && item.user == Process.myUserHandle()

    private fun target(app: String, key: String): ReplyTarget? =
        getActiveNotifications(arrayOf(key))?.singleOrNull { it.key == key && matches(it, app) }?.replyTarget()

    private fun read(app: String): JSONObject {
        val rows = JSONArray()
        val items = activeNotifications ?: return failure("notification_access_required")
        for (item in items.filter { matches(it, app) }.sortedByDescending { it.postTime }.take(50)) {
            val extras = item.notification.extras
            val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
                ?: extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n")
            rows.put(JSONObject().apply {
                put("key", item.key)
                put("postedAt", item.postTime)
                put("title", item.title())
                put("text", text?.toString().orEmpty().take(8192))
                put("conversation", item.conversation())
                put("canReply", item.replyTarget() != null)
            })
        }
        return JSONObject().put("package", app).put("notifications", rows)
    }

    private suspend fun reply(service: PhoneAccessibilityService, app: String, args: JSONObject): JSONObject {
        val key = args.opt("key") as? String ?: return failure("invalid_arguments")
        val text = args.opt("text") as? String ?: return failure("invalid_arguments")
        if (key.isBlank() || text.isBlank() || text.length > 4000) return failure("invalid_arguments")
        val recipient = target(app, key) ?: return failure("notification_reply_unavailable")
        val details = service.getString(R.string.notification_reply_details, app, recipient.label, text)
        val decision = submitNotificationReply(
            original = recipient,
            confirm = { confirmPhoneAction(service, service.getString(R.string.notification_reply_confirm), details) },
            current = {
                if (listener !== this || PhoneAccessibilityService.connected !== service ||
                    service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
                ) null else target(app, key)
            },
        ) { verified ->
            val data = Intent()
            val input = RemoteInput.Builder(verified.resultKey).build()
            RemoteInput.addResultsToIntent(arrayOf(input), data, Bundle().apply { putCharSequence(input.resultKey, text) })
            verified.action.send(service, 0, data)
        }
        return when (decision) {
            ReplyDecision.CANCELLED -> failure("cancelled")
            ReplyDecision.STALE -> failure("stale_notification")
            ReplyDecision.SUBMITTED -> JSONObject().put("submitted", true)
        }
    }

    companion object {
        internal var events: PhoneEvents? = null
        @Volatile private var listener: PhoneNotifications? = null

        private fun failure(reason: String) = JSONObject().put("error", reason)

        suspend fun call(service: PhoneAccessibilityService, tool: String, args: JSONObject): JSONObject {
            val app = args.opt("package") as? String ?: return failure("invalid_arguments")
            if (app.isBlank() || app == service.packageName) return failure("invalid_arguments")
            val active = listener ?: return failure("notification_access_required")
            return try {
                when (tool) {
                    "notification_read" -> active.read(app)
                    "notification_open", "notification_dismiss" -> {
                        val key = args.getString("key")
                        fun current() = active.getActiveNotifications(arrayOf(key))?.singleOrNull {
                            it.key == key && active.matches(it, app)
                        }
                        val item = current() ?: return failure("stale_notification")
                        val open = tool == "notification_open"
                        if (!open && !item.isClearable) return failure("not_clearable")
                        val intent = item.notification.contentIntent
                        if (open && (intent == null || intent.creatorPackage != app)) return failure("not_openable")
                        val title = if (open) R.string.extra_open_notification else R.string.extra_dismiss_notification
                        if (!confirmPhoneAction(service, service.getString(title), "$app\n${item.title()}")) return failure("cancelled")
                        val verified = current()
                        if (listener !== active || verified?.postTime != item.postTime ||
                            verified.notification.contentIntent != intent) return failure("stale_notification")
                        if (open) intent!!.send() else active.cancelNotification(key)
                        JSONObject().put("submitted", true)
                    }
                    "notification_reply" -> active.reply(service, app, args)
                    else -> failure("unsupported_tool")
                }
            } catch (_: SecurityException) {
                failure("notification_access_required")
            } catch (_: PendingIntent.CanceledException) {
                failure("stale_notification")
            }
        }
    }
}

private data class ReplyTarget(
    val label: String,
    val shortcut: String?,
    val postedAt: Long,
    val resultKey: String,
    val action: PendingIntent,
)

private fun StatusBarNotification.title() =
    notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

private fun StatusBarNotification.conversation() =
    notification.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString().orEmpty()

private fun StatusBarNotification.replyTarget(): ReplyTarget? {
    if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
    val label = listOf(conversation(), title()).filter { it.isNotBlank() }.distinct().joinToString(" / ")
    if (label.isBlank()) return null
    val action = notification.actions?.singleOrNull {
        (it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY ||
            it.semanticAction == Notification.Action.SEMANTIC_ACTION_NONE) &&
            it.remoteInputs?.count { input -> input.allowFreeFormInput } == 1
    } ?: return null
    val intent = action.actionIntent ?: return null
    if (intent.creatorPackage != packageName || intent.isImmutable) return null
    val input = action.remoteInputs?.singleOrNull { it.allowFreeFormInput } ?: return null
    return ReplyTarget(label, notification.shortcutId, postTime, input.resultKey, intent)
}
