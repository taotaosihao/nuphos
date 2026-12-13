package ai.nuphos.android.ui.agent

import ai.nuphos.android.R
import ai.nuphos.android.data.UsageRateLimited
import ai.nuphos.android.data.ZenMuxModel
import ai.nuphos.android.data.ZenMuxModels
import ai.nuphos.android.data.ZenMuxSelection
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.nuphos.android.ui.profile.PushedPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ZenMuxModelPicker(account: String, input: String? = null, onPicked: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    val store = remember(account) { ZenMuxSelection(context, account) }
    var open by remember(account) { mutableStateOf(false) }
    var current by remember(store) { mutableStateOf<ZenMuxSelection.Current?>(null) }
    var failure by remember(store) { mutableStateOf(false) }
    var revision by remember(store) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(store, revision) {
        try {
            current = withContext(Dispatchers.IO) { store.read() }
            failure = false
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failure = true
        }
    }
    val selection = current
    TextButton(onClick = { if (failure) revision++ else open = true }, enabled = selection != null || failure) {
        Text(stringResource(if (failure) R.string.try_again else R.string.zenmux_models))
        if (selection != null && selection.ids.isNotEmpty()) Text(" · ${selection.ids.size}")
    }
    if (failure) Text(stringResource(R.string.storetext_models_load_failed), color = MaterialTheme.colorScheme.error)
    if (open && selection != null) {
        var saving by remember { mutableStateOf(false) }
        var saveError by remember { mutableStateOf(false) }
        PushedPage(title = stringResource(R.string.zenmux_models), onBack = { if (!saving) open = false }) {
            val typed = remember { input?.let(ZenMuxModels::ids)?.takeIf(ZenMuxModels::valid) }
            ModelChoices(if (typed == null) selection else selection.copy(ids = typed), onPicked != null, saving, saveError) { ids ->
                saving = true
                scope.launch {
                    try {
                        if (onPicked == null) {
                            withContext(Dispatchers.IO) { store.save(ids, selection) }
                        } else {
                            onPicked(ids.joinToString(","))
                        }
                        current = selection.copy(ids = ids)
                        open = false
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        saveError = true
                        revision++
                    } finally {
                        saving = false
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.ModelChoices(
    initial: ZenMuxSelection.Current,
    signingIn: Boolean,
    saving: Boolean,
    saveError: Boolean,
    onDone: (List<String>) -> Unit,
) {
    val list = rememberLazyListState()
    var adding by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var selected by remember(initial) { mutableStateOf(initial.ids) }
    var catalog by remember { mutableStateOf<List<ZenMuxModel>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(refresh) {
        busy = true
        error = null
        try {
            catalog = ZenMuxModels.fetch()
            if (catalog.isEmpty()) error = R.string.storetext_models_none
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: UsageRateLimited) {
            error = R.string.zenmux_limit
        } catch (_: Exception) {
            error = R.string.storetext_models_load_failed
        } finally {
            busy = false
        }
    }
    val rows = remember(query, catalog, selected) {
        val indexed = catalog.associateBy { it.id }
        val chosen = selected.map { indexed[it] ?: ZenMuxModel(it, it, it.substringBefore('/')) }
        (chosen + catalog.filterNot { it.id in selected }).filter { it.matches(query) }
    }
    if (adding) {
        var input by remember { mutableStateOf("") }
        val merged = ZenMuxModels.addCustom(selected, input)
        val invalid = input.isNotBlank() && merged == null
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(stringResource(R.string.zenmux_custom)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.zenmux_manual))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text("Model ID") },
                        placeholder = { Text("vendor/model:route") },
                        isError = invalid,
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None,
                            keyboardType = KeyboardType.Ascii,
                        ),
                    )
                    if (invalid) Text(stringResource(R.string.zenmux_custom_error),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = merged != null, onClick = {
                    if (merged != null) {
                        val index = selected.size
                        selected = merged
                        query = ""
                        adding = false
                        list.requestScrollToItem(index)
                    }
                }) { Text(stringResource(R.string.done)) }
            },
            dismissButton = {
                TextButton(onClick = { adding = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    val padding = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
    Column(padding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(query, { query = it; list.requestScrollToItem(0) }, Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text(stringResource(R.string.zenmux_search)) })
        Text(stringResource(R.string.zenmux_catalog_note), style = MaterialTheme.typography.bodySmall)
        if (!signingIn) Text(stringResource(if (initial.active) R.string.zenmux_new_sessions else R.string.zenmux_draft),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("${rows.size} · ${selected.size}/${ZenMuxModels.MAX}", Modifier.weight(1f))
            TextButton({ adding = true }, enabled = !saving && selected.size < ZenMuxModels.MAX) {
                Text(stringResource(R.string.zenmux_custom))
            }
            TextButton({ refresh++ }, enabled = !busy) { Text(stringResource(R.string.agent_refresh)) }
            Button({ onDone(selected) }, enabled = !saving && ZenMuxModels.valid(selected)) {
                Text(stringResource(if (signingIn) R.string.done else R.string.agent_save))
            }
        }
        if (busy || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (saveError) Text(stringResource(R.string.storetext_models_change_failed), color = MaterialTheme.colorScheme.error)
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth().imePadding(), state = list) {
        items(rows, key = { it.id }) { model ->
            val checked = model.id in selected
            val custom = checked && catalog.none { it.id == model.id }
            val enabled = !saving && (checked || ZenMuxModels.valid(selected + model.id))
            ListItem(
                headlineContent = { Text(if (custom) stringResource(R.string.zenmux_custom) else model.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(model.id) },
                leadingContent = { Checkbox(checked, onCheckedChange = null, enabled = enabled) },
                trailingContent = if (model.id == selected.firstOrNull()) {
                    { Text(stringResource(R.string.zenmux_default), color = MaterialTheme.colorScheme.primary) }
                } else null,
                modifier = Modifier.clickable(enabled = enabled) {
                    selected = if (checked) selected - model.id else selected + model.id
                },
            )
        }
    }
}
