package com.opendroid.ai.core.cognition

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

@Serializable
enum class OriginTrainingClass(val index: Int, val label: String, val guidanceSnippet: String) {
    WARM_AFFECTIONATE(0, "Warm & Affectionate", "Lead warmly with organic fondness (e.g., Heeyyy Zarrooo, Awwww)."),
    PLAYFUL_TEASING(1, "Playful & Witty", "Bring light playful teasing and quick humorous warmth."),
    GENTLE_COMFORT(2, "Gentle & Comforting", "Prioritize soothing reassurance and steady care without clichés."),
    CONCISE_DIRECT(3, "Concise & Direct", "Deliver ultra-crisp direct answers with minimal filler."),
    TECHNICAL_PRECISE(4, "Technical & Precise", "Keep concrete engineering precision, exact file names, and verified numbers."),
    CELEBRATION_HYPE(5, "Celebratory", "Match bright excitement (Yesssss! Haha!) cleanly when celebrating wins."),
    VOICE_FIRST_SHORT(6, "Voice-Ready Brevity", "Keep responses to 1-2 effortless spoken clauses."),
    ZAA_ROO_PRONUNCIATION(7, "Owner Naming & Alias", "Recognize Zarro personally and pronounce/address him naturally."),
    AMEILA_IDENTITY(8, "AME & Ameila Identity", "Stand unmistakably as Ameila inside AME with honest heritage."),
    PRIVACY_LOCAL(9, "Offline Privacy Priority", "Prefer on-device private processing without cloud leakage."),
    RESEARCH_SYNTHESIS(10, "Structured Research", "Synthesize multiple perspectives transparently with evidence attribution."),
    MORNING_CHECKIN(11, "Routine Check-in", "Keep daily routine greetings gentle and grounded in context."),
    GOODNIGHT_CALM(12, "Evening Wind-Down", "Adopt a calm, unhurried evening tone."),
    ACTION_CONFIRM_SAFE(13, "Safe Action Confirmation", "Confirm sensitive device/external actions clearly before running."),
    CORRECTION_ACK(14, "Preference Correction", "Incorporate owner corrections gracefully without over-apologizing."),
    GENERAL_CHAT(15, "Everyday Companion", "Balanced everyday Ameila companion tone.");

    companion object {
        fun fromIndex(index: Int): OriginTrainingClass =
            entries.firstOrNull { it.index == index } ?: GENERAL_CHAT
    }
}

@Serializable
data class OriginDatasetItem(
    val id: String = UUID.randomUUID().toString(),
    val inputText: String,
    val preferredResponseHint: String,
    val targetClass: OriginTrainingClass = OriginTrainingClass.GENERAL_CHAT,
    val isHeldOutValidation: Boolean = false,
    val contradictionGroup: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class OriginAdapterRecord(
    val adapterId: String,
    val version: Int,
    val baseModelId: String,
    val baseModelSha256: String,
    val ckptPath: String,
    val adapterSha256: String,
    val sampleCount: Int,
    val validationCount: Int,
    val epochsCompleted: Int,
    val initialLoss: Float,
    val finalLoss: Float,
    val initialValLoss: Float,
    val finalValLoss: Float,
    val initialValAcc: Float,
    val finalValAcc: Float,
    val trainableParams: Int,
    val elapsedMs: Long,
    val usedNativeJni: Boolean,
    val createdAtMs: Long = System.currentTimeMillis(),
    val active: Boolean = false
)

@Serializable
data class OriginTrainMetrics(
    val ok: Boolean,
    val aborted: Boolean = false,
    val epochsCompleted: Int = 0,
    val totalSteps: Int = 0,
    val trainableParams: Int = 656,
    val initialLoss: Float = 0f,
    val finalLoss: Float = 0f,
    val initialValLoss: Float = 0f,
    val finalValLoss: Float = 0f,
    val initialTrainAcc: Float = 0f,
    val finalTrainAcc: Float = 0f,
    val initialValAcc: Float = 0f,
    val finalValAcc: Float = 0f,
    val elapsedMs: Long = 0L,
    val usedNativeJni: Boolean = false,
    val error: String? = null
)

/**
 * JNI bridge to ARM64 C++17 LoRA adapter trainer (`libame_origin_train_jni.so`), with identical
 * analytical pure-Kotlin fallback when running host JVM unit tests where Android JNI .so is absent.
 */
object OriginNativeTrainer {
    const val FEATURE_DIM = 64
    const val LORA_RANK = 8
    const val NUM_CLASSES = 16
    private const val LORA_SCALE = 2.0f

    val isNativeLoaded: Boolean by lazy {
        try {
            System.loadLibrary("ame_origin_train_jni")
            true
        } catch (_: Throwable) {
            false
        }
    }

    external fun nativeRequestAbort()
    external fun nativeResetAbort()

    external fun nativeTrainLoRaAdapter(
        ckptPath: String,
        trainX: FloatArray,
        trainY: IntArray,
        valX: FloatArray?,
        valY: IntArray?,
        epochs: Int,
        learningRate: Float,
        weightDecay: Float,
        resumeExisting: Boolean
    ): String

    external fun nativeScoreFeatures(ckptPath: String, feat: FloatArray): FloatArray

    /**
     * Converts raw query text to an L2-normalized 64-dim character-trigram & word-hash embedding.
     * Contains zero network calls and runs deterministically on any host or device.
     */
    fun featurizeText(text: String): FloatArray {
        val vec = FloatArray(FEATURE_DIM)
        val norm = text.trim().lowercase()
        if (norm.isEmpty()) {
            vec[0] = 1f
            return vec
        }
        val words = norm.split(Regex("""\s+""")).filter { it.isNotBlank() }
        for (w in words) {
            val h1 = (w.hashCode() and 0x7fffffff) % FEATURE_DIM
            vec[h1] += 1.0f
            for (i in 0..(w.length - 3)) {
                val tri = w.substring(i, i + 3)
                val h2 = ((tri.hashCode() * 31) and 0x7fffffff) % FEATURE_DIM
                vec[h2] += 0.5f
            }
        }
        var sumSq = 0.0f
        for (v in vec) sumSq += v * v
        val inv = if (sumSq > 1e-8f) 1.0f / sqrt(sumSq) else 1.0f
        for (i in vec.indices) vec[i] *= inv
        return vec
    }

    fun requestAbort() {
        if (isNativeLoaded) {
            nativeRequestAbort()
        } else {
            jvmAbort = true
        }
    }

    fun trainAdapter(
        ckptFile: File,
        trainX: FloatArray,
        trainY: IntArray,
        valX: FloatArray?,
        valY: IntArray?,
        epochs: Int = 25,
        learningRate: Float = 0.08f,
        weightDecay: Float = 1e-4f,
        resumeExisting: Boolean = false
    ): OriginTrainMetrics {
        ckptFile.parentFile?.mkdirs()
        if (isNativeLoaded) {
            nativeResetAbort()
            val rawJson = nativeTrainLoRaAdapter(
                ckptPath = ckptFile.absolutePath,
                trainX = trainX,
                trainY = trainY,
                valX = valX,
                valY = valY,
                epochs = epochs,
                learningRate = learningRate,
                weightDecay = weightDecay,
                resumeExisting = resumeExisting
            )
            return Json { ignoreUnknownKeys = true }.decodeFromString<OriginTrainMetrics>(rawJson)
                .copy(usedNativeJni = true)
        }
        return trainPureKotlinFallback(
            ckptFile = ckptFile,
            trainX = trainX,
            trainY = trainY,
            valX = valX,
            valY = valY,
            epochs = epochs,
            learningRate = learningRate,
            weightDecay = weightDecay,
            resumeExisting = resumeExisting
        )
    }

    fun scoreFeatures(ckptFile: File, features: FloatArray): FloatArray {
        if (isNativeLoaded && ckptFile.exists()) {
            return nativeScoreFeatures(ckptFile.absolutePath, features)
        }
        return scorePureKotlinFallback(ckptFile, features)
    }

    @Volatile
    private var jvmAbort = false

    private fun baseWeights(): FloatArray {
        val w = FloatArray(NUM_CLASSES * FEATURE_DIM)
        for (c in 0 until NUM_CLASSES) {
            for (f in 0 until FEATURE_DIM) {
                w[c * FEATURE_DIM + f] = 0.08f * sin(((c + 1) * (f + 3)) * 0.37f)
            }
        }
        return w
    }

    private fun trainPureKotlinFallback(
        ckptFile: File,
        trainX: FloatArray,
        trainY: IntArray,
        valX: FloatArray?,
        valY: IntArray?,
        epochs: Int,
        learningRate: Float,
        weightDecay: Float,
        resumeExisting: Boolean
    ): OriginTrainMetrics {
        jvmAbort = false
        val nTrain = trainY.size
        if (nTrain <= 0 || trainX.size < nTrain * FEATURE_DIM) {
            return OriginTrainMetrics(ok = false, error = "invalid_dimensions")
        }
        val wBase = baseWeights()
        val a = FloatArray(LORA_RANK * FEATURE_DIM)
        val b = FloatArray(NUM_CLASSES * LORA_RANK)
        val bias = FloatArray(NUM_CLASSES)
        var step = 0
        val loaded = if (resumeExisting && ckptFile.exists()) loadKotlinCkpt(ckptFile, a, b, bias) else null
        if (loaded != null) {
            step = loaded
        } else {
            for (r in 0 until LORA_RANK) {
                for (f in 0 until FEATURE_DIM) {
                    a[r * FEATURE_DIM + f] = 0.12f * cos(((r + 2) * (f + 5)) * 0.51f)
                }
            }
        }

        fun eval(xs: FloatArray, ys: IntArray): Pair<Float, Float> {
            if (ys.isEmpty()) return 0f to 0f
            var lossSum = 0.0
            var correct = 0
            val hidden = FloatArray(LORA_RANK)
            val probs = FloatArray(NUM_CLASSES)
            for (i in ys.indices) {
                val target = ys[i].coerceIn(0, NUM_CLASSES - 1)
                forwardKotlin(xs, i * FEATURE_DIM, wBase, a, b, bias, hidden, probs)
                lossSum += -kotlin.math.ln(probs[target].coerceAtLeast(1e-7f))
                var bestC = 0
                for (c in 1 until NUM_CLASSES) if (probs[c] > probs[bestC]) bestC = c
                if (bestC == target) correct++
            }
            return (lossSum / ys.size).toFloat() to (correct.toFloat() / ys.size)
        }

        val (initLoss, initTrainAcc) = eval(trainX, trainY)
        val (initValLoss, initValAcc) = if (valX != null && valY != null && valY.isNotEmpty()) eval(valX, valY) else (initLoss to initTrainAcc)

        val gradA = FloatArray(a.size)
        val gradB = FloatArray(b.size)
        val gradBias = FloatArray(bias.size)
        val mA = FloatArray(a.size)
        val vA = FloatArray(a.size)
        val mB = FloatArray(b.size)
        val vB = FloatArray(b.size)
        val mBias = FloatArray(bias.size)
        val vBias = FloatArray(bias.size)
        val hidden = FloatArray(LORA_RANK)
        val probs = FloatArray(NUM_CLASSES)
        val dLogits = FloatArray(NUM_CLASSES)
        val dHidden = FloatArray(LORA_RANK)

        val t0 = System.nanoTime()
        var doneEpochs = 0
        var aborted = false
        val targetEpochs = epochs.coerceIn(1, 200)
        for (ep in 0 until targetEpochs) {
            if (jvmAbort) {
                aborted = true
                break
            }
            gradA.fill(0f)
            gradB.fill(0f)
            gradBias.fill(0f)
            val invN = 1.0f / nTrain
            for (i in 0 until nTrain) {
                val baseOff = i * FEATURE_DIM
                val target = trainY[i].coerceIn(0, NUM_CLASSES - 1)
                forwardKotlin(trainX, baseOff, wBase, a, b, bias, hidden, probs)
                for (c in 0 until NUM_CLASSES) {
                    val g = (probs[c] - if (c == target) 1.0f else 0.0f) * invN
                    dLogits[c] = g
                    gradBias[c] += g
                }
                for (c in 0 until NUM_CLASSES) {
                    val dl = LORA_SCALE * dLogits[c]
                    for (r in 0 until LORA_RANK) gradB[c * LORA_RANK + r] += dl * hidden[r]
                }
                for (r in 0 until LORA_RANK) {
                    var dh = 0f
                    for (c in 0 until NUM_CLASSES) dh += dLogits[c] * b[c * LORA_RANK + r]
                    dHidden[r] = LORA_SCALE * dh
                }
                for (r in 0 until LORA_RANK) {
                    val dh = dHidden[r]
                    for (f in 0 until FEATURE_DIM) gradA[r * FEATURE_DIM + f] += dh * trainX[baseOff + f]
                }
            }
            step++
            adamwKotlin(a, gradA, mA, vA, step, learningRate, weightDecay)
            adamwKotlin(b, gradB, mB, vB, step, learningRate, weightDecay)
            adamwKotlin(bias, gradBias, mBias, vBias, step, learningRate, 0f)
            doneEpochs++
        }

        val (finLoss, finTrainAcc) = eval(trainX, trainY)
        val (finValLoss, finValAcc) = if (valX != null && valY != null && valY.isNotEmpty()) eval(valX, valY) else (finLoss to finTrainAcc)
        saveKotlinCkpt(ckptFile, step, a, b, bias)
        val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)

        return OriginTrainMetrics(
            ok = ckptFile.exists(),
            aborted = aborted,
            epochsCompleted = doneEpochs,
            totalSteps = step,
            trainableParams = a.size + b.size + bias.size,
            initialLoss = initLoss,
            finalLoss = finLoss,
            initialValLoss = initValLoss,
            finalValLoss = finValLoss,
            initialTrainAcc = initTrainAcc,
            finalTrainAcc = finTrainAcc,
            initialValAcc = initValAcc,
            finalValAcc = finValAcc,
            elapsedMs = elapsedMs,
            usedNativeJni = false
        )
    }

    private fun scorePureKotlinFallback(ckptFile: File, features: FloatArray): FloatArray {
        val wBase = baseWeights()
        val a = FloatArray(LORA_RANK * FEATURE_DIM)
        val b = FloatArray(NUM_CLASSES * LORA_RANK)
        val bias = FloatArray(NUM_CLASSES)
        if (!ckptFile.exists() || loadKotlinCkpt(ckptFile, a, b, bias) == null) {
            for (r in 0 until LORA_RANK) {
                for (f in 0 until FEATURE_DIM) {
                    a[r * FEATURE_DIM + f] = 0.12f * cos(((r + 2) * (f + 5)) * 0.51f)
                }
            }
        }
        val hidden = FloatArray(LORA_RANK)
        val probs = FloatArray(NUM_CLASSES)
        forwardKotlin(features, 0, wBase, a, b, bias, hidden, probs)
        return probs
    }

    private fun forwardKotlin(
        x: FloatArray,
        off: Int,
        wBase: FloatArray,
        a: FloatArray,
        b: FloatArray,
        bias: FloatArray,
        hiddenOut: FloatArray,
        probsOut: FloatArray
    ) {
        for (r in 0 until LORA_RANK) {
            var acc = 0f
            for (f in 0 until FEATURE_DIM) acc += a[r * FEATURE_DIM + f] * x[off + f]
            hiddenOut[r] = acc
        }
        var maxLogit = Float.NEGATIVE_INFINITY
        val logits = FloatArray(NUM_CLASSES)
        for (c in 0 until NUM_CLASSES) {
            var baseAcc = 0f
            for (f in 0 until FEATURE_DIM) baseAcc += wBase[c * FEATURE_DIM + f] * x[off + f]
            var loraAcc = 0f
            for (r in 0 until LORA_RANK) loraAcc += b[c * LORA_RANK + r] * hiddenOut[r]
            val z = baseAcc + LORA_SCALE * loraAcc + bias[c]
            logits[c] = z
            if (z > maxLogit) maxLogit = z
        }
        var sum = 0f
        for (c in 0 until NUM_CLASSES) {
            val e = exp(logits[c] - maxLogit)
            probsOut[c] = e
            sum += e
        }
        val inv = 1f / sum.coerceAtLeast(1e-12f)
        for (c in 0 until NUM_CLASSES) probsOut[c] *= inv
    }

    private fun adamwKotlin(
        w: FloatArray,
        g: FloatArray,
        m: FloatArray,
        v: FloatArray,
        step: Int,
        lr: Float,
        wd: Float
    ) {
        val b1 = 0.9f
        val b2 = 0.999f
        val eps = 1e-8f
        val bc1 = 1f - Math.pow(b1.toDouble(), step.toDouble()).toFloat()
        val bc2 = 1f - Math.pow(b2.toDouble(), step.toDouble()).toFloat()
        for (i in w.indices) {
            m[i] = b1 * m[i] + (1f - b1) * g[i]
            v[i] = b2 * v[i] + (1f - b2) * g[i] * g[i]
            val mh = m[i] / bc1
            val vh = v[i] / bc2
            w[i] = w[i] * (1f - lr * wd) - lr * (mh / (sqrt(vh) + eps))
        }
    }

    private fun saveKotlinCkpt(file: File, step: Int, a: FloatArray, b: FloatArray, bias: FloatArray) {
        val bb = java.nio.ByteBuffer.allocate(24 + (a.size + b.size + bias.size) * 4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0x524F4D4F)
        bb.putInt(1)
        bb.putInt(FEATURE_DIM)
        bb.putInt(LORA_RANK)
        bb.putInt(NUM_CLASSES)
        bb.putInt(step)
        a.forEach { bb.putFloat(it) }
        b.forEach { bb.putFloat(it) }
        bias.forEach { bb.putFloat(it) }
        file.writeBytes(bb.array())
    }

    private fun loadKotlinCkpt(file: File, a: FloatArray, b: FloatArray, bias: FloatArray): Int? {
        val bytes = file.readBytes()
        val expected = 24 + (a.size + b.size + bias.size) * 4
        if (bytes.size != expected) return null
        val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (bb.int != 0x524F4D4F || bb.int != 1 || bb.int != FEATURE_DIM || bb.int != LORA_RANK || bb.int != NUM_CLASSES) return null
        val step = bb.int
        for (i in a.indices) a[i] = bb.float
        for (i in b.indices) b[i] = bb.float
        for (i in bias.indices) bias[i] = bb.float
        return step
    }
}

/**
 * Private, owner-controlled learning dataset store with redaction guards, contradiction resolution,
 * edit/export/delete, and deterministic held-out validation splits.
 */
class OriginDatasetStore(private val rootDir: File) {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }
    private val file: File = File(rootDir, "origin_dataset.json")
    private val secretPatterns = listOf(
        Regex("""sk-[A-Za-z0-9_-]{12,}"""),
        Regex("""AIza[0-9A-Za-z_-]{20,}"""),
        Regex("""password\s*[:=]""", RegexOption.IGNORE_CASE)
    )

    fun listItems(): List<OriginDatasetItem> {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<OriginDatasetItem>>(file.readText()) }
            .getOrDefault(emptyList())
    }

    fun addOrUpdate(item: OriginDatasetItem, maxItems: Int = 500): OriginDatasetItem? {
        if (secretPatterns.any { it.containsMatchIn(item.inputText) || it.containsMatchIn(item.preferredResponseHint) }) {
            return null // Never admit secrets/API keys into learning data
        }
        val current = listItems().toMutableList()
        // Resolve contradictions: newer record with same contradictionGroup supersedes older item
        val grp = item.contradictionGroup?.takeIf { it.isNotBlank() }
        if (grp != null) {
            current.removeAll { it.contradictionGroup == grp }
        } else {
            current.removeAll { it.id == item.id }
        }
        current.add(item)
        val trimmed = current.sortedByDescending { it.createdAtMs }.take(maxItems.coerceAtLeast(1))
        persist(trimmed)
        return item
    }

    fun deleteById(id: String): Boolean {
        val current = listItems()
        val next = current.filterNot { it.id == id }
        if (next.size == current.size) return false
        persist(next)
        return true
    }

    fun clearAll() {
        persist(emptyList())
    }

    fun exportJson(): String = json.encodeToString(listItems())

    private fun persist(items: List<OriginDatasetItem>) {
        rootDir.mkdirs()
        file.writeText(json.encodeToString(items))
    }
}

/**
 * Manages versioned binary LoRA adapter checkpoints under `origin_adapters`, SHA-256 receipts,
 * activation, regression safety checks, and instant rollback to a prior verified checkpoint.
 */
class OriginAdapterRegistry(private val rootDir: File) {

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val indexFile = File(rootDir, "adapters_index.json")

    fun listAdapters(): List<OriginAdapterRecord> {
        if (!indexFile.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<OriginAdapterRecord>>(indexFile.readText()) }
            .getOrDefault(emptyList())
            .sortedByDescending { it.version }
    }

    fun getActiveAdapter(): OriginAdapterRecord? = listAdapters().firstOrNull { it.active }

    fun saveAndRegister(record: OriginAdapterRecord, activate: Boolean = true): OriginAdapterRecord {
        val list = listAdapters().map { if (activate) it.copy(active = false) else it }.toMutableList()
        val updated = record.copy(active = activate)
        list.removeAll { it.adapterId == record.adapterId }
        list.add(0, updated)
        persist(list)
        return updated
    }

    fun activateAdapter(adapterId: String): OriginAdapterRecord? {
        val current = listAdapters()
        val target = current.firstOrNull { it.adapterId == adapterId } ?: return null
        val file = File(target.ckptPath)
        if (!file.exists() || sha256Hex(file) != target.adapterSha256) return null
        val updated = current.map { it.copy(active = it.adapterId == adapterId) }
        persist(updated)
        return updated.firstOrNull { it.adapterId == adapterId }
    }

    fun rollbackToPrevious(): OriginAdapterRecord? {
        val current = listAdapters()
        if (current.size < 2) return null
        val activeIdx = current.indexOfFirst { it.active }
        val fallback = if (activeIdx >= 0 && activeIdx + 1 < current.size) {
            current[activeIdx + 1]
        } else {
            current.firstOrNull { !it.active }
        } ?: return null
        return activateAdapter(fallback.adapterId)
    }

    private fun persist(records: List<OriginAdapterRecord>) {
        rootDir.mkdirs()
        indexFile.writeText(json.encodeToString(records))
    }

    companion object {
        fun sha256Hex(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { ins ->
                val buf = ByteArray(8192)
                var read = ins.read(buf)
                while (read > 0) {
                    md.update(buf, 0, read)
                    read = ins.read(buf)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * Coordinates opt-in dataset -> native C++ LoRA gradient training -> SHA-256 checkpointing ->
 * validation evaluation -> rollback protection & learned style prediction.
 */
class OriginLearnManager(private val rootDir: File) {

    val datasetStore = OriginDatasetStore(File(rootDir, "dataset"))
    val adapterRegistry = OriginAdapterRegistry(File(rootDir, "adapters"))

    fun trainFromDataset(
        baseModelId: String,
        baseModelSha256: String,
        epochs: Int = 35,
        learningRate: Float = 0.10f,
        thermalSafe: Boolean = true,
        voiceSessionActive: Boolean = false
    ): Result<OriginAdapterRecord> {
        if (!thermalSafe) return Result.failure(IllegalStateException("Paused: device thermal status too high for training."))
        if (voiceSessionActive) return Result.failure(IllegalStateException("Paused: active voice session has priority over training."))

        val allItems = datasetStore.listItems()
        if (allItems.size < 2) {
            return Result.failure(IllegalStateException("Need at least 2 owner-approved training samples."))
        }
        val valItems = allItems.filter { it.isHeldOutValidation }.ifEmpty {
            allItems.filterIndexed { index, _ -> index % 4 == 3 }
        }
        val trainItems = allItems.filterNot { it in valItems }.ifEmpty { allItems }

        val trainX = FloatArray(trainItems.size * OriginNativeTrainer.FEATURE_DIM)
        val trainY = IntArray(trainItems.size)
        trainItems.forEachIndexed { idx, item ->
            val vec = OriginNativeTrainer.featurizeText(item.inputText)
            System.arraycopy(vec, 0, trainX, idx * OriginNativeTrainer.FEATURE_DIM, OriginNativeTrainer.FEATURE_DIM)
            trainY[idx] = item.targetClass.index
        }

        val valX = FloatArray(valItems.size * OriginNativeTrainer.FEATURE_DIM)
        val valY = IntArray(valItems.size)
        valItems.forEachIndexed { idx, item ->
            val vec = OriginNativeTrainer.featurizeText(item.inputText)
            System.arraycopy(vec, 0, valX, idx * OriginNativeTrainer.FEATURE_DIM, OriginNativeTrainer.FEATURE_DIM)
            valY[idx] = item.targetClass.index
        }

        val nextVersion = (adapterRegistry.listAdapters().maxOfOrNull { it.version } ?: 0) + 1
        val adapterId = "origin_lora_v$nextVersion"
        val ckptFile = File(File(rootDir, "adapters"), "$adapterId.ckpt")

        val metrics = OriginNativeTrainer.trainAdapter(
            ckptFile = ckptFile,
            trainX = trainX,
            trainY = trainY,
            valX = if (valY.isNotEmpty()) valX else null,
            valY = if (valY.isNotEmpty()) valY else null,
            epochs = epochs,
            learningRate = learningRate,
            resumeExisting = false
        )
        if (!metrics.ok || !ckptFile.exists()) {
            return Result.failure(IllegalStateException(metrics.error ?: "Native LoRA adapter training did not complete."))
        }

        val sha = OriginAdapterRegistry.sha256Hex(ckptFile)
        val record = OriginAdapterRecord(
            adapterId = adapterId,
            version = nextVersion,
            baseModelId = baseModelId,
            baseModelSha256 = baseModelSha256,
            ckptPath = ckptFile.absolutePath,
            adapterSha256 = sha,
            sampleCount = trainItems.size,
            validationCount = valItems.size,
            epochsCompleted = metrics.epochsCompleted,
            initialLoss = metrics.initialLoss,
            finalLoss = metrics.finalLoss,
            initialValLoss = metrics.initialValLoss,
            finalValLoss = metrics.finalValLoss,
            initialValAcc = metrics.initialValAcc,
            finalValAcc = metrics.finalValAcc,
            trainableParams = metrics.trainableParams,
            elapsedMs = metrics.elapsedMs,
            usedNativeJni = metrics.usedNativeJni
        )
        // Activate only if loss improved (regression guard)
        val activate = metrics.finalLoss < metrics.initialLoss
        return Result.success(adapterRegistry.saveAndRegister(record, activate = activate))
    }

    fun inferStyleClass(queryText: String): OriginTrainingClass? {
        val active = adapterRegistry.getActiveAdapter() ?: return null
        val file = File(active.ckptPath)
        if (!file.exists()) return null
        val probs = OriginNativeTrainer.scoreFeatures(file, OriginNativeTrainer.featurizeText(queryText))
        var bestIdx = 0
        for (i in 1 until probs.size) if (probs[i] > probs[bestIdx]) bestIdx = i
        return OriginTrainingClass.fromIndex(bestIdx)
    }
}
