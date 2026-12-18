package com.opendroid.ai.core.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.opendroid.ai.MainActivity
import com.opendroid.ai.R
import com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit

/**
 * AORA-004 OMNIPRESENT — Standard public Android Digital Assistant (`RoleManager.ROLE_ASSISTANT`).
 *
 * Strictly uses public Android `VoiceInteractionService` APIs. Does not claim privileged system
 * hotword (`AlwaysOnHotwordDetector` / `SoundTrigger`), which requires OEM `signature|privileged`
 * permissions (`MANAGE_SOUND_TRIGGER` / `CAPTURE_AUDIO_HOTWORD`).
 */
class AmeVoiceInteractionService : VoiceInteractionService() {

    override fun onReady() {
        super.onReady()
        // Assistant role became active; do not force microphone capture unless user enabled wake.
    }
}

/**
 * Session factory invoked by Android system when Zarro invokes the Digital Assistant gesture
 * (power-button hold / corner swipe / home long-press).
 */
class AmeVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        AmeVoiceInteractionSession(this)
}

/**
 * Calm monochrome PHANTOM assistant sheet complying strictly with Android lockscreen security.
 * Sensitive device actions remain disabled while keyguard is locked.
 */
class AmeVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    @SuppressLint("SetTextI18n")
    override fun onCreateContentView(): View {
        val dp = { v: Int ->
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                v.toFloat(),
                context.resources.displayMetrics
            ).toInt()
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(22))
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                setColor(0xFF101012.toInt())
                cornerRadii = floatArrayOf(
                    dp(24).toFloat(), dp(24).toFloat(),
                    dp(24).toFloat(), dp(24).toFloat(),
                    0f, 0f, 0f, 0f
                )
                setStroke(1, 0x2AFFFFFF)
            }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }

        val butterfly = ImageView(context).apply {
            setImageResource(R.drawable.ic_notification_ame)
            setColorFilter(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(10)
            }
        }

        val locked = AoraHardwareCapabilityAudit.isSensitiveActionBlockedWhileLocked(context)
        val title = TextView(context).apply {
            text = if (locked) "Ameila · Locked Standby" else "Ameila · Ready"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

        headerRow.addView(butterfly)
        headerRow.addView(title)
        root.addView(headerRow)

        val subtitle = TextView(context).apply {
            text = if (locked) {
                "Unlock Samsung Galaxy S24 before executing private or sensitive actions."
            } else {
                "Tap to speak with Ameila or open full workspace."
            }
            setTextColor(0xB3FFFFFF.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(14))
        }
        root.addView(subtitle)

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val speakButton = TextView(context).apply {
            text = if (locked) "Safe Voice Query" else "Speak Now"
            setTextColor(0xFF101012.toInt())
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(20).toFloat()
            }
            setOnClickListener {
                runCatching {
                    val intent = Intent(context, OpenDroidService::class.java).apply {
                        action = OpenDroidService.ACTION_TRIGGER_RECORD
                    }
                    context.startService(intent)
                }
                hide()
            }
        }

        val openAppButton = TextView(context).apply {
            text = "Open AME"
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                setColor(0x1FFFFFFF)
                cornerRadius = dp(20).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(10)
            }
            setOnClickListener {
                runCatching {
                    val launch = Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startAssistantActivity(launch)
                }
                hide()
            }
        }

        buttonRow.addView(speakButton)
        if (!locked) {
            buttonRow.addView(openAppButton)
        }
        root.addView(buttonRow)
        return root
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
    }
}
