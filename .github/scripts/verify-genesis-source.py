#!/usr/bin/env python3
"""Verify immutable OpenDroid upstream provenance and downstream Ame policy."""
import subprocess
import sys

EXPECTED_UPSTREAM_COMMIT = "d2e5f32c82243b371c0cd6aafdb3a860b50e8f67"
EXPECTED_UPSTREAM_TREE = "4a3c91e0d9770c28036a52c192c97f72fd11d8ab"
REQUIRED_UNMODIFIED_FILES = (
    "LICENSE",
)
ALLOWED_DOWNSTREAM_PATHS = frozenset(
    {
        # AME-000 Genesis test compatibility patches
        "app/src/test/java/com/opendroid/ai/core/storage/StorageWorkspaceProviderTest.kt",
        "app/src/test/java/com/opendroid/ai/ui/screens/AutoReplySettingsScreenTest.kt",
        "app/src/test/java/com/opendroid/ai/ui/viewmodel/SettingsViewModelModelSelectionTest.kt",
        # AME-001 PULSE-02 independent application identity
        "app/build.gradle",
        "app/src/main/res/values/strings.xml",
        "app/src/main/java/com/opendroid/ai/core/service/OpenDroidNotificationListener.kt",
        "app/src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/AboutScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/ChatScreen.kt",
        "app/src/test/java/com/opendroid/ai/AmeIdentityTest.kt",
        # AME-001 PULSE-03 unified audio intelligence core
        "app/src/main/java/com/opendroid/ai/core/voice/AndroidAudioControllers.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/AudioSessionCoordinator.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/AudioSessionModels.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SpeechRecognitionEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/TextToSpeechEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/WakeWordDetector.kt",
        "app/src/main/java/com/opendroid/ai/di/AppModule.kt",
        "app/src/main/java/com/opendroid/ai/ui/viewmodel/ChatViewModel.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/AudioSessionCoordinatorTest.kt",
        # AME-001 PULSE-04 genuine offline wake intelligence (Sherpa-ONNX)
        "app/libs/sherpa-onnx-static-link-onnxruntime-2.0.4.aar",
        "app/proguard-rules.pro",
        "app/src/main/assets/wake/zh-en-3m/MODEL_PROVENANCE.txt",
        "app/src/main/assets/wake/zh-en-3m/decoder-epoch-13-avg-2-chunk-16-left-64.onnx",
        "app/src/main/assets/wake/zh-en-3m/encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx",
        "app/src/main/assets/wake/zh-en-3m/joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx",
        "app/src/main/assets/wake/zh-en-3m/keywords.txt",
        "app/src/main/assets/wake/zh-en-3m/tokens.txt",
        "app/src/main/java/com/opendroid/ai/core/service/BootReceiver.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/AndroidWakeAudioSource.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/LocalWakeWordDetector.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SherpaOnnxWakeEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/WakeModelIntegrityValidator.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/WakeWordModels.kt",
        "app/src/main/java/com/opendroid/ai/data/models/LLMConfig.kt",
        "app/src/main/java/com/opendroid/ai/ui/Navigation.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/SettingsScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/viewmodel/SettingsViewModel.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/LocalWakeWordDetectorTest.kt",
        "app/src/androidTest/assets/wake_eval/v0_neg_amy.wav",
        "app/src/androidTest/assets/wake_eval/v0_pos_hey_ah_meh.wav",
        "app/src/androidTest/assets/wake_eval/v1_neg_conversation.wav",
        "app/src/androidTest/assets/wake_eval/v1_neg_hey_amy.wav",
        "app/src/androidTest/assets/wake_eval/v1_pos_ah_meh_1.wav",
        "app/src/androidTest/assets/wake_eval/v1_pos_hey_ah_meh.wav",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/SherpaOnnxWakeEngineInstrumentedTest.kt",
        # AME-001 PULSE-05 multilingual speech intelligence & Operation Feather
        "app/src/main/assets/vad/silero_vad.int8.onnx",
        "app/src/main/java/com/opendroid/ai/core/voice/CloudWhisperSpeechProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/LocalWhisperSpeechProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/RoutedSpeechRecognitionEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SherpaOnnxSpeechEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SpeechModelManager.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SpeechRecognitionModels.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/SpeechRoutingAndModelTest.kt",
        "app/src/androidTest/assets/asr_eval/en_02.wav",
        "app/src/androidTest/assets/asr_eval/hi_01.wav",
        "app/src/androidTest/assets/asr_eval/mix_en_hi.wav",
        "app/src/androidTest/assets/asr_eval/ta_01.wav",
        "app/src/androidTest/assets/asr_eval/tl_01.wav",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/SherpaOnnxSpeechEngineInstrumentedTest.kt",
        # AME-001 PULSE-06 Operation Aura premium personal experience
        "app/src/main/java/com/opendroid/ai/core/personality/AmePersonality.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/AudioAmplitudeMonitor.kt",
        "app/src/main/java/com/opendroid/ai/ui/components/AmeComponents.kt",
        "app/src/main/java/com/opendroid/ai/ui/components/AmeMarkdown.kt",
        "app/src/main/java/com/opendroid/ai/ui/components/AmePresenceIndicator.kt",
        "app/src/main/java/com/opendroid/ai/ui/components/SpeechModelManagerPanel.kt",
        "app/src/main/java/com/opendroid/ai/ui/components/VoiceInteractionSheet.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/HomeScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/LicenseScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/OnboardingScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/PermissionsScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/SpaceScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/SplashScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/theme/AmeDesignSystem.kt",
        "app/src/main/java/com/opendroid/ai/ui/theme/Color.kt",
        "app/src/main/java/com/opendroid/ai/ui/theme/Theme.kt",
        "app/src/main/java/com/opendroid/ai/ui/theme/Type.kt",
        "app/src/main/java/com/opendroid/ai/ui/viewmodel/HomeViewModel.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/AmePersonalityAndAmplitudeTest.kt",
        "app/src/test/java/com/opendroid/ai/ui/AmeAuraUiTest.kt",
        # AME-001 PULSE-07 Operation Butter optimization & reliability qualification
        "app/src/main/java/com/opendroid/ai/OpenDroidApp.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/TextToSpeechEngine.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/OperationButterQualificationTest.kt",
        # AME-001 PULSE-08 Operation True Self & Operation White (Kokoro-82M)
        "app/src/main/java/com/opendroid/ai/accessibility/OpenDroidAccessibilityService.kt",
        "app/src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt",
        "app/src/main/java/com/opendroid/ai/core/agent/ReEvaluationEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/LLMProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/LLMProviderFactory.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/ModelDownloadForegroundInfoFactory.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/prompts/PlanningPrompts.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/prompts/ReEvalPrompts.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/prompts/SystemPrompts.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/GeminiProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/GemmaProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/LiteRTLMProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/OpenRouterProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/personality/AmeIdentityCore.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/LocalVoiceCatalog.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SherpaKokoroTtsEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SpokenTextPreparer.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/VoiceModelManager.kt",
        "app/src/test/java/com/opendroid/ai/core/personality/AmeIdentityCoreAndVoiceTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/SherpaKokoroTtsInstrumentedTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/TtsVoiceInventoryInstrumentationTest.kt",
        # AME-001 PULSE Extension Operation WHITE II (Flow, Hear & Latency Optimization)
        "app/src/main/java/com/opendroid/ai/core/llm/SseStreamHelper.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/ClaudeProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/CohereProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/CopilotProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/CustomOpenAIProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/DeepSeekProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/GroqProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/MistralProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/OllamaProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/OpenAIProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/OpencodeGoProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/TogetherAIProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SpokenClauseSegmenter.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/VoicePipelineLatency.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/OperationWhite2Test.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/OperationWhite2BenchmarkInstrumentedTest.kt",
        # AME-001 PULSE Extension Operation WHITE II x HEAR Upgrade
        "app/src/main/assets/enhancement/gtcrn_simple.onnx",
        "app/src/main/assets/tts/lexicon-ame-custom.txt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/HearInfrastructureUpgradeBenchmarkTest.kt",
        # AME-001 PULSE Extension Operation FLASH x FLOW
        "app/src/main/java/com/opendroid/ai/core/llm/providers/GeminiProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/OpenAIProvider.kt",
        "app/src/main/java/com/opendroid/ai/core/agent/IntentClassifier.kt",
        "app/src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/FlashFlowQualificationTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/FlashFlowQualificationInstrumentedTest.kt",
        # AME-001 PULSE Extension Operation WHITE III (GPU Signature Voice Acceleration)
        "app/proguard-rules.pro",
        "app/src/main/AndroidManifest.xml",
        "app/src/main/java/com/opendroid/ai/core/voice/MediaPipeKokoroTtsEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/RoutedNeuralTtsEngine.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/MediaPipeAndRoutedTtsTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/White3BenchmarkInstrumentedTest.kt",
        # AME-001 PULSE Extension Operation BLOOM x HEAR II
        "app/src/main/java/com/opendroid/ai/core/personality/PersonalityModels.kt",
        "app/src/main/java/com/opendroid/ai/core/personality/ConversationEmotionEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/PersonalDictionary.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SpeechUnderstandingEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/ExpressiveSpeechRenderer.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/SpeechUnderstandingAndHear2Test.kt",
        "app/src/test/java/com/opendroid/ai/core/personality/BloomPersonalityAndEmotionTest.kt",
        "app/src/main/java/com/opendroid/ai/core/personality/BloomUltraPersonalityEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/personality/ValidatedResponseEnvelope.kt",
        "app/src/test/java/com/opendroid/ai/core/personality/BloomUltraPersonalityTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/BloomHear2BenchmarkInstrumentedTest.kt",
        # Operation WHITE IV x BLOOM (Expressive Voice Studio)
        "app/src/main/java/com/opendroid/ai/core/voice/VoiceAuditionCatalog.kt",
        "app/src/main/java/com/opendroid/ai/ui/viewmodel/VoiceAuditionViewModel.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/VoiceAuditionScreen.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/White4VoiceAndExpressionTest.kt",
        # Operation SOUL (Personality V3, Emotional Reaction Engine, Capability Registry, Performance Planner)
        "app/src/main/java/com/opendroid/ai/core/personality/EmotionalReactionEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/VoiceCapabilityRegistry.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/EmotionalPerformancePlanner.kt",
        "app/src/test/java/com/opendroid/ai/core/personality/SoulConversationEvaluationTest.kt",
        # PROJECT ALIVE (WHITE V x SOUL x BLOOM Hybrid Emotional Voice & Curated Asset Library)
        "app/src/main/assets/alive_expressions/cb_aww_delighted_2.wav",
        "app/src/main/assets/alive_expressions/cb_aww_warm_1.wav",
        "app/src/main/assets/alive_expressions/cb_chuckle_amused_3.wav",
        "app/src/main/assets/alive_expressions/cb_chuckle_soft_1.wav",
        "app/src/main/assets/alive_expressions/cb_chuckle_warm_2.wav",
        "app/src/main/assets/alive_expressions/cb_gasp_huh_2.wav",
        "app/src/main/assets/alive_expressions/cb_gasp_soft_1.wav",
        "app/src/main/assets/alive_expressions/cb_giggle_cute_1.wav",
        "app/src/main/assets/alive_expressions/cb_groan_soft_1.wav",
        "app/src/main/assets/alive_expressions/cb_groan_ugh_2.wav",
        "app/src/main/assets/alive_expressions/cb_hmm_think_1.wav",
        "app/src/main/assets/alive_expressions/cb_laugh_gentle_1.wav",
        "app/src/main/assets/alive_expressions/cb_laugh_joyful_2.wav",
        "app/src/main/assets/alive_expressions/cb_sigh_gentle_1.wav",
        "app/src/main/assets/alive_expressions/cb_sigh_relieved_2.wav",
        "app/src/main/assets/alive_expressions/kok_aww_clean.wav",
        "app/src/main/assets/alive_expressions/kok_aww_slow.wav",
        "app/src/main/assets/alive_expressions/kok_huh_curious.wav",
        "app/src/main/assets/alive_expressions/kok_oh_surprise.wav",
        "app/src/main/assets/alive_expressions/manifest.json",
        "app/src/main/java/com/opendroid/ai/core/voice/ExpressionAssetLibrary.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/EmotionalAudioComposer.kt",
        "app/src/main/java/com/opendroid/ai/data/repository/SettingsRepository.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/ProjectAliveQualificationTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/ProjectAliveBenchmarkInstrumentedTest.kt",
        # WHITE VI x RESONANCE x CADENCE x VELOCITY
        "app/src/main/java/com/opendroid/ai/core/voice/CadencePacingEngine.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/White6VelocityCadenceTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/VelocityQualificationInstrumentedTest.kt",
        # AETHER II (Direct OmniVoice JNI + Vulkan Acceleration + Adaptive Controller + Thermal/Identity/FLOW III/FLASH III)
        "app/src/main/cpp/CMakeLists.txt",
        "app/src/main/cpp/ame_omnivoice_jni.cpp",
        "app/src/main/cpp/ame_origin_train_jni.cpp",
        "app/src/main/java/com/opendroid/ai/core/voice/FlashSpeechPlanner.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/OmniVoiceAdaptiveController.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/OmniVoiceNativeBridge.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/OmniVoiceTtsEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/VoiceIdentityProfile.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/VoiceThermalPolicy.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/OmniVoiceArchitectureTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/Aether2QualificationInstrumentedTest.kt",
        # Local build-speed & hardware optimization
        "gradle.properties",
        # AME-001 TRUE SELF II (Official AME product, Ameila personality & Butterfly branding)
        "app/src/main/java/com/opendroid/ai/actions/CalendarActions.kt",
        "app/src/main/java/com/opendroid/ai/actions/FinanceActions.kt",
        "app/src/main/java/com/opendroid/ai/actions/SystemActions.kt",
        "app/src/main/java/com/opendroid/ai/core/agent/ActionSchema.kt",
        "app/src/main/java/com/opendroid/ai/core/agent/VisionEngine.kt",
        "app/src/main/java/com/opendroid/ai/data/repository/ModelRepository.kt",
        "app/src/main/java/com/opendroid/ai/ui/components/PlanStepCard.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/CrashLogScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/HelpCenterScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/LogsScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/PrivacyPolicyScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/RoutinesScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/TermsOfUseScreen.kt",
        "app/src/main/res/drawable/bot.png",
        "app/src/main/res/drawable/ic_ame_butterfly.xml",
        "app/src/main/res/drawable/ic_ame_butterfly_dark.xml",
        "app/src/main/res/drawable/ic_ame_butterfly_light.xml",
        "app/src/main/res/drawable/ic_launcher_monochrome.xml",
        "app/src/main/res/drawable/ic_notification_ame.xml",
        "app/src/main/res/values/ic_launcher_background.xml",
        "app/src/test/java/com/opendroid/ai/actions/FinanceActionsTest.kt",
        "app/src/test/java/com/opendroid/ai/core/llm/CapturingProviderForIdentityTest.kt",
        "app/src/test/java/com/opendroid/ai/core/llm/ModelDownloadSchedulingTest.kt",
        "app/src/test/java/com/opendroid/ai/core/personality/BloomPersonalityAndEmotionTest.kt",
        "app/src/test/java/com/opendroid/ai/core/personality/SoulConversationEvaluationTest.kt",
        "app/src/test/java/com/opendroid/ai/core/personality/TrueSelf2IdentityTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/TrueSelf2S24InstrumentedTest.kt",
        # AME-002 COGNITION-01 (PROJECT NEXUS unified cognitive orchestration)
        "app/src/main/java/com/opendroid/ai/core/cognition/CognitiveOrchestrator.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/EvolutionCryptoAndArchive.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/EvolutionEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/EvolutionSubsystems.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/HypermindUnity.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/LearningArchitecture.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/MnemosyneContextAndMemory.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/MnemosyneUltraEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/NexusCognitiveRouter.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/NexusConstitution.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/NexusContracts.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/NexusDiagnostics.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/NexusVoiceCommandRouter.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/OriginLocalEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/OriginLearningSystem.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/PrismModelCapabilities.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/PrismModelHub.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/PrismOrchestrationEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/ReflexAndDreamEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/SentinelTrustAndRisk.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/SynapseAndChronosEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/cognition/UnifiedConversationState.kt",
        "app/src/test/java/com/opendroid/ai/core/cognition/NexusCognitionTest.kt",
        "app/src/test/java/com/opendroid/ai/core/cognition/SynchronyQualificationTest.kt",
        "app/src/test/java/com/opendroid/ai/core/cognition/HypermindAndResourceTest.kt",
        "app/src/test/java/com/opendroid/ai/core/cognition/NeuralisReflexDreamAndLearningTest.kt",
        "app/src/test/java/com/opendroid/ai/core/cognition/OriginLearnTest.kt",
        "app/src/test/java/com/opendroid/ai/core/cognition/PrismAndOriginTest.kt",
        "app/src/test/java/com/opendroid/ai/core/cognition/MnemosyneUltraTest.kt",
        "app/src/test/java/com/opendroid/ai/core/cognition/EvolutionEngineTest.kt",
        "app/src/test/java/com/opendroid/ai/core/cognition/Evolution2BehaviorAndSecurityTest.kt",
        "app/src/main/java/com/opendroid/ai/data/db/OpenDroidDatabase.kt",
        "app/src/main/java/com/opendroid/ai/data/db/dao/MnemosyneDao.kt",
        "app/src/main/java/com/opendroid/ai/data/db/dao/EvolutionDao.kt",
        "app/src/main/java/com/opendroid/ai/data/db/entities/MnemosyneMemoryEntity.kt",
        "app/src/main/java/com/opendroid/ai/data/db/entities/EvolutionEntities.kt",
        "app/src/main/java/com/opendroid/ai/di/AppModule.kt",
        "app/src/main/java/com/opendroid/ai/di/DatabaseModule.kt",
        "app/src/test/java/com/opendroid/ai/data/db/OpenDroidDatabaseMigrationTest.kt",
        "app/schemas/com.opendroid.ai.data.db.OpenDroidDatabase/12.json",
        "app/schemas/com.opendroid.ai.data.db.OpenDroidDatabase/13.json",
        "app/src/androidTest/java/com/opendroid/ai/core/cognition/NexusCognitionS24InstrumentedTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/cognition/Gemma4E2BQualificationS24InstrumentedTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/cognition/EvolutionS24QualificationTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/cognition/Evolution2S24QualificationTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/cognition/ApexS24QualificationTest.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/OnDeviceModelRegistry.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/ProviderCatalog.kt",
        "app/src/test/java/com/opendroid/ai/core/llm/ModelArtifactIntegrityTest.kt",
        "app/src/test/java/com/opendroid/ai/core/llm/OnDeviceModelRegistryCustomTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/cognition/NeuralisAcceptanceS24InstrumentedTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/cognition/NeuralisFullQualificationS24InstrumentedTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/cognition/OriginAndPrismS24InstrumentedTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/cognition/Synchrony50TurnS24InstrumentedTest.kt",
        "app/src/main/java/com/opendroid/ai/ui/viewmodel/ModelHubViewModel.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/ModelHubScreen.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/ResonanceVoiceIntegrationTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/ResonanceS24InstrumentedTest.kt",
        # AME-002 OPERATION HEARTBEAT (HEAR III x FLASH IV x RESTORE x BLOOM V x ANGELIC Expression)
        "app/src/main/java/com/opendroid/ai/core/llm/OnDeviceEngineReleaseMonitor.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/Gpt2BpeStreamDecoder.kt",
        "app/src/main/java/com/opendroid/ai/core/llm/providers/LiteRTEngineHost.kt",
        "app/src/test/java/com/opendroid/ai/core/heartbeat/HeartbeatQualificationTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/cognition/HeartbeatS24InstrumentedTest.kt",
        # AME-003 PROJECT AORA (Always On Reactive Agent)
        "app/src/main/java/com/opendroid/ai/MainActivity.kt",
        "app/src/main/java/com/opendroid/ai/core/aora/AoraModelsAndState.kt",
        "app/src/main/java/com/opendroid/ai/core/aora/AlwaysAliveHealthStore.kt",
        "app/src/main/java/com/opendroid/ai/core/aora/AoraProcessBridge.kt",
        "app/src/main/java/com/opendroid/ai/core/aora/AoraEdgeOverlayService.kt",
        "app/src/main/java/com/opendroid/ai/core/aora/AoraExperienceController.kt",
        "app/src/main/java/com/opendroid/ai/core/aora/AoraOverlayNavigationBridge.kt",
        "app/src/main/java/com/opendroid/ai/core/aora/LumenRenderer.kt",
        "app/src/main/java/com/opendroid/ai/core/service/AoraSentinelService.kt",
        "app/src/main/java/com/opendroid/ai/core/service/AmeVoiceInteractionService.kt",
        "app/src/main/res/xml/aora_voice_interaction_service.xml",
        "app/src/test/java/com/opendroid/ai/core/aora/AoraArchitectureTest.kt",
        "app/src/test/java/com/opendroid/ai/core/aora/LumenRendererAndStateTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/aora/AoraS24InstrumentedTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/aora/AlwaysAliveS24QualificationTest.kt",
        # AME-003 PROJECT FLOW (HEAR VII CRYSTAL x LINGUA ULTRA x AORA x EDGE LIVE)
        "app/src/main/AndroidManifest.xml",
        "app/src/main/java/com/opendroid/ai/actions/SystemActions.kt",
        "app/src/main/java/com/opendroid/ai/core/actions/InstalledAppResolver.kt",
        "app/src/main/java/com/opendroid/ai/core/agent/ReflexFastActionRouter.kt",
        "app/src/main/java/com/opendroid/ai/core/personality/EnglishOutputPolicy.kt",
        "app/src/main/java/com/opendroid/ai/core/personality/ValidatedResponseEnvelope.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/FlowUnderstandingAndLinguaEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/AudioSessionModels.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/PersonalDictionary.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SpeechUnderstandingEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/OmniVoiceTtsEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/MediaPipeKokoroTtsEngine.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/ProjectFlowQualificationTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/FlowAsrAndWhatsAppS24Test.kt",
        # AME-003 PROJECT SONIC ULTRA (WHISPER TURBO x INSTANT WAKE x INTELLIGENT ENDPOINT)
        "app/src/main/cpp/ame_whisper_jni.cpp",
        "app/src/main/java/com/opendroid/ai/core/voice/WhisperCppDecoder.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/VoiceSubsystemPolicy.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/SonicUltraEndpointAndModelTest.kt",
        "app/src/androidTest/java/com/opendroid/ai/core/voice/SonicUltraS24QualificationTest.kt",
        # AME M1 daily-use reliability & safety tests
        "app/src/test/java/com/opendroid/ai/core/voice/MicSafetyM1Test.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/SpeechSafetyM1Test.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/TurnLifecycleM1Test.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/SonicRebuildM2Test.kt",
    }
)

ALLOWED_DOWNSTREAM_PREFIXES = (
    "app/src/main/cpp/omnivoice/",
    "app/src/main/cpp/whisper/",
    "app/src/main/cpp/third_party/",
    "app/src/main/res/mipmap-",
    # AME-003 LOVQ x AORA Native Integration
    "app/src/main/assets/lovq/",
    "app/src/main/java/com/opendroid/ai/core/lovq/",
    "app/src/main/java/com/opendroid/ai/ui/lovq/",
    "app/src/test/java/com/opendroid/ai/core/lovq/",
    "app/src/androidTest/java/com/opendroid/ai/core/lovq/",
)


def _git(*args: str) -> str:
    return subprocess.check_output(["git", *args], text=True).strip()


def verify_source() -> int:
    upstream_tree = _git("rev-parse", f"{EXPECTED_UPSTREAM_COMMIT}^{{tree}}")
    if upstream_tree != EXPECTED_UPSTREAM_TREE:
        print(
            f"ERROR: upstream tree mismatch: expected {EXPECTED_UPSTREAM_TREE}, got {upstream_tree}",
            file=sys.stderr,
        )
        return 1

    head_subtree = _git("rev-parse", "HEAD:upstream/opendroid")
    for req_path in REQUIRED_UNMODIFIED_FILES:
        license_diff = _git("diff", "--name-only", EXPECTED_UPSTREAM_TREE, head_subtree, "--", req_path)
        if license_diff:
            print(f"ERROR: protected upstream file modified: upstream/opendroid/{req_path}", file=sys.stderr)
            return 1

    diff_raw = _git("diff", "--name-only", EXPECTED_UPSTREAM_TREE, head_subtree)
    changed_files = [line for line in diff_raw.splitlines() if line.strip()]
    unexpected = [
        path
        for path in changed_files
        if path not in ALLOWED_DOWNSTREAM_PATHS
        and not any(path.startswith(prefix) for prefix in ALLOWED_DOWNSTREAM_PREFIXES)
    ]
    if unexpected:
        print(
            "ERROR: unauthorized files differ from pinned OpenDroid upstream:\n  "
            + "\n  ".join(unexpected),
            file=sys.stderr,
        )
        return 1

    dirty = _git("status", "--porcelain", "--", "upstream/opendroid")
    if dirty:
        print(f"ERROR: dirty working tree under upstream/opendroid:\n{dirty}", file=sys.stderr)
        return 1

    status = "UNMODIFIED_UPSTREAM" if head_subtree == upstream_tree else "DOWNSTREAM_AME_DEVELOPMENT"
    print(f"Upstream commit: {EXPECTED_UPSTREAM_COMMIT}")
    print(f"Upstream tree: {upstream_tree}")
    print(f"HEAD subtree: {head_subtree}")
    print(f"Source status: {status}")
    if changed_files:
        print("Audited downstream modifications:")
        for path in changed_files:
            print(f"  - upstream/opendroid/{path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(verify_source())
