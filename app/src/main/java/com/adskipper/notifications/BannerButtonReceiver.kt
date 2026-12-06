package com.adskipper.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.adskipper.data.SettingsRepository
import com.adskipper.service.AdSkipperAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Кнопка «Отключить кнопку» в уведомлении. */
class BannerButtonReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BannerButtonNotifier.ACTION_DISABLE) return
        Log.i(TAG, "banner button disabled from notification")

        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SettingsRepository(appContext).setBannerCaptureButtonEnabled(false)
                AdSkipperAccessibilityService.instance?.onBannerButtonDisabled()
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "AdSkipper"
    }
}
