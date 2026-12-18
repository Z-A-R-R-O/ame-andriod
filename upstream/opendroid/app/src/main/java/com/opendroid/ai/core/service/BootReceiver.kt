package com.opendroid.ai.core.service

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.aora.AlwaysAliveHealthStore
import com.opendroid.ai.core.voice.WakeEngineConfig
import com.opendroid.ai.core.voice.WakePhraseMode
import com.opendroid.ai.core.voice.WakePronunciation
import com.opendroid.ai.core.voice.WakeSensitivity

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val act = intent?.action ?: return
        if (context == null || (act != Intent.ACTION_BOOT_COMPLETED && act != Intent.ACTION_MY_PACKAGE_REPLACED)) {
            return
        }
        val persisted = AlwaysAliveHealthStore.read(context)
        val micGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            AlwaysAliveHealthStore.recordEvent(
                context,
                event = "BOOT_SKIPPED_NO_MIC_PERM ($act)",
                bootNote = "Microphone permission not granted at $act"
            )
            return
        }
        if (!persisted.alwaysAliveEnabled) {
            AlwaysAliveHealthStore.recordEvent(
                context,
                event = "BOOT_STANDBY_OFF ($act)",
                bootNote = "Always Alive is disabled by owner"
            )
            return
        }

        val wakeCfg = WakeEngineConfig(
            phraseMode = runCatching { WakePhraseMode.valueOf(persisted.phraseModeName) }.getOrDefault(WakePhraseMode.BOTH),
            pronunciation = runCatching { WakePronunciation.valueOf(persisted.pronunciationName) }.getOrDefault(WakePronunciation.AH_MEH),
            sensitivity = runCatching { WakeSensitivity.valueOf(persisted.sensitivityName) }.getOrDefault(WakeSensitivity.BALANCED)
        )
        runCatching {
            AoraSentinelService.startOrConfigure(context, wakeCfg, speakerGuard = false)
            OpenDroidService.start(context)
        }.onSuccess {
            AlwaysAliveHealthStore.recordEvent(
                context,
                event = "BOOT_RECOVERY_STARTED ($act)",
                incrementRecovery = true,
                bootNote = "Started :aora & OpenDroidService on $act"
            )
        }.onFailure { err ->
            AlwaysAliveHealthStore.recordEvent(
                context,
                event = "BOOT_BLOCKED_BY_OS (${err.javaClass.simpleName})",
                micError = err.message,
                bootNote = "Blocked by Android background FGS rule (${err.javaClass.simpleName}); open app or grant Assistant role"
            )
        }
    }
}
