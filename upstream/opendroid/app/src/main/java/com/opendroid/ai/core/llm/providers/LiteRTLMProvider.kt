package com.opendroid.ai.core.llm.providers

import android.content.Context
import android.os.Build
import android.util.Log
import com.opendroid.ai.core.llm.*
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.selectedModelFor
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import com.google.mediapipe.tasks.genai.llminference.ProgressListener
import kotlinx.coroutines.channels.awaitClose

/**
 * LLM provider backed by LiteRT-LM (com.google.ai.edge.litertlm).
 *
 * This provider runs LiteRT models entirely on-device using the LiteRT runtime
 * with GPU/NPU acceleration. It does NOT require Google AI Core / Play Services.
 *
 * Catalog models are defined in [OnDeviceModelRegistry.liteRTOnly]; freestanding
 * custom imports are resolved through [ModelRepository.resolveLiteRTSpec].
 */
@Singleton
class LiteRTLMProvider @Inject constructor(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val modelRepository: dagger.Lazy<com.opendroid.ai.data.repository.ModelRepository>
) : LLMProvider {

    private val engineHost = LiteRTEngineHost(::openEngine)
    private val artifactVerifier = ModelArtifactVerifier(
        hashVerifier = CachingFileHashVerifier()
    )
    private val configScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var cachedConfig: LLMConfig? = null

    @Volatile
    var lastInitializedBackend: String? = null
        private set

    @Volatile
    var lastInitializeDurationMs: Long = 0L
        private set

    @Volatile
    var lastShaderCacheDirPath: String = ""
        private set

    @Volatile
    var lastInitializedModelId: String? = null
        private set

    @Volatile
    var lastBackendFallbackReason: String? = null
        private set

    fun persistentShaderCacheDir(specId: String): File {
        val base = runCatching { context.noBackupFilesDir }.getOrNull() ?: context.filesDir
        return File(base, "litert_shader_cache/${specId.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")
            .apply { mkdirs() }
    }

    fun shaderCacheStats(specId: String): Pair<Int, Long> {
        val dir = persistentShaderCacheDir(specId)
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        return files.size to files.sumOf { it.length() }
    }

    init {
        configScope.launch {
            settingsRepository.llmConfig.collect { cfg ->
                cachedConfig = cfg
            }
        }
    }

    private suspend fun fastConfig(): LLMConfig =
        cachedConfig ?: settingsRepository.llmConfig.first().also { cachedConfig = it }

    companion object {
        private const val TAG = "LiteRTLMProvider"
    }

    override val name: String = "LiteRT-LM (On-device)"
    override val availableModels: List<String>
        get() = OnDeviceModelRegistry.liteRTOnly.map { it.id }

    /**
     * Resolves the model spec for the currently selected model.
     * Falls back to the recommended LiteRT model if the selection isn't a LiteRT model.
     */
    private fun resolveModelSpec(modelId: String): OnDeviceModelSpec {
        val repo = modelRepository.get()
        val requested = repo.resolveLiteRTSpec(modelId)
        if (requested != null && isSpecVerifiedOnDisk(requested)) {
            return requested
        }
        val recommended = OnDeviceModelRegistry.recommendedFor(OnDeviceBackend.LITERT_LM)
        if (recommended != null && isSpecVerifiedOnDisk(recommended)) {
            return recommended
        }
        val emergencyQwen = OnDeviceModelRegistry.findById("qwen-2.5-0.5b-it-litert")
        if (emergencyQwen != null && isSpecVerifiedOnDisk(emergencyQwen)) {
            return emergencyQwen
        }
        return requested
            ?: recommended
            ?: throw IllegalStateException("No LiteRT-LM models registered in OnDeviceModelRegistry")
    }

    private fun isSpecVerifiedOnDisk(spec: OnDeviceModelSpec): Boolean {
        val modelFile = File(getModelFilePath(spec))
        if (!modelFile.exists() || modelFile.length() == 0L) return false
        val manifestFile = modelFile.parentFile?.let(ModelStoragePaths::manifestFile) ?: return false
        return artifactVerifier.verifyForStartup(modelFile, manifestFile, spec) == ArtifactVerificationResult.Valid
    }

    /**
     * Returns the local file path where a model should be stored / loaded from.
     */
    private fun getModelFilePath(spec: OnDeviceModelSpec): String {
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val modelDir = ModelStoragePaths.modelDir(File(baseDir, "models"), spec.id)
        if (!modelDir.exists()) modelDir.mkdirs()

        ModelStoragePaths.resolveExistingFile(modelDir, spec)?.let { existing ->
            return existing.absolutePath
        }

        return ModelStoragePaths.targetFile(modelDir, spec).absolutePath
    }

    /**
     * Checks whether a given model file has been downloaded and is ready.
     */
    fun isModelDownloaded(modelId: String): Boolean {
        val spec = modelRepository.get().resolveLiteRTSpec(modelId) ?: return false
        val modelFile = File(getModelFilePath(spec))
        val manifestFile = modelFile.parentFile?.let(ModelStoragePaths::manifestFile) ?: return false
        return artifactVerifier.verifyForStartup(modelFile, manifestFile, spec) ==
            ArtifactVerificationResult.Valid
    }

    /**
     * Returns the download status for all LiteRT-LM catalog models.
     * Map of model ID → downloaded boolean.
     */
    fun getAllModelStatuses(): Map<String, Boolean> {
        return OnDeviceModelRegistry.liteRTOnly.associate { spec ->
            spec.id to isModelDownloaded(spec.id)
        }
    }

    /** Closes the cached engine if it was loaded from [modelDir], once its session ends. */
    suspend fun releaseIfLoadedFrom(modelDir: File) = engineHost.closeIfLoadedFrom(modelDir)

    /** Closes the cached engine, whichever model it holds, once its session ends. */
    suspend fun releaseEngine() = engineHost.close()

    /** Returns true when a LiteRT-LM native model engine is currently resident in memory. */
    fun isEngineResident(): Boolean = engineHost.currentModelPath() != null

    /** Returns true when [modelId] specifically is already held resident in memory. */
    fun isModelCurrentlyResident(modelId: String): Boolean {
        val spec = modelRepository.get().resolveLiteRTSpec(modelId) ?: return false
        return engineHost.holds(getModelFilePath(spec))
    }

    /** Returns the filesystem path of the currently resident LiteRT-LM model, or null if unloaded. */
    fun activeResidentModelPath(): String? = engineHost.currentModelPath()

    /**
     * Safely pre-loads the active on-device LiteRT model only when thermal, battery, and RAM
     * conditions permit. Never blocks foreground audio capture.
     */
    suspend fun prewarmIfSafe(
        modelIdOverride: String? = null,
        thermalZone: com.opendroid.ai.core.voice.ThermalZone = com.opendroid.ai.core.voice.ThermalZone.COOL,
        minAvailableRamMb: Long = 1_100L
    ): Boolean = withContext(Dispatchers.IO) {
        if (thermalZone == com.opendroid.ai.core.voice.ThermalZone.HOT ||
            thermalZone == com.opendroid.ai.core.voice.ThermalZone.CRITICAL
        ) {
            return@withContext false
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        if (pm?.isPowerSaveMode == true) return@withContext false
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        if (am != null) {
            val memInfo = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val availMb = memInfo.availMem / (1024L * 1024L)
            if (availMb < minAvailableRamMb) return@withContext false
        }
        val modelId = modelIdOverride?.takeIf { it.isNotBlank() } ?: fastConfig().selectedModelFor(name)
        val spec = modelRepository.get().resolveLiteRTSpec(modelId) ?: return@withContext false
        val modelPath = getModelFilePath(spec)
        if (engineHost.holds(modelPath)) return@withContext true
        runCatching {
            checkSdkCompatibility(spec)
            checkModelReady(modelPath, spec)
            engineHost.prewarm(modelPath, spec)
            true
        }.getOrDefault(false)
    }

    /** Safely pre-loads the active on-device LiteRT model into resident RAM if already downloaded. */
    suspend fun prewarmIfConfigured(): Boolean = withContext(Dispatchers.IO) {
        val modelId = fastConfig().selectedModelFor(name)
        val spec = modelRepository.get().resolveLiteRTSpec(modelId) ?: return@withContext false
        val modelPath = getModelFilePath(spec)
        if (engineHost.holds(modelPath)) return@withContext true
        runCatching {
            checkSdkCompatibility(spec)
            checkModelReady(modelPath, spec)
            engineHost.prewarm(modelPath, spec)
            true
        }.getOrDefault(false)
    }

    /**
     * Deletes a downloaded model to free storage.
     */
    fun deleteModel(modelId: String): Boolean {
        val spec = modelRepository.get().resolveLiteRTSpec(modelId) ?: return false
        val modelFile = File(getModelFilePath(spec))
        val deleted = if (modelFile.exists()) modelFile.delete() else true
        modelFile.parentFile?.let(ModelStoragePaths::manifestFile)?.delete()
        return deleted
    }

    override suspend fun complete(request: LLMRequest): LLMResponse {
        val startTime = System.currentTimeMillis()
        val modelId = request.model?.takeIf { it.isNotBlank() } ?: ProviderCatalog.defaultModel(name)
        val spec = resolveModelSpec(modelId)

        return withContext(Dispatchers.IO) {
            try {
                checkSdkCompatibility(spec)
                val modelPath = getModelFilePath(spec)
                if (engineHost.currentModelPath() != null && !engineHost.holds(modelPath)) {
                    engineHost.close()
                }
                checkModelReady(modelPath, spec)

                val prompt = buildPrompt(
                    request.systemPrompt,
                    request.messages,
                    request.tools?.map { ToolDefinition(it.name, it.description, it.parameters) }
                        ?: emptyList(),
                    spec,
                    request.maxTokens
                )

                val outputText = invokeLiteRTInference(modelPath, spec, prompt, request.maxTokens, request.temperature)

                LLMResponse(
                    content = outputText,
                    tokensUsed = outputText.length / 4,
                    model = spec.id,
                    provider = name,
                    latencyMs = System.currentTimeMillis() - startTime
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                throw handleThrowable(e, spec)
            }
        }
    }

    override fun streamComplete(request: LLMRequest): Flow<String> = flow {
        val modelId = request.model?.takeIf { it.isNotBlank() } ?: ProviderCatalog.defaultModel(name)
        try {
            val spec = resolveModelSpec(modelId)
            checkSdkCompatibility(spec)
            val modelPath = getModelFilePath(spec)
            if (engineHost.currentModelPath() != null && !engineHost.holds(modelPath)) {
                engineHost.close()
            }
            checkModelReady(modelPath, spec)

            val prompt = buildPrompt(
                request.systemPrompt,
                request.messages,
                request.tools?.map { ToolDefinition(it.name, it.description, it.parameters) }
                    ?: emptyList(),
                spec,
                request.maxTokens
            )

            emitAll(engineHost.stream(modelPath, spec, prompt, request.maxTokens, request.temperature))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val spec = resolveModelSpec(modelId)
            throw handleThrowable(e, spec)
        }
    }

    override suspend fun generate(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>
    ): Flow<StreamChunk> = flow {
        val modelId = fastConfig().selectedModelFor(name)
        try {
            val spec = resolveModelSpec(modelId)
            checkSdkCompatibility(spec)
            val modelPath = getModelFilePath(spec)
            if (engineHost.currentModelPath() != null && !engineHost.holds(modelPath)) {
                engineHost.close()
            }
            checkModelReady(modelPath, spec)

            val systemPrompt = com.opendroid.ai.core.personality.AmeIdentityCore.buildIdentityHeader(
                activeProvider = name,
                activeModel = spec.id,
                compact = true
            )
            val prompt = buildPrompt(systemPrompt, messages, tools, spec, 512)

            val result = invokeLiteRTInference(modelPath, spec, prompt, 2000, 0.7f)
            emit(StreamChunk.Content(result))

            // Attempt tool call extraction from JSON response
            try {
                val cleaned = result.trim()
                if (cleaned.startsWith("{") && cleaned.endsWith("}")) {
                    val jsonObj = JSONObject(cleaned)
                    if (jsonObj.has("toolCall")) {
                        val toolCallObj = jsonObj.getJSONObject("toolCall")
                        val toolName = toolCallObj.getString("name")
                        val argsObj = toolCallObj.optJSONObject("arguments") ?: JSONObject()
                        emit(StreamChunk.ToolCall(toolName, argsObj.toString()))
                    }
                }
            } catch (_: Throwable) {
                // Not JSON — treat as plain text
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val spec = resolveModelSpec(modelId)
            emit(StreamChunk.Content("Error (LiteRT-LM): ${handleThrowable(e, spec).localizedMessage}"))
        }
    }

    override suspend fun isAvailable(): Boolean {
        return try {
            // LiteRT-LM requires Android 12+ (API 31) for many catalog models; smaller models
            // (including custom imports) run on the app's minSdk, so no extra SDK gate here.
            // Per-model SDK requirements are enforced by checkSdkCompatibility().
            // Check if at least one catalog or custom model is ready on disk
            OnDeviceModelRegistry.liteRTOnly.any { spec ->
                isModelDownloaded(spec.id)
            } || modelRepository.get().allModelsFlow.first().any { entity ->
                OnDeviceModelRegistry.isCustomId(entity.id) &&
                    entity.status == com.opendroid.ai.data.db.entities.ModelStatus.READY &&
                    isModelDownloaded(entity.id)
            }
        } catch (e: Exception) {
            Log.w(TAG, "isAvailable check failed: ${e.message}")
            false
        }
    }

    /**
     * Checks whether the device SDK level meets the model's requirements.
     */
    private fun checkSdkCompatibility(spec: OnDeviceModelSpec) {
        if (Build.VERSION.SDK_INT < spec.minSdk) {
            throw IllegalStateException(
                "${spec.displayName} requires Android API ${spec.minSdk}+ " +
                "(device is API ${Build.VERSION.SDK_INT})."
            )
        }
    }

    private fun verifyModelFileIntegrity(modelPath: String, spec: OnDeviceModelSpec) {
        val file = File(modelPath)
        val manifestFile = file.parentFile?.let(ModelStoragePaths::manifestFile)
            ?: throw IOException("Model integrity metadata is unavailable. Reinstall the model.")
        when (artifactVerifier.verifyBeforeNativeLoad(file, manifestFile, spec)) {
            ArtifactVerificationResult.Valid -> Unit
            is ArtifactVerificationResult.Invalid -> {
                throw IOException(
                    "Model integrity verification failed. Delete and redownload the model, or import it again."
                )
            }
        }
    }

    /**
     * Verifies the model file exists and is valid.
     */
    private fun checkModelReady(modelPath: String, spec: OnDeviceModelSpec) {
        OnDeviceModelRegistry.checkDeviceMemoryCompatibility(
            context,
            spec,
            alreadyLoaded = engineHost.holds(modelPath)
        )
        verifyModelFileIntegrity(modelPath, spec)
    }

    /** Loads the model into a new native engine, trying each backend the model may run on. */
    private fun openEngine(modelPath: String, spec: OnDeviceModelSpec): LiteRTEngine {
        verifyModelFileIntegrity(modelPath, spec)

        if (modelPath.endsWith(".task", ignoreCase = true)) {
            return openLegacyTaskEngine(modelPath, spec)
        }

        Log.i(TAG, "[INIT FLOW] Configuring EngineConfig with path: $modelPath, maxNumTokens: ${spec.contextWindow}")
        // maxNumTokens is the TOTAL token capacity (input + output) of the
        // engine. It must match the model's KV-cache size (spec.contextWindow),
        // NOT a request's output-token budget — undersizing it makes the native
        // runtime abort (force close) as soon as a prompt exceeds it.
        // Gemma 4 LiteRT packages require the GPU-constrained main section,
        // while older catalog models and custom imports may only load on
        // CPU, so fall back rather than locking every model to one backend.
        Log.i(TAG, "[INIT FLOW] Initializing Engine (loading model)...")
        var lastFailure: Throwable? = null
        val backends = if (spec.modelFilename.contains("q8", ignoreCase = true) || spec.family.equals("Qwen", ignoreCase = true)) {
            listOf<() -> Backend>({ Backend.CPU() }, { Backend.GPU() })
        } else {
            LiteRtCompatibility.backendPreference
        }
        val shaderCacheDir = persistentShaderCacheDir(spec.id)
        lastShaderCacheDirPath = shaderCacheDir.absolutePath
        for (backend in backends) {
            val config = EngineConfig(
                modelPath = modelPath,
                backend = backend(),
                maxNumTokens = spec.contextWindow,
                cacheDir = shaderCacheDir.absolutePath
            )
            var candidate: Engine? = null
            val tOpen = System.currentTimeMillis()
            try {
                candidate = Engine(config)
                candidate.initialize()
                lastInitializedBackend = config.backend::class.simpleName ?: config.backend.toString()
                lastInitializedModelId = spec.id
                lastBackendFallbackReason = lastFailure?.let {
                    "Prior LiteRT backend failed (${it.javaClass.simpleName}): ${it.message}"
                }
                lastInitializeDurationMs = (System.currentTimeMillis() - tOpen).coerceAtLeast(0L)
                Log.i(TAG, "[INIT FLOW] LiteRT Engine initialized successfully on ${config.backend} (${lastInitializeDurationMs}ms) and cached.")
                return NativeEngine(candidate, context.filesDir)
            } catch (e: Throwable) {
                Log.e(TAG, "[INIT FLOW] Failed to initialize LiteRT Engine on ${config.backend}.", e)
                lastFailure = e
                runCatching { candidate?.close() }
            }
        }
        Log.e(TAG, "[INIT FLOW] [CRITICAL FAILURE] Failed to initialize LiteRT Engine on every backend.", lastFailure)
        throw lastFailure ?: IllegalStateException("LiteRT Engine initialization produced no engine")
    }

    private fun openLegacyTaskEngine(modelPath: String, spec: OnDeviceModelSpec): LiteRTEngine {
        val preferred = listOf(LlmInference.Backend.CPU, LlmInference.Backend.GPU)
        var lastFailure: Throwable? = null
        for (backend in preferred) {
            val tOpen = System.currentTimeMillis()
            var llm: LlmInference? = null
            try {
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(modelPath)
                    .setMaxTokens(spec.contextWindow.coerceAtLeast(512))
                    .setMaxTopK(40)
                    .setPreferredBackend(backend)
                    .build()
                llm = LlmInference.createFromOptions(context, options)
                lastInitializedBackend = "MediaPipe-${backend.name}"
                lastInitializedModelId = spec.id
                lastBackendFallbackReason = lastFailure?.let {
                    "Prior MediaPipe backend failed (${it.javaClass.simpleName}): ${it.message}"
                }
                lastInitializeDurationMs = (System.currentTimeMillis() - tOpen).coerceAtLeast(0L)
                Log.i(TAG, "[INIT FLOW] Legacy .task Engine initialized on MediaPipe-${backend.name} (${lastInitializeDurationMs}ms).")
                return MediaPipeTaskEngine(llm)
            } catch (t: Throwable) {
                Log.w(TAG, "[INIT FLOW] Failed MediaPipe .task init on ${backend.name}: ${t.message}")
                lastFailure = t
                runCatching { llm?.close() }
            }
        }
        throw lastFailure ?: IllegalStateException("Failed to initialize legacy .task model $modelPath")
    }

    private class MediaPipeTaskEngine(
        private val llm: LlmInference
    ) : LiteRTEngine {
        override fun openSession(temperature: Double): LiteRTSession {
            val opts = LlmInferenceSession.LlmInferenceSessionOptions.builder()
                .setTopK(40)
                .setTopP(0.95f)
                .setTemperature(temperature.toFloat().coerceIn(0.01f, 2.0f))
                .setRandomSeed(0)
                .build()
            return MediaPipeTaskSession(LlmInferenceSession.createFromOptions(llm, opts))
        }

        override fun close() {
            runCatching { llm.close() }
        }
    }

    private class MediaPipeTaskSession(
        private val session: LlmInferenceSession
    ) : LiteRTSession {
        override fun textChunks(prompt: String): Flow<String> = callbackFlow {
            session.addQueryChunk(prompt)
            val future = session.generateResponseAsync(ProgressListener { partial, done ->
                if (!partial.isNullOrEmpty()) {
                    trySend(partial)
                }
                if (done) {
                    close()
                }
            })
            future.addListener({
                try {
                    future.get()
                    close()
                } catch (t: Throwable) {
                    close(t)
                }
            }, Runnable::run)
            awaitClose {
                runCatching { session.cancelGenerateResponseAsync() }
            }
        }

        override fun cancelAndClose() {
            runCatching { session.cancelGenerateResponseAsync() }
            runCatching { session.close() }
        }
    }

    private class NativeEngine(
        private val engine: Engine,
        private val filesDir: File
    ) : LiteRTEngine {
        override fun openSession(temperature: Double): LiteRTSession {
            val samplerConfig = SamplerConfig(
                topK = 40,
                topP = 0.95,
                temperature = temperature,
                seed = 0
            )
            val loraPath = com.opendroid.ai.core.cognition.OriginNeuralAuditSpec.findExternalTransformerLoraPath(filesDir)
            val conversationConfig = if (loraPath != null) {
                com.google.ai.edge.litertlm.ConversationConfig(
                    samplerConfig = samplerConfig,
                    loraConfig = com.google.ai.edge.litertlm.LoraConfig(loraPath = loraPath)
                )
            } else {
                ConversationConfig(samplerConfig = samplerConfig)
            }
            return NativeSession(engine.createConversation(conversationConfig))
        }

        override fun close() = engine.close()
    }

    private class NativeSession(private val conversation: Conversation) : LiteRTSession {
        /**
         * Bridges the callback-based native overload via our own coroutines runtime's `callbackFlow`,
         * avoiding `litertlm-android`'s Flow wrapper calling binary-incompatible `SendChannel.close$default`.
         */
        override fun textChunks(prompt: String): Flow<String> = callbackFlow {
            val bpeDecoder = Gpt2BpeStreamDecoder()
            val callback = object : MessageCallback {
                override fun onMessage(message: Message) {
                    val rawDelta = message.contents.contents
                        .filterIsInstance<Content.Text>()
                        .joinToString("") { it.text }
                    if (rawDelta.isNotEmpty()) {
                        val delta = bpeDecoder.decodeChunk(rawDelta)
                        if (delta.isNotEmpty()) {
                            trySend(delta)
                        }
                    }
                }

                override fun onDone() {
                    val tail = bpeDecoder.flush()
                    if (tail.isNotEmpty()) {
                        trySend(tail)
                    }
                    close()
                }

                override fun onError(throwable: Throwable) {
                    val tail = bpeDecoder.flush()
                    if (tail.isNotEmpty()) {
                        trySend(tail)
                    }
                    close(throwable)
                }
            }
            try {
                conversation.sendMessageAsync(prompt, callback, emptyMap())
            } catch (t: Throwable) {
                close(t)
            }
            awaitClose {
                runCatching { conversation.cancelProcess() }
            }
        }

        /**
         * The flow from `sendMessageAsync` does not cancel anything when its collector stops,
         * so decoding has to be cancelled here. Cancelling after decoding has finished is a no-op.
         */
        override fun cancelAndClose() {
            try {
                conversation.cancelProcess()
            } catch (e: Exception) {
                Log.e(TAG, "Error cancelling LiteRT conversation: ${e.message}")
            }
            conversation.close()
        }
    }

    private suspend fun invokeLiteRTInference(
        modelPath: String,
        spec: OnDeviceModelSpec,
        prompt: String,
        maxTokens: Int,
        temperature: Float
    ): String {
        Log.i(TAG, "[INIT FLOW] Verifying model file status at: $modelPath")
        val modelFile = File(modelPath)
        if (!modelFile.exists()) {
            Log.e(TAG, "[INIT FLOW] [FAILURE] Model file does not exist: $modelPath")
            throw java.io.FileNotFoundException("Model file not downloaded / missing at path: $modelPath")
        }
        if (modelFile.isDirectory) {
            Log.e(TAG, "[INIT FLOW] [FAILURE] Model path is a directory: $modelPath")
            throw IllegalArgumentException("Invalid model path: '$modelPath' is a directory, not a file.")
        }
        if (!modelFile.canRead()) {
            Log.e(TAG, "[INIT FLOW] [FAILURE] Model file is not readable: $modelPath")
            throw IOException("Model file at '$modelPath' exists but is not readable. Check storage permissions.")
        }
        Log.i(TAG, "[INIT FLOW] [SUCCESS] Model file verified (size: ${modelFile.length()} bytes).")

        val result = engineHost.complete(modelPath, spec, prompt, maxTokens, temperature)
        Log.i(TAG, "[INIT FLOW] [SUCCESS] Inference succeeded. Received response of length ${result.length}.")
        return result
    }

    // ── Prompt building (shared with GemmaProvider pattern) ─────────────

    private fun buildPrompt(
        systemPrompt: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
        spec: OnDeviceModelSpec? = null,
        requestedMaxTokens: Int = 512
    ): String {
        val window = spec?.contextWindow ?: 2048
        val minOutput = minOf(requestedMaxTokens, 512).coerceAtLeast(PromptBudget.MIN_OUTPUT_TOKENS)

        val sbHeader = StringBuilder()
        val trimmedSystemPrompt = PromptBudget.trimSystemPrompt(systemPrompt, window)

        if (trimmedSystemPrompt.isNotEmpty()) {
            sbHeader.append("System Instructions:\n").append(trimmedSystemPrompt).append("\n\n")
        }

        if (tools.isNotEmpty()) {
            sbHeader.append("Available tools you can call:\n")
            tools.forEach { tool ->
                sbHeader.append("- Tool: ").append(tool.name).append("\n")
                sbHeader.append("  Description: ").append(tool.description).append("\n")
                sbHeader.append("  Parameters schema: ").append(tool.parameters).append("\n\n")
            }
            sbHeader.append("If you need to call a tool, respond ONLY with a JSON object conforming exactly to this format:\n")
            sbHeader.append("{\n")
            sbHeader.append("  \"toolCall\": {\n")
            sbHeader.append("    \"name\": \"TOOL_NAME\",\n")
            sbHeader.append("    \"arguments\": { ... }\n")
            sbHeader.append("  }\n")
            sbHeader.append("}\n")
            sbHeader.append("Do not add markdown formatting or backticks around the JSON. Output only the raw JSON. If no tool is needed, respond with standard text.\n\n")
        }

        val headerText = sbHeader.toString()
        val overheadTokens = PromptBudget.estimateTokens(headerText)

        val fittedMessages = PromptBudget.fitMessagesToBudget(
            messages = messages,
            contextWindow = window,
            reservedOutputTokens = minOutput,
            overheadTokens = overheadTokens
        )

        val sb = StringBuilder(headerText)
        sb.append("Conversation History:\n")
        fittedMessages.forEach { msg ->
            val sender = if (msg.sender == ChatMessage.Sender.USER) "User" else "Model"
            sb.append(sender).append(": ").append(msg.text).append("\n")
        }
        sb.append("Model:")
        return sb.toString()
    }

    private fun handleThrowable(e: Throwable, spec: OnDeviceModelSpec): Throwable {
        return when (e) {
            is IllegalStateException -> e
            is IOException -> e
            is ClassNotFoundException -> e
            is IllegalArgumentException -> e
            is UnsatisfiedLinkError -> e
            else -> {
                val msg = e.localizedMessage ?: ""
                when {
                    msg.contains("memory", ignoreCase = true) ||
                    msg.contains("OOM", ignoreCase = true) ->
                        IOException("Not enough memory to run ${spec.displayName}. Try a smaller model.", e)
                    msg.contains("GPU", ignoreCase = true) ||
                    msg.contains("delegate", ignoreCase = true) ->
                        IOException("GPU acceleration unavailable for ${spec.displayName}. Check device compatibility.", e)
                    else ->
                        IOException("LiteRT-LM error (${spec.displayName}): $msg", e)
                }
            }
        }
    }
}
