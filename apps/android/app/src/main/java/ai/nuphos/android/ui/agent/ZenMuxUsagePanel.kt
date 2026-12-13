package ai.nuphos.android.ui.agent

import ai.nuphos.android.R
import ai.nuphos.android.data.ManagerKeyRejected
import ai.nuphos.android.data.UsageRateLimited
import ai.nuphos.android.data.ZenMuxKeyStore
import ai.nuphos.android.data.ZenMuxUsage
import ai.nuphos.android.data.ZenMuxWindow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Both the inventory and sign-in sheet refer to the same account's usage. */
@Composable
internal fun rememberZenMuxPanel(account: String): @Composable () -> Unit {
    val context = LocalContext.current
    val store = remember(account) { ZenMuxKeyStore(context, account) }
    val scope = rememberCoroutineScope()
    var saved by remember(store) { mutableStateOf(false) }
    var busy by remember(store) { mutableStateOf(false) }
    var editing by remember(store) { mutableStateOf(false) }
    var usage by remember(store) { mutableStateOf<ZenMuxUsage?>(null) }
    var failure by remember(store) { mutableStateOf<Int?>(null) }

    fun update(replacement: String? = null, remove: Boolean = false) {
        if (busy) return
        busy = true
        failure = null
        scope.launch {
            try {
                if (remove) {
                    store.remove()
                    saved = false
                    usage = null
                } else {
                    saved = store.hasKey()
                    if (saved || replacement != null) {
                        usage = store.refresh(replacement)
                        saved = true
                    }
                }
                editing = false
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: ManagerKeyRejected) {
                failure = R.string.zenmux_invalid
            } catch (_: UsageRateLimited) {
                failure = R.string.zenmux_limit
            } catch (_: Exception) {
                failure = R.string.storetext_runtimes_usage_unavailable
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(store) { update() }
    if (editing) {
        var input by remember(store) { mutableStateOf("") }
        fun close() { if (!busy) { editing = false; failure = null } }
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = ::close,
            title = { Text(stringResource(R.string.zenmux_key)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.zenmux_help))
                    OutlinedTextField(
                        value = input, onValueChange = { input = it }, enabled = !busy,
                        singleLine = true, label = { Text("Manager Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    failure?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                    if (saved) TextButton(onClick = { update(remove = true) }, enabled = !busy) {
                        Text(stringResource(R.string.vault_remove), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { update(input.trim()) }, enabled = !busy && input.isNotBlank()) {
                    Text(stringResource(R.string.agent_save))
                }
            },
            dismissButton = { TextButton(onClick = ::close, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
        )
    }

    return {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { failure = null; editing = true }, enabled = !busy) {
                    Text(stringResource(if (saved) R.string.zenmux_usage else R.string.zenmux_key))
                }
                if (saved) TextButton(onClick = { update() }, enabled = !busy) {
                    Text(stringResource(R.string.agent_refresh))
                }
            }
            if (busy && !editing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!editing && failure != null) {
                Text(stringResource(checkNotNull(failure)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            } else usage?.let {
                WindowUsage(stringResource(R.string.zenmux_hours), it.hours)
                WindowUsage(stringResource(R.string.zenmux_week), it.week)
            }
        }
    }
}

@Composable
private fun WindowUsage(label: String, window: ZenMuxWindow) {
    val format = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }
    val percent = NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 }.format(window.fraction)
    val reset = window.resetsAt?.let { raw ->
        runCatching { Instant.parse(raw).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm")) }.getOrNull()
    }
    Text("$label · $percent · ${format.format(window.used)} / ${format.format(window.limit)} Flows", style = MaterialTheme.typography.labelMedium)
    LinearProgressIndicator(progress = { window.fraction.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
    val left = stringResource(R.string.zenmux_left, format.format(window.remaining))
    Text(if (reset == null) left else "$left · " + stringResource(R.string.zenmux_reset, reset),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
