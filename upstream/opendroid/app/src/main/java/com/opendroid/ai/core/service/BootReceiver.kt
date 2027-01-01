package com.opendroid.ai.core.service

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.aora.AlwaysAliveHealthStore
import com.opendroid.ai.core.aora.MicStartDecision
import com.opendroid.ai.core.aora.SentinelMicStartPolicy
import com.opendroid.ai.core.voice.WakeEngineConfig
import com.opendroid.ai.core.voice.WakePhraseMode
import com.opendroid.ai.core.voice.WakePronunciation
import com.opendroid.ai.core.voice.WakeSensitivity

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val act = intent?.action ?: return
        if (!com.opendroid.ai.core.voice.VoiceSubsystemPolicy.VOICE_ENABLED) {
            return
        }
        if (context == null || (act != Intent.ACTION_BOOT_COMPLETED && act != Intent.ACTION_MY_PACKAGE_REPLACED)) {
            return
        }
        val micSafety = AlwaysAliveHealthStore.readMicSafetyState(context)
        val persisted = runCatching { AlwaysAliveHealthStore.read(context) }.getOrElse {
            AlwaysAliveHealthStore.recordEvent(
                context,
                event = "BOOT_SKIPPED_STATE_ERROR ($act)",
                bootNote = "Failed to read persisted health state at $act"
            )
            return
        }
        val micGranted = runCatching {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        when (SentinelMicStartPolicy.evaluate(micSafety, micGranted, persisted.alwaysAliveEnabled)) {
            MicStartDecision.DENY_AMBIGUOUS_STATE -> {
                AlwaysAliveHealthStore.recordEvent(
                    context,
                    event = "BOOT_SKIPPED_MIC_STATE_AMBIGUOUS ($act)",
                    micError = micSafety.reason,
                    bootNote = "Fail-closed: ambiguous mic-off state at $act"
                )
                return
            }
            MicStartDecision.DENY_MIC_OFF -> {
                AlwaysAliveHealthStore.recordEvent(
                    context,
                    event = "BOOT_SKIPPED_MIC_OFF ($act)",
                    bootNote = "Microphone is durably turned off at $act"
                )
                return
            }
            MicStartDecision.DENY_PERMISSION_MISSING -> {
                AlwaysAliveHealthStore.recordEvent(
                    context,
                    event = "BOOT_SKIPPED_NO_MIC_PERM ($act)",
                    bootNote = "Microphone permission not granted at $act"
                )
                return
            }
            MicStartDecision.DENY_DISABLED -> {
                AlwaysAliveHealthStore.recordEvent(
                    context,
                    event = "BOOT_STANDBY_OFF ($act)",
                    bootNote = "Always Alive is disabled by owner"
                )
                return
            }
            MicStartDecision.ALLOW -> Unit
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
