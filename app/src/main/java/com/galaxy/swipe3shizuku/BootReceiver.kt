package com.galaxy.swipe3shizuku

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        try {
            context.startForegroundService(Intent(context, GeteventService::class.java))
        } catch (e: Exception) {
            Log.w("BootReceiver", "could not start service at boot", e)
        }
    }
}
