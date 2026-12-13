package ai.nuphos.android.ui.profile

import ai.nuphos.android.R
import ai.nuphos.android.data.BackendOrigin
import ai.nuphos.android.ui.LocalAuthSession
import ai.nuphos.phonecontrol.PhoneControlHost
import ai.nuphos.phonecontrol.PhoneControlPermissions
import ai.nuphos.phonecontrol.PhoneControlSnapshot
import ai.nuphos.phonecontrol.PhoneHandoffAction
import ai.nuphos.phonecontrol.R as PhoneControlR
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch

private val PageCardShape = RoundedCornerShape(26.dp)
private val OnlineGreen = Color(0xFF2E9E5B)
private val BusyAmber = Color(0xFFD98A1A)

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

@Composable
internal fun phoneControlStatusSubtitle(): String {
    val context = LocalContext.current
    val snapshot = rememberPhoneControlSnapshot()
    val server = remember(snapshot.running, snapshot.statusRes) { PhoneControlHost.pairedServer(context) }
    if (server == null) return stringResource(R.string.phone_control_not_bound)
    return when {
        snapshot.online -> stringResource(R.string.chats_presence_online)
        snapshot.running -> stringResource(snapshot.statusRes)
        else -> stringResource(R.string.chats_presence_offline)
    }
}

@Composable
internal fun PhoneControlQuickCard(onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val snapshot = rememberPhoneControlSnapshot()
    val server = remember(snapshot.running, snapshot.statusRes) { PhoneControlHost.pairedServer(context) }
    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) PhoneControlHost.startControl(context)
    }
    Surface(
        onClick = onOpenSettings,
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().testTag("phone-control-quick-card"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Outlined.PhoneAndroid, contentDescription = null, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "${Build.MODEL} · ${stringResource(R.string.phone_control_this_phone_title)}",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusDot(snapshot, bound = server != null)
                    Text(
                        if (server == null) stringResource(R.string.phone_control_not_bound)
                        else stringResource(snapshot.statusRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (server != null) {
                if (snapshot.running) {
                    TextButton(onClick = { PhoneControlHost.stopControl(context) }) {
                        Text(stringResource(PhoneControlR.string.stop_control), color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    OutlinedButton(onClick = {
                        if (!PhoneControlHost.startControl(context)) {
                            if (!PhoneControlHost.permissions(context).notificationsGranted) {
                                notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                    }) {
                        Text(stringResource(PhoneControlR.string.start_control))
                    }
                }
            }
        }
    }
}

@Composable
internal fun PhoneControlPage(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val auth = LocalAuthSession.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val snapshot = rememberPhoneControlSnapshot()

    var pairedServer by remember { mutableStateOf(PhoneControlHost.pairedServer(context)) }
    var permissions by remember { mutableStateOf(PhoneControlHost.permissions(context)) }
    var useVirtual by remember { mutableStateOf(PhoneControlHost.getVirtualDisplayPreference(context)) }
    var selectedFile by remember { mutableStateOf(PhoneControlHost.selectedFileName(context)) }
    var bindingBusy by remember { mutableStateOf(false) }
    var bindError by remember { mutableStateOf<Int?>(null) }
    var showLinkDialog by remember { mutableStateOf(false) }
    var showUnbindDialog by remember { mutableStateOf(false) }

    fun refreshLocal() {
        pairedServer = PhoneControlHost.pairedServer(context)
        permissions = PhoneControlHost.permissions(context)
        selectedFile = PhoneControlHost.selectedFileName(context)
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshLocal()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refreshLocal()
        if (granted && pairedServer != null) {
            PhoneControlHost.startControl(context, useVirtual)
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            PhoneControlHost.onFileChosen(context, data)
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
                // 1. Pending confirmation banner (highest priority when active)
                if (snapshot.hasPendingConfirmation) {
                    Surface(
                        onClick = { PhoneControlHost.openPendingReview(context) },
                        shape = PageCardShape,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                stringResource(R.string.phone_control_pending_banner),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                stringResource(R.string.phone_control_pending_review),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }

                // 2. Status & Primary Control Card
                SectionCard(stringResource(R.string.phone_control_section_status)) {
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
                                Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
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
                                            bindError = R.string.phone_control_bind_failed
                                        }
                                    }
                                },
                                enabled = !bindingBusy && auth.token != null,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    stringResource(
                                        if (bindingBusy) R.string.phone_control_binding
                                        else R.string.phone_control_bind_action,
                                    ),
                                )
                            }
                            TextButton(
                                onClick = { showLinkDialog = true },
                                enabled = !bindingBusy,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text(stringResource(R.string.phone_control_use_link))
                            }
                        }
                    } else {
                        Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                            Text(
                                pairedServer.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            snapshot.displayMessageRes?.let { noticeRes ->
                                Text(
                                    stringResource(noticeRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (snapshot.running) {
                                OutlinedButton(
                                    onClick = { PhoneControlHost.stopControl(context) },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(PhoneControlR.string.stop_control))
                                }
                            } else {
                                Button(
                                    onClick = {
                                        if (!PhoneControlHost.startControl(context, useVirtual)) {
                                            refreshLocal()
                                            if (!permissions.notificationsGranted) {
                                                notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            }
                                        }
                                    },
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
                }

                // 3. Permissions Checklist Card
                SectionCard(stringResource(R.string.phone_control_section_permissions)) {
                    PermissionRow(
                        label = stringResource(R.string.phone_control_perm_notifications),
                        ready = permissions.notificationsGranted,
                        actionLabel = stringResource(R.string.phone_control_perm_enable),
                        onAction = { notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    )
                    SectionDivider()
                    PermissionRow(
                        label = stringResource(R.string.phone_control_perm_accessibility),
                        ready = permissions.accessibilityEnabled,
                        actionLabel = stringResource(R.string.phone_control_perm_settings),
                        onAction = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    )
                    SectionDivider()
                    PermissionRow(
                        label = stringResource(R.string.phone_control_perm_notification_listener),
                        ready = permissions.notificationListenerEnabled,
                        actionLabel = stringResource(R.string.phone_control_perm_settings),
                        onAction = { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                    )
                    SectionDivider()
                    ShizukuPermissionRow(
                        permissions = permissions,
                        onRequest = {
                            PhoneControlHost.requestShizukuPermission(2)
                            refreshLocal()
                        },
                    )
                }

                // 4. Virtual Display (Do Not Disturb) Card
                if (pairedServer != null) {
                    SectionCard(
                        title = stringResource(R.string.phone_control_section_virtual),
                        footer = stringResource(R.string.phone_control_virtual_footer),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(PhoneControlR.string.virtual_display_preference),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = useVirtual,
                                enabled = !snapshot.running,
                                onCheckedChange = { checked ->
                                    useVirtual = checked
                                    PhoneControlHost.setVirtualDisplayPreference(context, checked)
                                },
                            )
                        }
                    }

                    // 5. Data Access & Device Card
                    SectionCard(
                        title = stringResource(R.string.phone_control_section_data),
                        footer = stringResource(PhoneControlR.string.data_access_help),
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.phone_control_file_label), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                selectedFile ?: stringResource(R.string.phone_control_file_none),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { filePickerLauncher.launch(PhoneControlHost.chooseFileIntent()) },
                                    enabled = !snapshot.running,
                                ) {
                                    Text(stringResource(PhoneControlR.string.choose_file))
                                }
                                if (selectedFile != null) {
                                    TextButton(
                                        onClick = {
                                            PhoneControlHost.clearSelectedFile(context)
                                            refreshLocal()
                                        },
                                        enabled = !snapshot.running,
                                    ) {
                                        Text(stringResource(PhoneControlR.string.clear_file))
                                    }
                                }
                            }
                        }
                        SectionDivider()
                        TextButton(
                            onClick = { showUnbindDialog = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) {
                            Text(stringResource(R.string.phone_control_unbind))
                        }
                    }
                }
            }
        }
    }

    if (showLinkDialog) {
        PairingLinkDialog(
            onDismiss = { showLinkDialog = false },
            onSubmit = { rawLink ->
                scope.launch {
                    val result = PhoneControlHost.pairWithLink(context, rawLink)
                    result.onSuccess {
                        showLinkDialog = false
                        bindError = null
                        refreshLocal()
                    }.onFailure {
                        bindError = PhoneControlR.string.bad_link
                    }
                }
            },
            error = bindError?.let { stringResource(it) },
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
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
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
        !bound -> MaterialTheme.colorScheme.outline
        snapshot.online -> OnlineGreen
        snapshot.running -> BusyAmber
        else -> MaterialTheme.colorScheme.outline
    }
    Box(Modifier.size(9.dp).clip(CircleShape).background(color))
}

@Composable
private fun PermissionRow(
    label: String,
    ready: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (ready) {
            Text(
                stringResource(R.string.phone_control_perm_ready),
                style = MaterialTheme.typography.bodyMedium,
                color = OnlineGreen,
            )
        } else {
            TextButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun ShizukuPermissionRow(
    permissions: PhoneControlPermissions,
    onRequest: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.phone_control_perm_shizuku),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        when (permissions.shizukuReason) {
            null -> Text(
                stringResource(R.string.phone_control_perm_ready),
                style = MaterialTheme.typography.bodyMedium,
                color = OnlineGreen,
            )
            "shizuku_permission_denied" -> TextButton(onClick = onRequest) {
                Text(stringResource(R.string.phone_control_perm_enable))
            }
            else -> Text(
                stringResource(R.string.phone_control_perm_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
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

@Composable
private fun SectionCard(
    title: String,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column {
        Text(
            title,
            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(shape = PageCardShape, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
        if (footer != null) {
            Text(
                footer,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}
