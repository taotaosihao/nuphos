package ai.nuphos.android.ui.profile

import ai.nuphos.android.R
import ai.nuphos.phonecontrol.PhoneStorage
import ai.nuphos.phonecontrol.R as PhoneControlR
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun StorageFolderPage(onClose: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allowed = Environment.isExternalStorageManager()
    }
    var stack by remember { mutableStateOf(emptyList<File>()) }
    val current = stack.lastOrNull()
    var unavailable by remember(current) { mutableStateOf(false) }
    var folders by remember(current) { mutableStateOf<List<File>?>(null) }
    LaunchedEffect(allowed, current) {
        if (!allowed) return@LaunchedEffect
        try {
            folders = withContext(Dispatchers.IO) {
                if (current == null) PhoneStorage.roots(context) else PhoneStorage.directories(context, current)
            }
            unavailable = current == null && folders.isNullOrEmpty()
        } catch (_: IOException) {
            unavailable = true
        } catch (_: SecurityException) {
            unavailable = true
        }
    }
    PushedPage(
        title = stringResource(R.string.phone_storage_browse),
        onBack = { if (stack.isEmpty()) onClose() else stack = stack.dropLast(1) },
    ) {
        if (!allowed) {
            Text(stringResource(R.string.phone_storage_explain), Modifier.padding(20.dp))
            Button(
                onClick = {
                    try {
                        settings.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:${context.packageName}")))
                    } catch (_: ActivityNotFoundException) {
                        settings.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            ) { Text(stringResource(R.string.phone_control_perm_settings)) }
        } else {
            if (current != null) {
                Text(current.path, Modifier.padding(20.dp), style = MaterialTheme.typography.bodyMedium)
                Button(
                    onClick = { if (PhoneStorage.select(context, current)) onClose() else unavailable = true },
                    enabled = folders != null && !unavailable,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                ) { Text(stringResource(R.string.phone_storage_use)) }
            }
            if (unavailable) Text(stringResource(PhoneControlR.string.file_unavailable), Modifier.padding(20.dp))
            else if (folders == null) CircularProgressIndicator(Modifier.padding(20.dp))
            else key(current) {
                LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(folders.orEmpty(), key = { it.path }) { dir ->
                        ProfileAction(
                            label = if (current == null) dir.path else dir.name,
                            disclosure = true,
                            onClick = { stack = stack + dir },
                        )
                    }
                }
            }
        }
    }
}
