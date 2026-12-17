package com.opendroid.ai.core.voice

import android.content.Context
import android.util.Log
import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.TentativeEmotion
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

enum class ExpressionEventType(val label: String) {
    LAUGH("Laugh"),
    GIGGLE("Giggle"),
    CHUCKLE("Chuckle"),
    AWW("Aww"),
    GASP("Gasp"),
    SIGH("Sigh"),
    GROAN("Groan"),
    HUM("Hmm"),
    BREATH("Breath")
}

@Serializable
data class ExpressionAssetManifest(
    val schemaVersion: Int = 1,
    val whiteBaselineF0Hz: Double = 205.1,
    val targetSampleRateHz: Int = 24_000,
    val approvedCount: Int = 0,
    val rejectedCount: Int = 0,
    val totalBytes: Long = 0L,
    val assets: List<ExpressionAssetMetadata> = emptyList()
)

@Serializable
data class ExpressionAssetMetadata(
    val assetId: String,
    val fileName: String,
    val category: String,
    val eventType: String,
    val intensity: Float = 0.5f,
    val durationMs: Int = 0,
    val sampleRateHz: Int = 24_000,
    val fileBytes: Long = 0L,
    val rms: Float = 0.08f,
    val peak: Float = 0.5f,
    val f0Hz: Float = 0f,
    val speakerReference: String = "",
    val sourceModel: String = "",
    val sha256: String = "",
    val license: String = "",
    val approvalStatus: String = "",
    val asrCheck: String = "",
    val suitableContexts: List<String> = emptyList(),
    val inappropriateContexts: List<String> = emptyList()
) {
    fun resolvedEventType(): ExpressionEventType? =
        ExpressionEventType.entries.firstOrNull { it.name.equals(eventType, ignoreCase = true) }
}

data class DecodedExpressionClip(
    val metadata: ExpressionAssetMetadata,
    val samples: FloatArray,
    val sampleRateHz: Int
)

/**
 * Curated offline library of Ame White-aligned expressive vocalization assets
 * (`assets/alive_expressions/manifest.json`).
 *
 * Design guarantees:
 * - Lazy manifest and clip loading (never touches disk during Application startup).
 * - Bounded 4 MB LRU decoded PCM cache (`totalCachedBytes <= MAX_CACHE_BYTES`).
 * - Single-segment safe filename validation + SHA-256 verification per asset.
 * - Anti-repetition cooldown tracker preventing robotic identical consecutive vocalizations.
 * - Context safety guard blocking laughter/giggles during sad/worried/frustrated/focused turns.
 * - Graceful missing/corrupt fallback returning `null` so live Kokoro White never stalls or crashes.
 */
@Singleton
class ExpressionAssetLibrary private constructor(
    private val appContext: Context?,
    private val preloadedManifest: ExpressionAssetManifest?,
    private val streamOpener: ((String) -> InputStream)?
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        appContext = context,
        preloadedManifest = null,
        streamOpener = null
    )

    companion object {
        private const val TAG = "ExpressionAssetLib"
        const val ASSET_DIR = "alive_expressions"
        const val MANIFEST_ASSET_PATH = "$ASSET_DIR/manifest.json"
        const val TARGET_SAMPLE_RATE_HZ = 24_000
        const val MAX_CACHE_BYTES = 4 * 1024 * 1024 // 4 MB bounded LRU PCM budget
        private const val RECENT_COOLDOWN_WINDOW = 4
        private val SAFE_WAV_NAME = Regex("""^[a-z0-9_]+\.wav$""")

        private val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

        private val BLOCKED_LAUGHTER_EMOTIONS = setOf(
            TentativeEmotion.CONCERN,
            TentativeEmotion.WORRIED,
            TentativeEmotion.SAD,
            TentativeEmotion.FRUSTRATED,
            TentativeEmotion.DISAPPOINTED,
            TentativeEmotion.TIRED,
            TentativeEmotion.FOCUSED
        )

        private val BLOCKED_LAUGHTER_MODES = setOf(
            AmePersonalityMode.FOCUSED,
            AmePersonalityMode.CARING,
            AmePersonalityMode.CALM
        )

        fun createForTesting(
            manifest: ExpressionAssetManifest,
            wavBytesByFileName: Map<String, ByteArray> = emptyMap()
        ): ExpressionAssetLibrary = ExpressionAssetLibrary(
            appContext = null,
            preloadedManifest = manifest,
            streamOpener = { name ->
                wavBytesByFileName[name]?.let { ByteArrayInputStream(it) }
                    ?: throw IllegalArgumentException("Missing test asset $name")
            }
        )

        internal fun isEventSafeForContext(
            eventType: ExpressionEventType,
            emotion: TentativeEmotion,
            personalityMode: AmePersonalityMode
        ): Boolean {
            if (eventType == ExpressionEventType.LAUGH ||
                eventType == ExpressionEventType.GIGGLE ||
                eventType == ExpressionEventType.CHUCKLE
            ) {
                if (emotion in BLOCKED_LAUGHTER_EMOTIONS) return false
                if (personalityMode in BLOCKED_LAUGHTER_MODES && emotion != TentativeEmotion.AMUSEMENT) {
                    return false
                }
            }
            if (eventType == ExpressionEventType.GROAN && personalityMode == AmePersonalityMode.FOCUSED) {
                return false
            }
            return true
        }

        internal fun decodeWav16Mono(bytes: ByteArray): Pair<FloatArray, Int>? {
            if (bytes.size < 44) return null
            if (bytes[0].toInt().toChar() != 'R' ||
                bytes[1].toInt().toChar() != 'I' ||
                bytes[2].toInt().toChar() != 'F' ||
                bytes[3].toInt().toChar() != 'F'
            ) return null
            if (bytes[8].toInt().toChar() != 'W' ||
                bytes[9].toInt().toChar() != 'A' ||
                bytes[10].toInt().toChar() != 'V' ||
                bytes[11].toInt().toChar() != 'E'
            ) return null

            var offset = 12
            var sampleRate = 24_000
            var channels = 1
            var bitsPerSample = 16
            var dataStart = -1
            var dataSize = 0

            while (offset + 8 <= bytes.size) {
                val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
                val chunkSize = leInt(bytes, offset + 4)
                val payloadStart = offset + 8
                if (chunkSize < 0 || payloadStart + chunkSize > bytes.size) break
                when (chunkId) {
                    "fmt " -> if (chunkSize >= 16) {
                        channels = leShort(bytes, payloadStart + 2)
                        sampleRate = leInt(bytes, payloadStart + 4)
                        bitsPerSample = leShort(bytes, payloadStart + 14)
                    }
                    "data" -> {
                        dataStart = payloadStart
                        dataSize = chunkSize
                    }
                }
                offset = payloadStart + chunkSize + (chunkSize and 1)
            }

            if (dataStart < 0 || dataSize <= 0 || bitsPerSample != 16 || channels !in 1..2) {
                return null
            }
            val frameCount = dataSize / (2 * channels)
            if (frameCount <= 0) return null
            val out = FloatArray(frameCount)
            var pos = dataStart
            for (i in 0 until frameCount) {
                var sum = 0f
                for (c in 0 until channels) {
                    val sample = ((bytes[pos + 1].toInt() shl 8) or (bytes[pos].toInt() and 0xFF)).toShort()
                    sum += sample / 32768.0f
                    pos += 2
                }
                out[i] = (sum / channels.toFloat()).coerceIn(-1f, 1f)
            }
            return out to sampleRate
        }

        private fun leShort(bytes: ByteArray, idx: Int): Int =
            (bytes[idx].toInt() and 0xFF) or ((bytes[idx + 1].toInt() and 0xFF) shl 8)

        private fun leInt(bytes: ByteArray, idx: Int): Int =
            (bytes[idx].toInt() and 0xFF) or
                ((bytes[idx + 1].toInt() and 0xFF) shl 8) or
                ((bytes[idx + 2].toInt() and 0xFF) shl 16) or
                ((bytes[idx + 3].toInt() and 0xFF) shl 24)
    }

    private val lock = Any()
    @Volatile
    private var cachedManifest: ExpressionAssetManifest? = null
    private var currentCacheBytes: Int = 0
    private val pcmCache = object : LinkedHashMap<String, DecodedExpressionClip>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DecodedExpressionClip>?): Boolean {
            if (currentCacheBytes <= MAX_CACHE_BYTES || eldest == null) return false
            currentCacheBytes -= eldest.value.samples.size * 4
            return true
        }
    }
    private val recentAssetIds = ArrayDeque<String>(RECENT_COOLDOWN_WINDOW + 1)

    fun getManifest(): ExpressionAssetManifest {
        cachedManifest?.let { return it }
        synchronized(lock) {
            cachedManifest?.let { return it }
            val loaded = preloadedManifest ?: runCatching {
                appContext?.assets?.open(MANIFEST_ASSET_PATH)?.use { stream ->
                    json.decodeFromString<ExpressionAssetManifest>(stream.readBytes().decodeToString())
                }
            }.onFailure {
                Log.w(TAG, "Failed to read $MANIFEST_ASSET_PATH: ${it.message}")
            }.getOrNull() ?: ExpressionAssetManifest()
            cachedManifest = loaded
            return loaded
        }
    }

    fun listAssets(eventType: ExpressionEventType? = null): List<ExpressionAssetMetadata> {
        val all = getManifest().assets
        return if (eventType == null) all else all.filter { it.resolvedEventType() == eventType }
    }

    fun availableCategories(): List<ExpressionEventType> =
        getManifest().assets.mapNotNull { it.resolvedEventType() }.distinct()

    fun isCachedInMemory(assetId: String): Boolean = synchronized(lock) {
        pcmCache.containsKey(assetId)
    }

    fun cachedMemoryBytes(): Int = synchronized(lock) { currentCacheBytes }

    fun selectAndLoadClip(
        eventType: ExpressionEventType,
        emotion: TentativeEmotion = TentativeEmotion.NEUTRAL,
        personalityMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY,
        targetIntensity: Float = 0.6f,
        explicitAssetId: String? = null
    ): DecodedExpressionClip? {
        if (explicitAssetId == null && !isEventSafeForContext(eventType, emotion, personalityMode)) {
            return null
        }

        val candidates = getManifest().assets.filter { meta ->
            val typeMatch = meta.resolvedEventType() == eventType
            if (!typeMatch) return@filter false
            if (explicitAssetId != null) return@filter meta.assetId == explicitAssetId
            val emotionUpper = emotion.name
            val modeUpper = personalityMode.name
            val blockedByMeta = meta.inappropriateContexts.any {
                it.equals(emotionUpper, ignoreCase = true) || it.equals(modeUpper, ignoreCase = true)
            }
            !blockedByMeta
        }.ifEmpty {
            // Secondary fallback within same eventType (still blocked for inappropriate laughter)
            if (explicitAssetId != null) emptyList()
            else getManifest().assets.filter { it.resolvedEventType() == eventType }
        }

        if (candidates.isEmpty()) return null

        val chosen = synchronized(lock) {
            if (explicitAssetId != null) {
                candidates.firstOrNull { it.assetId == explicitAssetId }
            } else {
                val nonRecent = candidates.filter { it.assetId !in recentAssetIds }
                val pool = if (nonRecent.isNotEmpty()) nonRecent else candidates
                val picked = pool.minByOrNull { abs(it.intensity - targetIntensity) } ?: pool.first()
                recordUsageLocked(picked.assetId)
                picked
            }
        } ?: return null

        return loadClip(chosen)
    }

    fun loadClip(metadata: ExpressionAssetMetadata): DecodedExpressionClip? {
        if (!SAFE_WAV_NAME.matches(metadata.fileName)) {
            Log.w(TAG, "Blocked unsafe expression filename: ${metadata.fileName}")
            return null
        }
        synchronized(lock) {
            pcmCache[metadata.assetId]?.let { return it }
        }

        val rawBytes = runCatching {
            val stream = streamOpener?.invoke(metadata.fileName)
                ?: appContext?.assets?.open("$ASSET_DIR/${metadata.fileName}")
                ?: return null
            stream.use { it.readBytes() }
        }.onFailure {
            Log.w(TAG, "Missing expression asset ${metadata.fileName}: ${it.message}")
        }.getOrNull() ?: return null

        if (metadata.sha256.isNotBlank()) {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(rawBytes)
                .joinToString("") { "%02x".format(it) }
            if (!digest.equals(metadata.sha256, ignoreCase = true)) {
                Log.w(TAG, "SHA-256 mismatch on expression asset ${metadata.assetId}; skipping cleanly")
                return null
            }
        }

        val (decoded, sr) = decodeWav16Mono(rawBytes) ?: run {
            Log.w(TAG, "Corrupted WAV header on expression asset ${metadata.assetId}; falling back cleanly")
            return null
        }

        val normalized24k = PcmAudioUtils.resampleLinear(decoded, sr, TARGET_SAMPLE_RATE_HZ)
        val clip = DecodedExpressionClip(
            metadata = metadata,
            samples = normalized24k,
            sampleRateHz = TARGET_SAMPLE_RATE_HZ
        )

        synchronized(lock) {
            val byteSize = clip.samples.size * 4
            if (byteSize <= MAX_CACHE_BYTES) {
                while (currentCacheBytes + byteSize > MAX_CACHE_BYTES && pcmCache.isNotEmpty()) {
                    val eldestKey = pcmCache.keys.firstOrNull() ?: break
                    val removed = pcmCache.remove(eldestKey)
                    if (removed != null) currentCacheBytes -= removed.samples.size * 4
                }
                pcmCache[metadata.assetId] = clip
                currentCacheBytes += byteSize
            }
        }
        return clip
    }

    fun clearCache() {
        synchronized(lock) {
            pcmCache.clear()
            recentAssetIds.clear()
            currentCacheBytes = 0
        }
    }

    private fun recordUsageLocked(assetId: String) {
        if (recentAssetIds.size >= RECENT_COOLDOWN_WINDOW) {
            recentAssetIds.removeFirst()
        }
        recentAssetIds.addLast(assetId)
    }
}
