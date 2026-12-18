package com.opendroid.ai.core.voice

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Runtime RECORD_AUDIO permission check backed by Android ContextCompat.
 */
class AndroidMicPermissionChecker(private val context: Context) : MicPermissionChecker {
    override fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
}

/**
 * Manages transient Android audio focus for foreground speech capture and TTS playback.
 */
class AndroidAudioFocusController(context: Context) : AudioFocusController {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var activeFocusRequest: AudioFocusRequest? = null
    private var activeCallback: ((AudioFocusStatus) -> Unit)? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        val status = when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> AudioFocusStatus.GRANTED
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusStatus.LOST_TRANSIENT
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> AudioFocusStatus.LOST_TRANSIENT_DUCK
            AudioManager.AUDIOFOCUS_LOSS -> AudioFocusStatus.LOST
            else -> return@OnAudioFocusChangeListener
        }
        activeCallback?.invoke(status)
    }

    @Synchronized
    override fun requestFocus(
        forSpeechOutput: Boolean,
        onFocusChanged: (AudioFocusStatus) -> Unit
    ): Boolean {
        val manager = audioManager ?: run {
            activeCallback = onFocusChanged
            return true
        }
        activeFocusRequest?.let { prior ->
            manager.abandonAudioFocusRequest(prior)
            activeFocusRequest = null
        }
        activeCallback = onFocusChanged
        val gainType = if (forSpeechOutput) {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        } else {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
        }
        val usage = if (forSpeechOutput) {
            AudioAttributes.USAGE_ASSISTANT
        } else {
            AudioAttributes.USAGE_VOICE_COMMUNICATION
        }
        val contentType = if (forSpeechOutput) {
            AudioAttributes.CONTENT_TYPE_SPEECH
        } else {
            AudioAttributes.CONTENT_TYPE_UNKNOWN
        }
        val request = AudioFocusRequest.Builder(gainType)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(contentType)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        val granted = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) {
            activeFocusRequest = request
        }
        return granted
    }

    @Synchronized
    override fun abandonFocus() {
        val manager = audioManager
        val request = activeFocusRequest
        activeFocusRequest = null
        activeCallback = null
        if (manager != null && request != null) {
            manager.abandonAudioFocusRequest(request)
        }
    }

    override fun blockedFocusReason(): String = when (audioManager?.mode) {
        AudioManager.MODE_IN_CALL,
        AudioManager.MODE_IN_COMMUNICATION,
        AudioManager.MODE_CALL_SCREENING -> "Paused during active phone or voice call"
        AudioManager.MODE_RINGTONE -> "Paused during incoming call ringtone"
        else -> "Blocked by another app holding exclusive audio focus"
    }
}

/**
 * Monitors Bluetooth, wired headset, and becoming-noisy route changes on Android.
 */
class AndroidAudioRouteMonitor(context: Context) : AudioRouteMonitor {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var started = false
    private var listener: ((AudioRoute, Boolean) -> Unit)? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var routeReceiver: BroadcastReceiver? = null
    private var currentRoute: AudioRoute = AudioRoute.BUILTIN

    @Synchronized
    override fun start(onRouteChanged: (route: AudioRoute, disruptiveDisconnect: Boolean) -> Unit) {
        listener = onRouteChanged
        if (started) {
            onRouteChanged(detectRoute(), false)
            return
        }
        started = true
        currentRoute = detectRoute()
        onRouteChanged(currentRoute, false)

        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                publishRouteChange(disruptiveDisconnect = false)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                val removedExternal = removedDevices.orEmpty().any { isExternalAudioDevice(it.type) }
                publishRouteChange(disruptiveDisconnect = removedExternal)
            }
        }
        deviceCallback = callback
        audioManager?.registerAudioDeviceCallback(callback, mainHandler)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                        publishRouteChange(disruptiveDisconnect = true)
                    }
                    AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED -> {
                        val scoState = intent.getIntExtra(
                            AudioManager.EXTRA_SCO_AUDIO_STATE,
                            AudioManager.SCO_AUDIO_STATE_ERROR
                        )
                        val disconnected = currentRoute == AudioRoute.BLUETOOTH &&
                            scoState == AudioManager.SCO_AUDIO_STATE_DISCONNECTED
                        publishRouteChange(disruptiveDisconnect = disconnected)
                    }
                }
            }
        }
        routeReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
        }
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    @Synchronized
    override fun stop() {
        if (!started) return
        started = false
        listener = null
        deviceCallback?.let { cb ->
            runCatching { audioManager?.unregisterAudioDeviceCallback(cb) }
        }
        deviceCallback = null
        routeReceiver?.let { receiver ->
            runCatching { appContext.unregisterReceiver(receiver) }
        }
        routeReceiver = null
    }

    private fun publishRouteChange(disruptiveDisconnect: Boolean) {
        val next = detectRoute()
        val cb = synchronized(this) {
            currentRoute = next
            listener
        }
        cb?.invoke(next, disruptiveDisconnect)
    }

    private fun detectRoute(): AudioRoute {
        val devices = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        var hasWired = false
        for (device in devices) {
            when (device.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER -> return AudioRoute.BLUETOOTH
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET -> hasWired = true
                else -> Unit
            }
        }
        return if (hasWired) AudioRoute.WIRED_HEADSET else AudioRoute.BUILTIN
    }

    private fun isExternalAudioDevice(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET -> true
        else -> false
    }
}
