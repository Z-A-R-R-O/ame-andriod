package com.opendroid.ai.di

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.speech.SpeechRecognizer
import com.opendroid.ai.core.security.AndroidProviderCredentialStore
import com.opendroid.ai.core.security.AndroidSensitiveMemoryStore
import com.opendroid.ai.core.security.AndroidUserProfileStore
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.core.security.SensitiveMemoryStore
import com.opendroid.ai.core.security.UserProfileStore
import com.opendroid.ai.core.settings.AndroidAppSettingsStore
import com.opendroid.ai.core.settings.AppSettingsStore
import com.opendroid.ai.core.voice.AndroidAudioFocusController
import com.opendroid.ai.core.voice.AndroidAudioRouteMonitor
import com.opendroid.ai.core.voice.AndroidMicPermissionChecker
import com.opendroid.ai.core.voice.AndroidWakeAudioSource
import com.opendroid.ai.core.voice.AudioAmplitudeMonitor
import com.opendroid.ai.core.voice.AudioFocusController
import com.opendroid.ai.core.voice.AudioRouteMonitor
import com.opendroid.ai.core.voice.AudioSessionCoordinator
import com.opendroid.ai.core.voice.CloudWhisperSpeechProvider
import com.opendroid.ai.core.voice.ExpressionAssetLibrary
import com.opendroid.ai.core.voice.LocalWakeWordDetector
import com.opendroid.ai.core.voice.LocalWhisperSpeechProvider
import com.opendroid.ai.core.voice.MediaPipeKokoroTtsEngine
import com.opendroid.ai.core.voice.MicPermissionChecker
import com.opendroid.ai.core.voice.OfflineKokoroTtsPort
import com.opendroid.ai.core.voice.OfflineWhisperDecoderPort
import com.opendroid.ai.core.voice.OmniVoiceAdaptiveController
import com.opendroid.ai.core.voice.OmniVoiceTtsEngine
import com.opendroid.ai.core.voice.RoutedNeuralTtsEngine
import com.opendroid.ai.core.voice.RoutedOfflineWhisperDecoder
import com.opendroid.ai.core.voice.RoutedSpeechRecognitionEngine
import com.opendroid.ai.core.voice.SherpaKokoroTtsEngine
import com.opendroid.ai.core.voice.SherpaOnlineSpeechDenoiser
import com.opendroid.ai.core.voice.SherpaSileroVad
import com.opendroid.ai.core.voice.SherpaStreamingZipformerEngine
import com.opendroid.ai.core.voice.SherpaWhisperDecoder
import com.opendroid.ai.core.voice.WhisperCppDecoder
import com.opendroid.ai.core.voice.SpeechDenoiserPort
import com.opendroid.ai.core.voice.SpeechModelId
import com.opendroid.ai.core.voice.SpeechModelManager
import com.opendroid.ai.core.voice.SpeechRecognitionEngine
import com.opendroid.ai.core.voice.SpeechRecognitionPort
import com.opendroid.ai.core.voice.StreamingPartialAsrPort
import com.opendroid.ai.core.voice.TextToSpeechEngine
import com.opendroid.ai.core.voice.TextToSpeechPort
import com.opendroid.ai.core.voice.VadPort
import com.opendroid.ai.core.voice.VoiceIdentityManager
import com.opendroid.ai.core.voice.VoiceModelManager
import com.opendroid.ai.core.voice.VoicePipelineTracer
import com.opendroid.ai.core.voice.WakeAudioHandoffBridge
import com.opendroid.ai.core.voice.WakeWordEnginePort
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.toSpeechRecognitionOptions
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference
import com.opendroid.ai.accessibility.AndroidCallFlowVerifier
import com.opendroid.ai.accessibility.CallFlowVerifier
import com.opendroid.ai.actions.AndroidMediaPlaybackVerifier
import com.opendroid.ai.actions.ActionDispatcher
import com.opendroid.ai.actions.MediaPlaybackVerifier
import com.opendroid.ai.core.agent.ActionSequenceExecutor
import com.opendroid.ai.core.agent.AgentLoop
import com.opendroid.ai.core.agent.ChatAgent
import com.opendroid.ai.core.llm.OnDeviceEngineReleaser
import com.opendroid.ai.core.llm.providers.LiteRTLMProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ResonanceSingletonEntryPoint {
    fun agentLoop(): AgentLoop
    fun audioCoordinator(): AudioSessionCoordinator
    fun omniVoiceTtsEngine(): OmniVoiceTtsEngine
    fun speechModelManager(): SpeechModelManager
    fun voicePipelineTracer(): VoicePipelineTracer
    fun conversationRepository(): ConversationRepository
    fun settingsRepository(): SettingsRepository
    fun originLocalEngine(): com.opendroid.ai.core.cognition.OriginLocalEngine
    fun prismOrchestrationEngine(): com.opendroid.ai.core.cognition.PrismOrchestrationEngine
    fun mnemosyneUltraEngine(): com.opendroid.ai.core.cognition.MnemosyneUltraEngine
    fun synapseAndChronosEngine(): com.opendroid.ai.core.cognition.SynapseAndChronosEngine
    fun dreamConsolidator(): com.opendroid.ai.core.cognition.DreamConsolidator
    fun hypermindCoordinator(): com.opendroid.ai.core.cognition.HypermindCoordinator
    fun liteRTLMProvider(): com.opendroid.ai.core.llm.providers.LiteRTLMProvider
    fun evolutionEngine(): com.opendroid.ai.core.cognition.EvolutionEngine
    fun aoraExperienceController(): com.opendroid.ai.core.aora.AoraExperienceController
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideContext(@ApplicationContext context: Context): Context {
        return context
    }

    @Provides
    @Singleton
    fun provideProviderCredentialStore(@ApplicationContext context: Context): ProviderCredentialStore {
        return AndroidProviderCredentialStore(context)
    }

    @Provides
    @Singleton
    fun provideUserProfileStore(@ApplicationContext context: Context): UserProfileStore {
        return AndroidUserProfileStore(context)
    }

    @Provides
    @Singleton
    fun provideSensitiveMemoryStore(@ApplicationContext context: Context): SensitiveMemoryStore {
        return AndroidSensitiveMemoryStore(context)
    }

    @Provides
    @Singleton
    fun provideAppSettingsStore(@ApplicationContext context: Context): AppSettingsStore {
        return AndroidAppSettingsStore(context)
    }

    @Provides
    @Singleton
    fun provideSocialCredentialStore(@ApplicationContext context: Context): com.opendroid.ai.core.security.SocialCredentialStore {
        return com.opendroid.ai.core.security.AndroidSocialCredentialStore(context)
    }

    @Provides
    @Singleton
    fun provideCallFlowVerifier(): CallFlowVerifier = AndroidCallFlowVerifier()

    @Provides
    @Singleton
    fun provideMediaPlaybackVerifier(): MediaPlaybackVerifier = AndroidMediaPlaybackVerifier()

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    // Lazy: LiteRTLMProvider itself depends on ModelRepository, which takes this releaser.
    @Provides
    @Singleton
    fun provideOnDeviceEngineReleaser(
        liteRTProvider: dagger.Lazy<LiteRTLMProvider>
    ): OnDeviceEngineReleaser = OnDeviceEngineReleaser { modelDir ->
        liteRTProvider.get().releaseIfLoadedFrom(modelDir)
    }

    @Provides
    @Singleton
    fun provideActionSequenceExecutor(
        actionDispatcher: dagger.Lazy<ActionDispatcher>
    ): ActionSequenceExecutor = ActionSequenceExecutor(
        executeAction = { action, params, context ->
            actionDispatcher.get().execute(action, params, context)
        },
        hasAction = { action -> actionDispatcher.get().hasAction(action) }
    )

    @Provides
    fun provideChatAgent(agentLoop: AgentLoop): ChatAgent = agentLoop

    @Provides
    @Singleton
    fun provideCognitiveOrchestrator(
        orchestrator: com.opendroid.ai.core.cognition.NexusCognitiveOrchestrator
    ): com.opendroid.ai.core.cognition.CognitiveOrchestrator = orchestrator

    @Provides
    @Singleton
    fun provideAudioAmplitudeMonitor(): AudioAmplitudeMonitor = AudioAmplitudeMonitor()

    @Provides
    @Singleton
    fun provideWakeAudioHandoffBridge(): WakeAudioHandoffBridge = WakeAudioHandoffBridge()

    @Provides
    @Singleton
    fun provideLocalWakeWordDetector(
        @ApplicationContext context: Context,
        amplitudeMonitor: AudioAmplitudeMonitor,
        handoffBridge: WakeAudioHandoffBridge
    ): LocalWakeWordDetector =
        LocalWakeWordDetector(
            context = context,
            audioSource = AndroidWakeAudioSource(context, amplitudeMonitor, handoffBridge)
        )

    @Provides
    @Singleton
    fun provideWakeWordEnginePort(detector: LocalWakeWordDetector): WakeWordEnginePort =
        detector

    @Provides
    @Singleton
    fun provideOfflineWhisperDecoderPort(
        speechModelManager: SpeechModelManager
    ): OfflineWhisperDecoderPort = RoutedOfflineWhisperDecoder(
        sherpaDecoder = SherpaWhisperDecoder(modelManager = speechModelManager),
        whisperCppDecoder = WhisperCppDecoder(modelManager = speechModelManager, preferGpu = false)
    )

    @Provides
    @Singleton
    fun provideSpeechDenoiserPort(@ApplicationContext context: Context): SpeechDenoiserPort =
        SherpaOnlineSpeechDenoiser(context)

    @Provides
    @Singleton
    fun provideStreamingPartialAsrPort(
        speechModelManager: SpeechModelManager
    ): StreamingPartialAsrPort = SherpaStreamingZipformerEngine(
        modelManager = speechModelManager
    )

    @Provides
    @Singleton
    fun provideSpeechModelManager(
        @ApplicationContext context: Context,
        okHttpClient: OkHttpClient,
        whisperDecoder: dagger.Lazy<OfflineWhisperDecoderPort>,
        streamingAsr: dagger.Lazy<StreamingPartialAsrPort>
    ): SpeechModelManager = SpeechModelManager(
        context = context,
        okHttpClient = okHttpClient,
        onBeforeDeleteModel = { modelId ->
            if (modelId == SpeechModelId.ZIPFORMER_STREAMING_EN) {
                streamingAsr.get().unload()
            } else {
                val decoder = whisperDecoder.get()
                if (decoder.loadedModelId == modelId) {
                    decoder.unload()
                }
            }
        }
    )

    @Provides
    @Singleton
    fun provideVadPort(@ApplicationContext context: Context): VadPort =
        SherpaSileroVad(context)

    @Provides
    @Singleton
    fun provideRoutedSpeechRecognitionEngine(
        @ApplicationContext context: Context,
        okHttpClient: OkHttpClient,
        settingsRepository: SettingsRepository,
        speechModelManager: SpeechModelManager,
        vadPort: VadPort,
        whisperDecoder: OfflineWhisperDecoderPort,
        speechDenoiser: SpeechDenoiserPort,
        streamingAsr: StreamingPartialAsrPort,
        micPermissionChecker: MicPermissionChecker,
        amplitudeMonitor: AudioAmplitudeMonitor,
        handoffBridge: WakeAudioHandoffBridge,
        pipelineTracer: VoicePipelineTracer
    ): RoutedSpeechRecognitionEngine {
        val latestConfig = AtomicReference(LLMConfig())
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            settingsRepository.llmConfig.collect { latestConfig.set(it) }
        }
        val localProvider = LocalWhisperSpeechProvider(
            audioSource = AndroidWakeAudioSource(context, amplitudeMonitor, handoffBridge),
            vadPort = vadPort,
            whisperDecoder = whisperDecoder,
            modelManager = speechModelManager,
            hasMicPermission = { micPermissionChecker.hasRecordAudioPermission() },
            pipelineTracer = pipelineTracer,
            speechDenoiser = speechDenoiser,
            streamingAsr = streamingAsr
        )
        val cloudProvider = CloudWhisperSpeechProvider(
            audioSource = AndroidWakeAudioSource(context, amplitudeMonitor, handoffBridge),
            okHttpClient = okHttpClient,
            hasMicPermission = { micPermissionChecker.hasRecordAudioPermission() }
        )
        val systemProvider = SpeechRecognitionEngine(context, amplitudeMonitor)
        return RoutedSpeechRecognitionEngine(
            localProvider = localProvider,
            cloudProvider = cloudProvider,
            systemProvider = systemProvider,
            isSystemProviderAvailable = {
                runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
            },
            optionsProvider = {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                latestConfig.get().toSpeechRecognitionOptions(isNetworkConnected = online)
            }
        )
    }

    @Provides
    @Singleton
    fun provideSpeechRecognitionPort(
        routedEngine: RoutedSpeechRecognitionEngine
    ): SpeechRecognitionPort = routedEngine

    @Provides
    @Singleton
    fun provideVoiceModelManager(
        @ApplicationContext context: Context,
        okHttpClient: OkHttpClient,
        kokoroTts: dagger.Lazy<OfflineKokoroTtsPort>
    ): VoiceModelManager = VoiceModelManager(
        context = context,
        okHttpClient = okHttpClient,
        onBeforeDeleteModel = {
            kokoroTts.get().unload()
        }
    )

    @Provides
    @Singleton
    fun provideVoicePipelineTracer(): VoicePipelineTracer = VoicePipelineTracer()

    @Provides
    @Singleton
    fun provideVoiceIdentityManager(
        voiceModelManager: VoiceModelManager
    ): VoiceIdentityManager = VoiceIdentityManager(voiceModelManager.voiceIdentitiesDirectory())

    @Provides
    @Singleton
    fun provideOmniVoiceAdaptiveController(): OmniVoiceAdaptiveController =
        OmniVoiceAdaptiveController()

    @Provides
    @Singleton
    fun provideOmniVoiceTtsEngine(
        @ApplicationContext context: Context,
        voiceModelManager: VoiceModelManager,
        identityManager: VoiceIdentityManager,
        adaptiveController: OmniVoiceAdaptiveController,
        pipelineTracer: VoicePipelineTracer
    ): OmniVoiceTtsEngine = OmniVoiceTtsEngine(
        context = context,
        voiceModelManager = voiceModelManager,
        identityManager = identityManager,
        adaptiveController = adaptiveController,
        pipelineTracer = pipelineTracer
    )

    @Provides
    @Singleton
    fun provideOfflineKokoroTtsPort(
        @ApplicationContext context: Context,
        settingsRepository: SettingsRepository,
        voiceModelManager: VoiceModelManager,
        omniVoiceEngine: OmniVoiceTtsEngine,
        pipelineTracer: VoicePipelineTracer
    ): OfflineKokoroTtsPort = RoutedNeuralTtsEngine(
        liteRtEngine = MediaPipeKokoroTtsEngine(
            context = context,
            voiceModelManager = voiceModelManager,
            pipelineTracer = pipelineTracer
        ),
        sherpaEngine = SherpaKokoroTtsEngine(
            voiceModelManager = voiceModelManager,
            pipelineTracer = pipelineTracer
        ),
        configFlow = settingsRepository.llmConfig,
        omniVoiceEngine = omniVoiceEngine
    )

    @Provides
    @Singleton
    fun provideExpressionAssetLibrary(
        @ApplicationContext context: Context
    ): ExpressionAssetLibrary = ExpressionAssetLibrary(context)

    @Provides
    @Singleton
    fun provideTextToSpeechPort(
        @ApplicationContext context: Context,
        settingsRepository: SettingsRepository,
        okHttpClient: OkHttpClient,
        kokoroTts: OfflineKokoroTtsPort,
        expressionAssetLibrary: ExpressionAssetLibrary
    ): TextToSpeechPort = TextToSpeechEngine(
        context = context,
        settingsRepository = settingsRepository,
        client = okHttpClient,
        kokoroTts = kokoroTts,
        expressionAssetLibrary = expressionAssetLibrary
    )

    @Provides
    @Singleton
    fun provideAudioFocusController(@ApplicationContext context: Context): AudioFocusController =
        AndroidAudioFocusController(context)

    @Provides
    @Singleton
    fun provideAudioRouteMonitor(@ApplicationContext context: Context): AudioRouteMonitor =
        AndroidAudioRouteMonitor(context)

    @Provides
    @Singleton
    fun provideMicPermissionChecker(@ApplicationContext context: Context): MicPermissionChecker =
        AndroidMicPermissionChecker(context)

    @Provides
    @Singleton
    fun provideAudioSessionCoordinator(
        wakeWordEngine: WakeWordEnginePort,
        speechEngine: SpeechRecognitionPort,
        ttsEngine: TextToSpeechPort,
        audioFocusController: AudioFocusController,
        audioRouteMonitor: AudioRouteMonitor,
        micPermissionChecker: MicPermissionChecker,
        amplitudeMonitor: AudioAmplitudeMonitor,
        pipelineTracer: VoicePipelineTracer,
        lovqSharedController: com.opendroid.ai.core.lovq.LovqSharedController
    ): AudioSessionCoordinator = AudioSessionCoordinator(
        wakeWordEngine = wakeWordEngine,
        speechEngine = speechEngine,
        ttsEngine = ttsEngine,
        audioFocusController = audioFocusController,
        audioRouteMonitor = audioRouteMonitor,
        micPermissionChecker = micPermissionChecker,
        clockMs = { SystemClock.elapsedRealtime() },
        amplitudeMonitor = amplitudeMonitor,
        pipelineTracer = pipelineTracer,
        lovqController = lovqSharedController
    )
}
