package ai.nuphos.android.ui.profile

import ai.nuphos.android.NuphosApplication
import ai.nuphos.android.R
import ai.nuphos.android.ui.screen.ScreenBotPreference
import ai.nuphos.android.ui.screen.screenBots
import ai.nuphos.phonecontrol.R as BallR
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun ScreenBotSetting() {
    val app = LocalContext.current.applicationContext as NuphosApplication
    val workspace = app.screenChats.workspace() ?: return
    val preference = remember(workspace) { ScreenBotPreference(app, workspace) }
    var selected by remember(preference) { mutableStateOf(preference.read()) }
    var choosing by remember(preference) { mutableStateOf(false) }
    val bots = screenBots(workspace.store.bots, workspace.team)
    val title = stringResource(BallR.string.ball_default_bot)
    val automatic = stringResource(BallR.string.ball_recent)
    ProfileDivider()
    ProfileAction(title, disclosure = true, subtitle = if (selected == null) automatic else
        bots.firstOrNull { it.sessionId == selected }?.displayTitle ?: stringResource(BallR.string.ball_missing_bot)
    ) { choosing = true }
    if (!choosing) return

    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(workspace) {
        workspace.store.loadChannels()
        loading = false
    }
    @Composable fun option(id: String?, label: String) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .selectable(selected == id, role = Role.RadioButton) {
                    if (app.screenChats.current(workspace)) {
                        preference.save(id)
                        selected = id
                    }
                    choosing = false
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected == id, onClick = null)
            Text(label, Modifier.padding(start = 12.dp))
        }
    }
    AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text(title) },
        text = {
            Column {
                Text(stringResource(BallR.string.ball_default_bot_hint))
                LazyColumn(Modifier.selectableGroup().heightIn(max = 360.dp)) {
                    item { option(null, automatic) }
                    items(bots, key = { it.sessionId }) { option(it.sessionId, it.displayTitle) }
                    if (bots.isEmpty()) item {
                        Text(stringResource(if (loading) R.string.chats_loading else R.string.chats_empty_title))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
