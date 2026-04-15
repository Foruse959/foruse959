package com.privakeyboard.fl.fl

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.privakeyboard.fl.core.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) {
            return
        }

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = AppContainer.settingsRepository(context).getSettings()
                FederatedSyncScheduler.schedule(context, settings)
            } finally {
                pending.finish()
            }
        }
    }
}
