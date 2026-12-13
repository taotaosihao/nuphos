package ai.nuphos.android.ui.chat

import ai.nuphos.android.R
import ai.nuphos.android.data.ConversationPhone
import ai.nuphos.android.data.ConversationPhoneApi
import ai.nuphos.android.data.ConversationPhones
import ai.nuphos.android.session.AiAccess
import ai.nuphos.android.ui.profile.PhoneControlPage
import ai.nuphos.phonecontrol.PhoneControlHost
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun ConversationPhonePicker(token: String, teamId: String, sessionId: String, executing: Boolean) {
    key(token, teamId, sessionId, AiAccess.revision) {
        val api = remember { ConversationPhoneApi(token, teamId, sessionId) }
        val allowed = remember { AiAccess.bind(token) }
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        var targets by remember { mutableStateOf(ConversationPhones(emptyList())) }
        var saving by remember { mutableStateOf(false) }
        var unavailable by remember { mutableStateOf(false) }

        LaunchedEffect(saving) {
            if (saving) return@LaunchedEffect
            while (isActive && allowed()) {
                try {
                    val result = api.read()
                    ensureActive()
                    if (!allowed() || saving) return@LaunchedEffect
                    targets = result
                    unavailable = false
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    unavailable = true
                }
                delay(if (targets.phones.isEmpty()) 30000L else 5000L)
            }
        }

        fun select(deviceId: String?) {
            if (saving || !allowed()) return
            saving = true
            scope.launch {
                try {
                    val result = api.select(deviceId)
                    if (allowed()) targets = result
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.phone_selection_failed, Toast.LENGTH_SHORT).show()
                } finally {
                    saving = false
                }
            }
        }

        val pendingConfirmation by PhoneControlHost.hasPendingConfirmation.collectAsState(initial = false)

        Column(Modifier.fillMaxWidth()) {
            if (pendingConfirmation) {
                Surface(
                    onClick = { PhoneControlHost.openPendingReview(context) },
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(R.string.phone_control_pending_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(R.string.phone_control_pending_review),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
            if (targets.phones.isNotEmpty()) {
                val selected = targets.selected
                PhoneMenu(targets, selected, unavailable, saving, executing, onSelect = ::select)
            }
        }
    }
}

@Composable
internal fun CreationPhonePicker(
    token: String,
    teamId: String,
    choice: String?,
    bot: Boolean,
    enabled: Boolean = true,
    onSelect: (String?) -> Unit,
) {
    val context = LocalContext.current
    key(token, teamId, AiAccess.revision) {
        var targets by remember { mutableStateOf(ConversationPhones(emptyList())) }
        var unavailable by remember { mutableStateOf(false) }
        var localId by remember { mutableStateOf<String?>(null) }
        var refresh by remember { mutableStateOf(0) }
        LaunchedEffect(refresh) {
            val allowed = AiAccess.bind(token)
            while (isActive && allowed()) {
                try {
                    val result = ai.nuphos.android.data.creationPhones(token, teamId)
                    ensureActive()
                    if (!allowed()) return@LaunchedEffect
                    targets = result
                    localId = if (bot) null else ai.nuphos.android.data.runningPhoneId(context, token)
                    unavailable = false
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    unavailable = true
                }
                delay(5000L)
            }
        }
        val selected = targets.phones.firstOrNull {
            it.deviceId == (choice ?: localId) && (choice != null || it.state == "online")
        }
        PhoneMenu(targets, selected, unavailable, !enabled, false, creating = true, allowOffline = bot,
            onRefresh = { refresh++ }, onSelect = onSelect)
    }
}

@Composable
private fun PhoneMenu(
    targets: ConversationPhones,
    selected: ConversationPhone?,
    unavailable: Boolean,
    saving: Boolean,
    executing: Boolean,
    creating: Boolean = false,
    allowOffline: Boolean = false,
    onRefresh: () -> Unit = {},
    onSelect: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            TextButton(onClick = { expanded = true }, enabled = !saving) {
                Icon(Icons.Outlined.PhoneAndroid, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                if (selected != null) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(phoneDotColor(selected, unavailable)))
                    Spacer(Modifier.width(6.dp))
                }
                val title = selected?.let { targets.title(it, unavailable) } ?: stringResource(R.string.phone_choose)
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                targets.phones.forEach { phone ->
                    DropdownMenuItem(
                        text = { Text(targets.title(phone, unavailable)) },
                        leadingIcon = {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(phoneDotColor(phone, unavailable)))
                        },
                        enabled = !saving && !unavailable && !executing && phone.deviceId != selected?.deviceId && (allowOffline || phone.state == "online"),
                        onClick = { expanded = false; onSelect(phone.deviceId) },
                    )
                }
                if (creating && unavailable) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.try_again)) },
                        onClick = { expanded = false; onRefresh() })
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.phone_control_settings_entry)) },
                    onClick = {
                        expanded = false
                        showSettings = true
                    },
                )
            }
        }
        if (selected != null) {
            TextButton(enabled = !saving, onClick = { onSelect(null) }) {
                Text(stringResource(if (creating) R.string.phone_clear_selection else R.string.phone_stop_control), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (showSettings) {
        PhoneControlPage(onDismiss = { showSettings = false; onRefresh() })
    }
}

@Composable
private fun phoneDotColor(phone: ConversationPhone, unavailable: Boolean): Color = when {
    unavailable -> MaterialTheme.colorScheme.outline
    phone.state == "online" -> Color(0xFF2E9E5B)
    phone.state == "busy" -> Color(0xFFD98A1A)
    else -> MaterialTheme.colorScheme.outline
}

@Composable
private fun ConversationPhones.title(phone: ConversationPhone, unavailable: Boolean): String {
    val status = when {
        unavailable -> R.string.chats_presence_unavailable
        phone.state == "online" -> R.string.chats_presence_online
        phone.state == "busy" -> R.string.chats_presence_busy
        phone.state == "offline" -> R.string.chats_presence_offline
        phone.state == "locked" -> R.string.phone_locked
        phone.state == "accessibility_off" -> R.string.phone_accessibility_off
        else -> R.string.chats_presence_unavailable
    }
    return "${label(phone)} · ${stringResource(status)}"
}
