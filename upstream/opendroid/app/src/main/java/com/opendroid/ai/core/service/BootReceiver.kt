package com.opendroid.ai.core.service

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED && context != null) {
            val micGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            // ForegroundStart safely downgrades/stops when background FGS mic restrictions apply
            // on Android 14+/17 unless granted Assistant role or battery exemption.
            if (micGranted) {
                runCatching { OpenDroidService.start(context) }
            }
        }
    }
}
