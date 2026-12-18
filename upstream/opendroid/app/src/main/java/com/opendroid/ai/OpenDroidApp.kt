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
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@HiltAndroidApp
class OpenDroidApp : Application() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface MainProcessDependencies {
        fun lazyPoisonedMemoryCleanup(): dagger.Lazy<LegacyPoisonedMemoryCleanup>
        fun lazyPersonalGrowthEngine(): dagger.Lazy<PersonalGrowthEngine>
        fun lazyCrashLogRepository(): dagger.Lazy<CrashLogRepository>
        fun legacyPreferenceMigration(): LegacyPreferenceMigration
        fun lazySettingsRepository(): dagger.Lazy<SettingsRepository>
        fun lazyLiteRTProvider(): dagger.Lazy<LiteRTLMProvider>
        fun lazyKokoroTts(): dagger.Lazy<OfflineKokoroTtsPort>
        fun lazyLlmProviderFactory(): dagger.Lazy<LLMProviderFactory>
    }

    private val deps: MainProcessDependencies by lazy {
        EntryPointAccessors.fromApplication(this, MainProcessDependencies::class.java)
    }

    val settingsRepository: dagger.Lazy<SettingsRepository>
        get() = deps.lazySettingsRepository()

    val llmProviderFactory: dagger.Lazy<LLMProviderFactory>
        get() = deps.lazyLlmProviderFactory()

    private val appScope by lazy { CoroutineScope(Dispatchers.IO + SupervisorJob()) }

    @Volatile
    private var cachedDeviceMetadata: DeviceMetadata? = null

    // Keep the cached LiteRT engine warm across alternating cloud/offline turns; unload after
    // 120s continuously off on-device modes or immediately on OS memory pressure.
    private val engineReleaseMonitor by lazy {
        OnDeviceEngineReleaseMonitor(
            scope = appScope,
            releaseDelayMs = 120_000L
        ) { deps.lazyLiteRTProvider().get().releaseEngine() }
    }

    override fun onCreate() {
        super.onCreate()
        if (isSentinelProcess()) {
            // AORA-001 ZERO: keep isolated `:aora` sentinel strictly lightweight with zero Hilt,
            // Room, migration, LLM, TTS, or background cleanup initialization.
            return
        }

        // Install crash handler immediately while keeping Room/PackageManager resolution lazy.
        installCrashHandler()

        // Retire legacy preference files off the main thread; splash & onboarding await it.
        deps.legacyPreferenceMigration().start()

        appScope.launch {
            if (cachedDeviceMetadata == null) {
                runCatching { cachedDeviceMetadata = DeviceMetadata.fromContext(this@OpenDroidApp) }
            }
            try {
                deps.lazyPoisonedMemoryCleanup().get().cleanPoisonedMemories()
            } catch (_: Exception) {
            }
            try {
                deps.lazyPersonalGrowthEngine().get().pruneDuplicateRoutineMemories()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to collapse duplicate routine memories", e)
            }
            engineReleaseMonitor.watch(
                deps.lazySettingsRepository().get().llmConfig.map { cfg ->
                    val usesOnDevicePool = cfg.modelExecutionMode in setOf(
                        com.opendroid.ai.core.cognition.ModelExecutionMode.SMART_AUTO,
                        com.opendroid.ai.core.cognition.ModelExecutionMode.HYBRID,
                        com.opendroid.ai.core.cognition.ModelExecutionMode.PARALLEL,
                        com.opendroid.ai.core.cognition.ModelExecutionMode.COUNCIL,
                        com.opendroid.ai.core.cognition.ModelExecutionMode.RACE,
                        com.opendroid.ai.core.cognition.ModelExecutionMode.FAILOVER
                    )
                    if (usesOnDevicePool) "LiteRT-LM (On-device)" else cfg.activeProvider
                }
            )
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (isSentinelProcess()) return
        engineReleaseMonitor.onTrimMemory(level)
        if (deps.lazyKokoroTts().get().isLoaded) {
            deps.lazyKokoroTts().get().onTrimMemory(level)
        }
    }

    private fun isSentinelProcess(): Boolean {
        val processName = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            runCatching {
                java.io.File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n', '\r')
            }.getOrDefault("")
        }
        return processName.endsWith(":aora")
    }

    private fun installCrashHandler() {
        try {
            val lazySink = object : CrashLogSink {
                override fun record(record: CrashLogRecord) {
                    deps.lazyCrashLogRepository().get().record(record)
                }

                override fun prune(keepMostRecent: Int) {
                    deps.lazyCrashLogRepository().get().prune(keepMostRecent)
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
