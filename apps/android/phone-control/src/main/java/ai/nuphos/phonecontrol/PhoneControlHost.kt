package ai.nuphos.phonecontrol

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.IOException

enum class PhoneHandoffAction { TO_MAIN, TO_VIRTUAL }

data class PhoneControlSnapshot(
    val statusRes: Int,
    val running: Boolean,
    val online: Boolean,
    val displayMessageRes: Int?,
    val handoffAction: PhoneHandoffAction?,
    val handoffLabelRes: Int?,
    val showIsolationCheck: Boolean,
    val isolationVerified: Boolean,
    val hasPendingConfirmation: Boolean,
)

data class PhoneControlPermissions(
    val notificationsGranted: Boolean,
    val accessibilityEnabled: Boolean,
    val notificationListenerEnabled: Boolean,
    val shizukuReason: String?,
)

data class PhoneFileAccess(val name: String, val folder: Boolean)

object PhoneControlHost {
    private const val DISPLAY_PREFS = "phone_display"
    private const val CONTROL_ENABLED = "control_enabled"

    val hasPendingConfirmation: Flow<Boolean> =
        PhoneConfirmation.pending.map { it != null }

    fun snapshotFlow(): Flow<PhoneControlSnapshot> =
        combine(
            PhoneControlService.status,
            PhoneControlService.displayState,
            PhoneConfirmation.pending,
        ) { statusRes, screen, pending ->
            val running = PhoneControlService.active(statusRes)
            val handoff = if (running) screen.handoff else null
            val virtualScreen = screen as? PhoneDisplayState.Virtual
            PhoneControlSnapshot(
                statusRes = statusRes,
                running = running,
                online = statusRes == R.string.online,
                displayMessageRes = if (running) displayMessage(screen) else null,
                handoffAction = when (handoff) {
                    PhoneDisplayState.Move.TO_MAIN -> PhoneHandoffAction.TO_MAIN
                    PhoneDisplayState.Move.TO_VIRTUAL -> PhoneHandoffAction.TO_VIRTUAL
                    null -> null
                },
                handoffLabelRes = handoff?.let(::handoffLabel),
                showIsolationCheck = running && virtualScreen?.hasTask == true,
                isolationVerified = virtualScreen?.isolationVerified == true,
                hasPendingConfirmation = pending != null,
            )
        }

    fun isRunning(): Boolean = PhoneControlService.active(PhoneControlService.status.value)

    fun screenBallEnabled(context: Context): Boolean =
        context.getSharedPreferences("screen_ball", Context.MODE_PRIVATE).getBoolean("enabled", false)

    fun setScreenBall(context: Context, enabled: Boolean) {
        context.getSharedPreferences("screen_ball", Context.MODE_PRIVATE).edit { putBoolean("enabled", enabled) }
        PhoneAccessibilityService.connected?.updateBall()
    }

    fun isControlEnabled(context: Context): Boolean =
        context.getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE)
            .getBoolean(CONTROL_ENABLED, false)

    internal fun setControlEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE).edit {
            putBoolean(CONTROL_ENABLED, enabled)
        }
    }

    fun pairedServer(context: Context): String? = PhonePairing(context).server()

    fun pairedDeviceId(context: Context): String? = PhonePairing(context).deviceId()

    fun permissions(context: Context): PhoneControlPermissions {
        val accessibility = PhoneAccessibilityService.connected != null ||
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.contains("${context.packageName}/${PhoneAccessibilityService::class.java.name}") == true
        val notificationListener = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        )?.contains(context.packageName) == true
        return PhoneControlPermissions(
            notificationsGranted = PhoneControlService.canNotify(context),
            accessibilityEnabled = accessibility,
            notificationListenerEnabled = notificationListener,
            shizukuReason = ShizukuDisplay.unavailableReason(),
        )
    }

    fun getVirtualDisplayPreference(context: Context): Boolean =
        context.getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE)
            .getBoolean(PhoneControlService.USE_VIRTUAL, false)

    fun setVirtualDisplayPreference(context: Context, enabled: Boolean) {
        context.getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE).edit {
            putBoolean(PhoneControlService.USE_VIRTUAL, enabled)
        }
        if (!isRunning()) {
            PhoneControlService.status.value = R.string.offline
        }
    }

    fun requestShizukuPermission(requestCode: Int = 2): Boolean = try {
        ShizukuDisplay.requestPermission(requestCode)
        true
    } catch (_: IllegalStateException) {
        false
    }

    fun observeShizukuPermission(onResult: () -> Unit): () -> Unit {
        val listener = rikka.shizuku.Shizuku.OnRequestPermissionResultListener { _, _ -> onResult() }
        runCatching { rikka.shizuku.Shizuku.addRequestPermissionResultListener(listener) }
        return { runCatching { rikka.shizuku.Shizuku.removeRequestPermissionResultListener(listener) } }
    }

    /**
     * Starts the foreground control service and remembers the user's enabled preference so it
     * auto-resumes across process restarts. Returns false when notification or Shizuku permission
     * must be granted first.
     */
    fun startControl(context: Context, useVirtual: Boolean = getVirtualDisplayPreference(context)): Boolean {
        if (!PhoneControlService.canNotify(context)) {
            PhoneControlService.status.value = R.string.notify_required
            return false
        }
        if (useVirtual && ShizukuDisplay.unavailableReason() == "shizuku_permission_denied") {
            PhoneControlService.status.value = R.string.virtual_shizuku_permission
            if (!requestShizukuPermission(2)) {
                PhoneControlService.status.value = R.string.virtual_shizuku_unavailable
            }
            return false
        }
        if (!requestStart(context, useVirtual)) return false
        setControlEnabled(context, true)
        return true
    }

    private fun requestStart(context: Context, useVirtual: Boolean): Boolean =
        try {
            context.startForegroundService(
                Intent(context, PhoneControlService::class.java)
                    .putExtra(PhoneControlService.USE_VIRTUAL, useVirtual),
            ) != null
        } catch (_: IllegalStateException) {
            // Android can block background starts. Retry when an activity is visible.
            false
        } catch (_: SecurityException) {
            false
        }

    /** Auto-resumes the control service if the user previously enabled it and the phone is still paired. */
    fun ensureRunningIfEnabled(context: Context) {
        if (!isControlEnabled(context) || isRunning() || pairedServer(context) == null) return
        if (!PhoneControlService.canNotify(context)) return
        val useVirtual = getVirtualDisplayPreference(context)
        if (useVirtual && ShizukuDisplay.unavailableReason() == "shizuku_permission_denied") return
        requestStart(context, useVirtual)
    }

    fun stopControl(context: Context) {
        setControlEnabled(context, false)
        context.stopService(Intent(context, PhoneControlService::class.java))
    }

    fun takeOver(context: Context) {
        context.startService(
            Intent(context, PhoneControlService::class.java).setAction(PhoneControlService.TAKEOVER),
        )
    }

    fun giveBack(context: Context) {
        context.startService(
            Intent(context, PhoneControlService::class.java).setAction(PhoneControlService.GIVE_BACK),
        )
    }

    fun setIsolationVerified(context: Context, verified: Boolean) {
        context.startService(
            Intent(context, PhoneControlService::class.java)
                .setAction(PhoneControlService.VERIFY_ISOLATION)
                .putExtra(PhoneControlService.VERIFY_ISOLATION, verified),
        )
    }

    fun openPendingReview(context: Context): Boolean {
        val request = PhoneConfirmation.pending.value ?: return false
        context.startActivity(request.intent(context))
        return true
    }

    fun fileAccess(context: Context): PhoneFileAccess? = PhoneFiles.selected(context)

    fun chooseFolderIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        )
    }

    fun onFolderChosen(context: Context, data: Intent): Boolean {
        if (isRunning()) return false
        return PhoneFiles.onResult(context, data)
    }

    fun clearSelectedFile(context: Context) {
        if (isRunning()) return
        PhoneFiles.clear(context)
    }

    suspend fun pairWithSession(context: Context, serverOrigin: String, bearerToken: String): Result<String> {
        stopControl(context)
        return withContext(Dispatchers.IO) {
            try {
                val pairing = PhonePairing(context)
                if (!pairing.pairWithSession(serverOrigin, bearerToken)) {
                    return@withContext Result.failure(IllegalStateException("pair_failed"))
                }
                PhoneFiles.clear(context)
                PhoneExperience.clear(context)
                PhoneControlService.status.value = R.string.offline
                Result.success(pairing.server() ?: serverOrigin.trimEnd('/'))
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: JSONException) {
                Result.failure(e)
            }
        }
    }

    suspend fun pairWithLink(context: Context, rawLink: String): Result<String> {
        val parsed = PairingLink.parse(rawLink) ?: return Result.failure(IllegalArgumentException("bad_link"))
        stopControl(context)
        return withContext(Dispatchers.IO) {
            try {
                val pairing = PhonePairing(context)
                if (!pairing.redeem(parsed)) {
                    return@withContext Result.failure(IllegalArgumentException("bad_link"))
                }
                PhoneFiles.clear(context)
                PhoneExperience.clear(context)
                PhoneControlService.status.value = R.string.offline
                Result.success(parsed.server.toString().dropLast(1))
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: JSONException) {
                Result.failure(e)
            }
        }
    }

    fun unbind(context: Context) {
        stopControl(context)
        PhoneFiles.clear(context)
        PhoneExperience.clear(context)
        PhonePairing(context).clear()
        PhoneControlService.status.value = R.string.offline
    }
}
