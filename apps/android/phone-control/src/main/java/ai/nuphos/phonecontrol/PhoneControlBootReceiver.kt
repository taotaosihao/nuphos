package ai.nuphos.phonecontrol

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

internal class PhoneControlBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            PhoneControlHost.ensureRunningIfEnabled(context)
        }
    }
}
