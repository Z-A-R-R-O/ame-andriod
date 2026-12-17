package com.opendroid.ai

import android.app.Application
import android.util.Log
import com.opendroid.ai.core.crash.CrashLogRecord
import com.opendroid.ai.core.crash.CrashLogRecorder
import com.opendroid.ai.core.crash.CrashLogSink
import com.opendroid.ai.core.crash.DeviceMetadata
import com.opendroid.ai.core.crash.OpenDroidCrashHandler
import com.opendroid.ai.core.llm.OnDeviceEngineReleaseMonitor
import com.opendroid.ai.core.llm.LLMProviderFactory
import com.opendroid.ai.core.llm.providers.LiteRTLMProvider
import com.opendroid.ai.core.memory.LegacyPoisonedMemoryCleanup
import com.opendroid.ai.core.memory.graph.PersonalGrowthEngine
import com.opendroid.ai.core.security.LegacyPreferenceMigration
import com.opendroid.ai.core.voice.OfflineKokoroTtsPort
import com.opendroid.ai.data.crash.CrashLogRepository
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class OpenDroidApp : Application() {

    @Inject
    lateinit var legacyPoisonedMemoryCleanup: dagger.Lazy<LegacyPoisonedMemoryCleanup>

    @Inject
    lateinit var personalGrowthEngine: dagger.Lazy<PersonalGrowthEngine>

    @Inject
    lateinit var crashLogRepository: dagger.Lazy<CrashLogRepository>

    @Inject
    lateinit var legacyPreferenceMigration: LegacyPreferenceMigration

    @Inject
    lateinit var settingsRepository: dagger.Lazy<SettingsRepository>

    @Inject
    lateinit var liteRTProvider: dagger.Lazy<LiteRTLMProvider>

    @Inject
    lateinit var kokoroTts: dagger.Lazy<OfflineKokoroTtsPort>

    @Inject
    lateinit var llmProviderFactory: dagger.Lazy<LLMProviderFactory>

    private val appScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile
    private var cachedDeviceMetadata: DeviceMetadata? = null

    // The cached LiteRT engine keeps its whole model mapped; drop it when it is not needed.
    private val engineReleaseMonitor by lazy {
        OnDeviceEngineReleaseMonitor(appScope) { liteRTProvider.get().releaseEngine() }
    }

    override fun onCreate() {
        super.onCreate()

        // Install crash handler immediately while keeping Room/PackageManager resolution lazy.
        installCrashHandler()

        // Retire legacy preference files off the main thread; splash & onboarding await it.
        legacyPreferenceMigration.start()

        appScope.launch {
            if (cachedDeviceMetadata == null) {
                runCatching { cachedDeviceMetadata = DeviceMetadata.fromContext(this@OpenDroidApp) }
            }
            try {
                legacyPoisonedMemoryCleanup.get().cleanPoisonedMemories()
            } catch (_: Exception) {
            }
            try {
                personalGrowthEngine.get().pruneDuplicateRoutineMemories()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to collapse duplicate routine memories", e)
            }
            engineReleaseMonitor.watch(settingsRepository.get().llmConfig.map { it.activeProvider })
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        engineReleaseMonitor.onTrimMemory(level)
        if (kokoroTts.get().isLoaded) {
            kokoroTts.get().onTrimMemory(level)
        }
    }

    private fun installCrashHandler() {
        try {
            val lazySink = object : CrashLogSink {
                override fun record(record: CrashLogRecord) {
                    crashLogRepository.get().record(record)
                }

                override fun prune(keepMostRecent: Int) {
                    crashLogRepository.get().prune(keepMostRecent)
                }
            }
            val metadata = cachedDeviceMetadata ?: runCatching {
                DeviceMetadata.fromContext(this).also { cachedDeviceMetadata = it }
            }.getOrElse {
                DeviceMetadata(
                    appVersionName = BuildConfig.VERSION_NAME,
                    appVersionCode = BuildConfig.VERSION_CODE.toLong(),
                    androidRelease = android.os.Build.VERSION.RELEASE ?: "unknown",
                    androidSdkInt = android.os.Build.VERSION.SDK_INT,
                    deviceManufacturer = android.os.Build.MANUFACTURER ?: "unknown",
                    deviceModel = android.os.Build.MODEL ?: "unknown"
                )
            }
            val recorder = CrashLogRecorder(
                sink = lazySink,
                metadata = metadata,
                onRecordingFailed = { Log.e(TAG, "Failed to record crash", it) }
            )
            OpenDroidCrashHandler.install(recorder)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to install crash handler", t)
        }
    }

    private companion object {
        const val TAG = "OpenDroidApp"
    }
}
