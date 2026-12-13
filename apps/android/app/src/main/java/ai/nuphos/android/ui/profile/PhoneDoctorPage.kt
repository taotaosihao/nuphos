package ai.nuphos.android.ui.profile

import ai.nuphos.android.R
import ai.nuphos.android.phone.PhoneRuntime
import ai.nuphos.phonecontrol.PhoneControlHost
import ai.nuphos.phonecontrol.PhoneExperience
import ai.nuphos.phonecontrol.R as ControlR
import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Alignment
import ai.nuphos.android.ui.theme.IosColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PhoneDoctorPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var revision by remember { mutableIntStateOf(0) }
    val requested = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { revision++ }
    DisposableEffect(lifecycle) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) revision++
        }
        lifecycle.addObserver(listener)
        onDispose { lifecycle.removeObserver(listener) }
    }
    val perms = remember(revision) { PhoneControlHost.permissions(context) }
    val snapshot = rememberPhoneControlSnapshot()
    val runtime = PhoneRuntime.controller?.state?.collectAsState()?.value
    val pm = context.getSystemService(PowerManager::class.java)
    val am = context.getSystemService(ActivityManager::class.java)
    val pkg = "package:${context.packageName}".toUri()
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
    fun granted(name: String) = context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
    fun open(intent: Intent) {
        try { context.startActivity(intent) }
        catch (_: android.content.ActivityNotFoundException) { context.startActivity(details) }
        catch (_: SecurityException) { context.startActivity(details) }
    }
    val exit by produceState<ApplicationExitInfo?>(null, revision) {
        value = withContext(Dispatchers.IO) {
            am.getHistoricalProcessExitReasons(null, 0, 12).firstOrNull { it.processName == context.packageName }
        }
    }
    val ready = stringResource(R.string.phone_control_perm_ready)
    val settings = stringResource(R.string.phone_control_perm_settings)
    @Composable fun row(label: Int, ok: Boolean, action: () -> Unit) {
        ProfileAction(label = stringResource(label), subtitle = if (ok) ready else settings, disclosure = true, onClick = action)
    }
    @Composable fun status(label: String, value: String) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(value, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium,
                color = if (value == ready) IosColor.success else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    PushedPage(title = stringResource(ControlR.string.extra_doctor), onBack = onBack) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ProfileGroup("${Build.MANUFACTURER} · ${Build.MODEL} · Android ${Build.VERSION.RELEASE}") {
                status(stringResource(R.string.phone_control_nav_title), stringResource(snapshot.statusRes))
                ProfileDivider()
                status(stringResource(R.string.agent_choose_runtime),
                    runtime?.let { stringResource(ai.nuphos.android.ui.agent.phoneStatusWords(it)) }
                        ?: stringResource(R.string.phone_runtime_off))
                snapshot.displayMessageRes?.let {
                    ProfileDivider()
                    status(stringResource(R.string.phone_control_section_virtual), stringResource(it))
                }
            }
            ProfileGroup(stringResource(R.string.phone_control_section_permissions)) {
                row(R.string.phone_control_perm_notifications, perms.notificationsGranted) {
                    open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }
                row(R.string.phone_control_perm_accessibility, perms.accessibilityEnabled) { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                row(R.string.phone_control_perm_notification_listener, perms.notificationListenerEnabled) {
                    open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
                ProfileDivider()
                status("Shizuku", if (perms.shizukuReason == null) ready else stringResource(R.string.phone_control_perm_unavailable))
            }
            ProfileGroup(stringResource(ControlR.string.extra_background), stringResource(ControlR.string.extra_background_hint)) {
                row(ControlR.string.extra_power, pm.isIgnoringBatteryOptimizations(context.packageName)) {
                    open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
                row(ControlR.string.extra_unrestricted, !am.isBackgroundRestricted) { open(details) }
                val auto = when (Build.MANUFACTURER.lowercase()) {
                    "xiaomi", "redmi", "poco" -> Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
                    "huawei", "honor" -> Intent().setClassName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                    "vivo", "iqoo" -> Intent().setClassName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
                    "oppo", "realme", "oneplus" -> Intent().setClassName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")
                    else -> details
                }
                ProfileAction(stringResource(ControlR.string.extra_startup), subtitle = settings, disclosure = true) { open(auto) }
                exit?.let {
                    val reason = stringResource(when (it.reason) {
                        ApplicationExitInfo.REASON_LOW_MEMORY -> ControlR.string.exit_memory
                        ApplicationExitInfo.REASON_ANR -> ControlR.string.exit_anr
                        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> ControlR.string.exit_crash
                        ApplicationExitInfo.REASON_USER_REQUESTED -> ControlR.string.exit_user
                        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> ControlR.string.exit_update
                        else -> ControlR.string.exit_other
                    })
                    ProfileDivider()
                    Text(stringResource(ControlR.string.extra_exit, DateFormat.getDateTimeInstance().format(Date(it.timestamp)), reason),
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ProfileGroup(stringResource(ControlR.string.extra_optional), stringResource(ControlR.string.extra_permission_hint)) {
                row(ControlR.string.extra_nearby, granted(Manifest.permission.BLUETOOTH_CONNECT)) {
                    if (granted(Manifest.permission.BLUETOOTH_CONNECT)) open(details)
                    else requested.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
                }
                row(ControlR.string.extra_location, granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) open(details)
                    else requested.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                }
                row(ControlR.string.extra_background_location, granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) { open(details) }
                row(ControlR.string.extra_torch, granted(Manifest.permission.CAMERA)) {
                    if (granted(Manifest.permission.CAMERA)) open(details)
                    else requested.launch(arrayOf(Manifest.permission.CAMERA))
                }
                row(ControlR.string.extra_brightness, Settings.System.canWrite(context)) {
                    open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkg))
                }
                row(ControlR.string.extra_dnd, context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted) {
                    open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                }
            }
        }
    }
}

@Composable
internal fun PhoneNotesPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var notes by remember { mutableStateOf(PhoneExperience.all(context)) }
    var selected by remember { mutableStateOf<String?>(null) }
    PushedPage(title = stringResource(ControlR.string.extra_notes), onBack = onBack) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            ProfileGroup(stringResource(ControlR.string.extra_notes), stringResource(ControlR.string.extra_notes_hint)) {
                ProfileAction(stringResource(ControlR.string.extra_add), disclosure = true) { selected = "" }
                for ((pkg, note) in notes) {
                    ProfileDivider()
                    ProfileAction(pkg, subtitle = note.take(100), disclosure = true) { selected = pkg }
                }
            }
        }
    }
    selected?.let { original ->
        var pkg by remember(original) { mutableStateOf(original) }
        var note by remember(original) { mutableStateOf(notes[original].orEmpty()) }
        fun save(value: String) {
            PhoneExperience.save(context, pkg, value)
            notes = PhoneExperience.all(context)
            selected = null
        }
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(stringResource(ControlR.string.extra_notes)) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(pkg, { pkg = it.trim() }, enabled = original.isEmpty(), singleLine = true,
                    label = { Text(stringResource(ControlR.string.extra_package)) })
                OutlinedTextField(note, { if (it.length <= 4000) note = it }, minLines = 4, maxLines = 9,
                    label = { Text(stringResource(ControlR.string.extra_notes)) })
                if (original.isNotBlank()) TextButton(onClick = { save("") }) { Text(stringResource(ControlR.string.extra_remove)) }
            }
        }, confirmButton = {
            TextButton(onClick = { save(note) }, enabled = note.isNotBlank() && pkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")) &&
                (original.isNotEmpty() || pkg !in notes)) { Text(stringResource(R.string.done)) }
        }, dismissButton = { TextButton(onClick = { selected = null }) { Text(stringResource(R.string.cancel)) } })
    }
}
