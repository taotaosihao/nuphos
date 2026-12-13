package ai.nuphos.android.ui.profile

import ai.nuphos.android.R
import ai.nuphos.android.data.BackendOrigin
import ai.nuphos.android.ui.LocalAuthSession
import ai.nuphos.android.ui.theme.IosColor
import ai.nuphos.android.ui.theme.LocalMuted
import ai.nuphos.android.ui.theme.NuphosRadius
import ai.nuphos.phonecontrol.PhoneControlHost
import ai.nuphos.phonecontrol.PhoneControlPermissions
import ai.nuphos.phonecontrol.PhoneControlSnapshot
import ai.nuphos.phonecontrol.PhoneHandoffAction
import ai.nuphos.phonecontrol.R as PhoneControlR
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch

private val ProfileRowMinHeight = 51.5.dp

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    context.startActivity(intent)
}

@Composable
internal fun rememberPhoneControlSnapshot(): PhoneControlSnapshot {
    val flow = remember { PhoneControlHost.snapshotFlow() }
    val initial = remember {
        PhoneControlSnapshot(
            statusRes = PhoneControlR.string.offline,
            running = PhoneControlHost.isRunning(),
            online = false,
            displayMessageRes = null,
            handoffAction = null,
            handoffLabelRes = null,
            showIsolationCheck = false,
            isolationVerified = false,
            hasPendingConfirmation = false,
        )
    }
    val state by flow.collectAsState(initial = initial)
    return state
}

/**
 * Embedded inside the local phone's unified card on `RuntimesPage` (same 60dp indent as `ThisPhoneControls`).
 */
@Composable
internal fun PhoneControlRuntimeSection(settingsOpen: Boolean, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val snapshot = rememberPhoneControlSnapshot()
    val server = remember(settingsOpen, snapshot.running, snapshot.statusRes) { PhoneControlHost.pairedServer(context) }
    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            if (PhoneControlHost.permissions(context).accessibilityEnabled) {
                PhoneControlHost.startControl(context)
            } else {
                onOpenSettings()
            }
        } else {
            openNotificationSettings(context)
        }
    }
    Column(
        Modifier
            .padding(start = 60.dp, end = 20.dp, bottom = 12.dp)
            .testTag("phone-control-runtime-section"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StatusDot(snapshot, bound = server != null)
            Text(
                "${stringResource(R.string.phone_control_this_phone_title)} · " +
                    if (server == null) stringResource(R.string.phone_control_not_bound)
                    else stringResource(snapshot.statusRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (server == null) {
                OutlinedButton(onClick = onOpenSettings, shape = NuphosRadius.button) {
                    Text(stringResource(R.string.phone_control_settings_entry))
                }
            } else if (snapshot.running) {
                TextButton(
                    onClick = { PhoneControlHost.stopControl(context) },
                    colors = ButtonDefaults.textButtonColors(contentColor = IosColor.destructive),
                ) {
                    Text(stringResource(PhoneControlR.string.stop_control))
                }
                TextButton(onClick = onOpenSettings) {
                    Text(stringResource(R.string.phone_control_settings_entry))
                }
            } else {
                OutlinedButton(
                    onClick = {
                        val perms = PhoneControlHost.permissions(context)
                        when {
                            !perms.notificationsGranted -> {
                                notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            !perms.accessibilityEnabled -> onOpenSettings()
                            else -> PhoneControlHost.startControl(context)
                        }
                    },
                    shape = NuphosRadius.button,
                ) {
                    Text(stringResource(PhoneControlR.string.start_control))
                }
                TextButton(onClick = onOpenSettings) {
                    Text(stringResource(R.string.phone_control_settings_entry))
                }
            }
        }
    }
}

@Composable
internal fun PhoneControlPage(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val auth = LocalAuthSession.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val snapshot = rememberPhoneControlSnapshot()

    var pairedServer by remember { mutableStateOf(PhoneControlHost.pairedServer(context)) }
    var permissions by remember { mutableStateOf(PhoneControlHost.permissions(context)) }
    var useVirtual by remember { mutableStateOf(PhoneControlHost.getVirtualDisplayPreference(context)) }
    var fileAccess by remember { mutableStateOf(PhoneControlHost.fileAccess(context)) }
    var bindingBusy by remember { mutableStateOf(false) }
    var bindError by remember { mutableStateOf<String?>(null) }
    var linkError by remember { mutableStateOf<String?>(null) }
    var startError by remember { mutableStateOf<String?>(null) }
    var enableBallAfterGrant by remember { mutableStateOf(false) }
    var ball by remember { mutableStateOf(PhoneControlHost.screenBallEnabled(context)) }
    var showDoctor by remember { mutableStateOf(false) }
    var showNotes by remember { mutableStateOf(false) }
    var showStorage by remember { mutableStateOf(false) }
    var showLinkDialog by remember { mutableStateOf(false) }
    var showUnbindDialog by remember { mutableStateOf(false) }

    fun refreshLocal() {
        ball = PhoneControlHost.screenBallEnabled(context)
        pairedServer = PhoneControlHost.pairedServer(context)
        val perms = PhoneControlHost.permissions(context)
        permissions = perms
        fileAccess = PhoneControlHost.fileAccess(context)
        if (perms.accessibilityEnabled) startError = null
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshLocal()
                if (enableBallAfterGrant) {
                    enableBallAfterGrant = false
                    if (permissions.accessibilityEnabled) {
                        PhoneControlHost.setScreenBall(context, true)
                        ball = true
                    }
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        val unsubscribe = PhoneControlHost.observeShizukuPermission { refreshLocal() }
        onDispose { unsubscribe() }
    }

    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refreshLocal()
        if (!granted) {
            openNotificationSettings(context)
            return@rememberLauncherForActivityResult
        }
        if (pairedServer != null) {
            if (PhoneControlHost.permissions(context).accessibilityEnabled) {
                startError = null
                PhoneControlHost.startControl(context, useVirtual)
            } else {
                startError = resources.getString(R.string.phone_control_need_accessibility)
            }
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refreshLocal()
        if (!granted) openNotificationSettings(context)
    }

    fun tryStartControl() {
        refreshLocal()
        val perms = PhoneControlHost.permissions(context)
        if (!perms.notificationsGranted) {
            notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (!perms.accessibilityEnabled) {
            startError = resources.getString(R.string.phone_control_need_accessibility)
            return
        }
        startError = null
        PhoneControlHost.startControl(context, useVirtual)
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            PhoneControlHost.onFolderChosen(context, data)
            refreshLocal()
        }
    }

    PushedPage(
        title = stringResource(R.string.phone_control_nav_title),
        onBack = onDismiss,
        titleTag = "phone-control-title",
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(17.dp),
            ) {
                if (snapshot.hasPendingConfirmation) {
                    Surface(
                        onClick = { PhoneControlHost.openPendingReview(context) },
                        shape = NuphosRadius.card,
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                stringResource(R.string.phone_control_pending_banner),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                stringResource(R.string.phone_control_pending_review),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        }
                    }
                }

                // 1. Status & primary control
                ProfileGroup(stringResource(R.string.phone_control_section_status)) {
                    if (pairedServer == null) {
                        Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(stringResource(R.string.phone_control_bind_title), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(R.string.phone_control_bind_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            bindError?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = IosColor.destructive)
                            }
                            Button(
                                onClick = {
                                    val token = auth.token ?: return@Button
                                    val origin = BackendOrigin.forToken(token)
                                    bindingBusy = true
                                    bindError = null
                                    scope.launch {
                                        val result = PhoneControlHost.pairWithSession(context, origin, token)
                                        bindingBusy = false
                                        result.onSuccess {
                                            refreshLocal()
                                        }.onFailure {
                                            bindError = resources.getString(R.string.phone_control_bind_failed)
                                        }
                                    }
                                },
                                enabled = !bindingBusy && auth.token != null,
                                shape = NuphosRadius.button,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    stringResource(
                                        if (bindingBusy) R.string.phone_control_binding
                                        else R.string.phone_control_bind_action,
                                    ),
                                )
                            }
                        }
                        ProfileDivider()
                        ProfileAction(
                            label = stringResource(R.string.phone_control_use_link),
                            enabled = !bindingBusy,
                            disclosure = true,
                            onClick = {
                                linkError = null
                                showLinkDialog = true
                            },
                        )
                    } else {
                        Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                StatusDot(snapshot, bound = true)
                                Text(
                                    stringResource(snapshot.statusRes),
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Text(pairedServer.orEmpty(), style = MaterialTheme.typography.bodySmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, color = LocalMuted.current)
                            snapshot.displayMessageRes?.let { noticeRes ->
                                Text(
                                    stringResource(noticeRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            startError?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = IosColor.destructive)
                            }
                            if (snapshot.running) {
                                OutlinedButton(
                                    onClick = { PhoneControlHost.stopControl(context) },
                                    shape = NuphosRadius.button,
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = IosColor.destructive),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(PhoneControlR.string.stop_control))
                                }
                            } else {
                                Button(
                                    onClick = { tryStartControl() },
                                    shape = NuphosRadius.button,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(PhoneControlR.string.start_control))
                                }
                            }
                            val handoffAction = snapshot.handoffAction
                            val handoffLabel = snapshot.handoffLabelRes
                            if (handoffAction != null && handoffLabel != null) {
                                OutlinedButton(
                                    onClick = {
                                        when (handoffAction) {
                                            PhoneHandoffAction.TO_MAIN -> PhoneControlHost.takeOver(context)
                                            PhoneHandoffAction.TO_VIRTUAL -> PhoneControlHost.giveBack(context)
                                        }
                                    },
                                    shape = NuphosRadius.button,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(handoffLabel))
                                }
                            }
                            if (snapshot.showIsolationCheck) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = snapshot.isolationVerified,
                                        onCheckedChange = { PhoneControlHost.setIsolationVerified(context, it) },
                                    )
                                    Text(
                                        stringResource(PhoneControlR.string.virtual_display_isolation),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                    if (pairedServer != null && !permissions.notificationsGranted) {
                        ProfileDivider()
                        PermissionRow(
                            stringResource(R.string.phone_control_perm_notifications),
                            stringResource(R.string.phone_control_perm_notifications_desc),
                            stringResource(R.string.phone_control_perm_enable),
                        ) { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
                    }
                    if (pairedServer != null && !permissions.accessibilityEnabled) {
                        ProfileDivider()
                        PermissionRow(
                            stringResource(R.string.phone_control_perm_accessibility),
                            stringResource(R.string.phone_control_perm_accessibility_desc),
                            stringResource(R.string.phone_control_perm_settings),
                        ) { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    }
                }

                ProfileGroup(
                    title = stringResource(PhoneControlR.string.ball_title),
                    footer = if (ball) stringResource(PhoneControlR.string.ball_help) else null,
                ) {
                    ControlSwitch(stringResource(PhoneControlR.string.ball_enable), ball) { enabled ->
                        if (enabled && !PhoneControlHost.permissions(context).accessibilityEnabled) {
                            enableBallAfterGrant = true
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        } else {
                            PhoneControlHost.setScreenBall(context, enabled)
                            ball = enabled
                        }
                    }
                    ScreenBotSetting()
                    if (ball && pairedServer == null && !permissions.accessibilityEnabled) {
                        ProfileDivider()
                        ProfileAction(stringResource(R.string.phone_control_perm_accessibility),
                            subtitle = stringResource(PhoneControlR.string.accessibility_required), disclosure = true) {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    }
                }

                if (pairedServer != null) {
                    ProfileGroup(
                        title = stringResource(R.string.phone_control_section_virtual),
                        footer = stringResource(R.string.phone_control_virtual_footer),
                    ) {
                        ControlSwitch(stringResource(PhoneControlR.string.virtual_display_preference), useVirtual,
                            enabled = !snapshot.running) { checked ->
                            useVirtual = checked
                            PhoneControlHost.setVirtualDisplayPreference(context, checked)
                        }
                        if (useVirtual && permissions.shizukuReason != null) {
                            ProfileDivider()
                            ShizukuPermissionRow(permissions, stringResource(
                                if (permissions.shizukuReason == "shizuku_permission_denied") PhoneControlR.string.virtual_shizuku_permission
                                else PhoneControlR.string.virtual_shizuku_unavailable
                            )) { PhoneControlHost.requestShizukuPermission(2) }
                        }
                    }
                }

                ProfileGroup(stringResource(PhoneControlR.string.extra_tools)) {
                    ProfileAction(stringResource(PhoneControlR.string.extra_doctor), disclosure = true,
                        subtitle = stringResource(R.string.phone_control_section_permissions) + " · " +
                            stringResource(PhoneControlR.string.extra_background)) { showDoctor = true }
                    if (pairedServer != null) {
                        ProfileDivider()
                        ProfileAction(stringResource(PhoneControlR.string.extra_notes), disclosure = true) { showNotes = true }
                    }
                }

                if (pairedServer != null) {
                    ProfileGroup(
                        title = stringResource(R.string.phone_control_section_data),
                        footer = stringResource(PhoneControlR.string.data_access_help),
                    ) {
                        ProfileAction(
                            label = stringResource(PhoneControlR.string.choose_file),
                            subtitle = fileAccess?.let {
                                if (it.folder) it.name else "${stringResource(R.string.phone_control_file_label)} · ${it.name}"
                            } ?: stringResource(R.string.phone_control_file_none),
                            enabled = !snapshot.running,
                            disclosure = true,
                            onClick = { folderPickerLauncher.launch(PhoneControlHost.chooseFolderIntent()) },
                        )
                        if (ai.nuphos.android.BuildConfig.DEBUG) {
                            ProfileDivider()
                            ProfileAction(
                                label = stringResource(R.string.phone_storage_browse),
                                subtitle = stringResource(R.string.phone_storage_hint),
                                enabled = !snapshot.running,
                                disclosure = true,
                                onClick = { showStorage = true },
                            )
                        }
                        if (fileAccess != null) {
                            ProfileDivider()
                            ProfileAction(
                                label = stringResource(PhoneControlR.string.clear_file),
                                enabled = !snapshot.running,
                                onClick = {
                                    PhoneControlHost.clearSelectedFile(context)
                                    refreshLocal()
                                },
                            )
                        }
                    }

                    ProfileGroup(stringResource(R.string.account_danger_zone)) {
                        ProfileAction(
                            label = stringResource(R.string.phone_control_unbind),
                            destructive = true,
                            onClick = { showUnbindDialog = true },
                        )
                    }
                }
            }
        }
    }

    if (showDoctor) PhoneDoctorPage { showDoctor = false }
    if (showNotes) PhoneNotesPage { showNotes = false }
    if (showStorage) StorageFolderPage {
        showStorage = false
        refreshLocal()
    }
    if (showLinkDialog) {
        PairingLinkDialog(
            onDismiss = {
                showLinkDialog = false
                linkError = null
            },
            onSubmit = { rawLink ->
                scope.launch {
                    val result = PhoneControlHost.pairWithLink(context, rawLink)
                    result.onSuccess {
                        showLinkDialog = false
                        linkError = null
                        refreshLocal()
                    }.onFailure {
                        linkError = resources.getString(PhoneControlR.string.bad_link)
                    }
                }
            },
            error = linkError,
        )
    }

    if (showUnbindDialog) {
        AlertDialog(
            onDismissRequest = { showUnbindDialog = false },
            title = { Text(stringResource(R.string.phone_control_unbind_title)) },
            text = { Text(stringResource(R.string.phone_control_unbind_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showUnbindDialog = false
                        PhoneControlHost.unbind(context)
                        refreshLocal()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = IosColor.destructive),
                ) {
                    Text(stringResource(R.string.phone_control_unbind))
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnbindDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun StatusDot(snapshot: PhoneControlSnapshot, bound: Boolean) {
    val color = when {
        !bound -> LocalMuted.current
        snapshot.online -> IosColor.success
        snapshot.running -> MaterialTheme.colorScheme.tertiary
        else -> LocalMuted.current
    }
    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
}

@Composable
private fun ControlSwitch(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ProfileRowMinHeight)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun PermissionRow(
    label: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ProfileRowMinHeight).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onAction, colors = ButtonDefaults.textButtonColors(contentColor = IosColor.link)) {
            Text(actionLabel)
        }
    }
}

@Composable
private fun ShizukuPermissionRow(
    permissions: PhoneControlPermissions,
    subtitle: String,
    onRequest: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ProfileRowMinHeight).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.phone_control_perm_shizuku),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when (permissions.shizukuReason) {
            null -> Text(
                stringResource(R.string.phone_control_perm_ready),
                style = MaterialTheme.typography.bodyMedium,
                color = IosColor.success,
            )
            "shizuku_permission_denied" -> TextButton(
                onClick = onRequest,
                colors = ButtonDefaults.textButtonColors(contentColor = IosColor.link),
            ) {
                Text(stringResource(R.string.phone_control_perm_enable))
            }
            else -> Text(
                stringResource(R.string.phone_control_perm_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalMuted.current,
            )
        }
    }
}

@Composable
private fun PairingLinkDialog(
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
    error: String?,
) {
    var link by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(PhoneControlR.string.pair_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(PhoneControlR.string.pair_help), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    placeholder = { Text(stringResource(PhoneControlR.string.pair_link)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = IosColor.destructive)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = link.isNotBlank(), onClick = { onSubmit(link) }) {
                Text(stringResource(PhoneControlR.string.pair_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
