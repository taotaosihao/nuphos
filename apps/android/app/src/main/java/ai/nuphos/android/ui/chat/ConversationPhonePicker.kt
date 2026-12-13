package ai.nuphos.android.ui.chat

import ai.nuphos.android.R
import ai.nuphos.android.ui.theme.IosText
import ai.nuphos.android.ui.theme.NuphosRadius
import ai.nuphos.phonecontrol.PhoneControlHost
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * Lightweight attention banner shown in chat/bot screens only when an on-phone sensitive action
 * awaits user confirmation. No phone picker is shown in conversations or bots.
 */
@Composable
internal fun PhonePendingConfirmationBanner() {
    val pendingConfirmation by PhoneControlHost.hasPendingConfirmation.collectAsState(initial = false)
    if (!pendingConfirmation) return
    val context = LocalContext.current
    Surface(
        onClick = { PhoneControlHost.openPendingReview(context) },
        shape = NuphosRadius.card,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.phone_control_pending_banner),
                style = IosText.footnote,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.phone_control_pending_review),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}
