package com.opendroid.ai.core.voice

import android.util.Log
import java.io.File

/**
 * CFG scheduling modes supported by our modified `omnivoice.cpp` (`OV_ABI_VERSION 5`).
 */
enum class CfgScheduleMode(val nativeCode: Int, val label: String) {
    FULL(0, "Full CFG"),
    EVEN_ODD(1, "Even/Odd CFG"),
    FIRST_2(2, "First-2 CFG"),
    STEP0_ONLY(3, "Step-0 Only")
}

data class OmniVoiceNativeMetrics(
    val lmMs: Long = 0L,
    val codecMs: Long = 0L,
    val totalMs: Long = 0L,
    val frames: Int = 0,
    val cfgMode: Int = 0
)

/**
 * Testable port around native `libame_omnivoice_jni.so` (`ServeurpersoCom/omnivoice.cpp` + Ame patches).
 */
interface OmniVoiceNativePort {
    val isNativeAvailable: Boolean
    val loadFailureReason: String?

    fun init(
        modelPath: String,
        codecPath: String,
        device: String = "Vulkan0",
        decodeOnly: Boolean = true,
        vkCachePath: String = ""
    ): Long

    fun free(handle: Long)

    fun numCodebooks(handle: Long): Int

    fun extractVoiceRef(handle: Long, pcm24k: FloatArray): IntArray?

    fun synthesize(
        handle: Long,
        text: String,
        lang: String,
        instruct: String,
        refTokens: IntArray?,
        refT: Int,
        refText: String?,
        steps: Int,
        guidanceScale: Float,
        cfgScheduleMode: Int,
        seed: Long,
        denoise: Boolean,
        tOverride: Int = 0
    ): FloatArray?

    fun cancel(handle: Long)

    fun clearCancel(handle: Long)

    fun lastError(): String

    fun lastMetrics(handle: Long): OmniVoiceNativeMetrics

    fun setVerboseLogging(enabled: Boolean)
}

/**
 * JNI wrapper matching `app/src/main/cpp/ame_omnivoice_jni.cpp` exact package and method signatures.
 * Safely degrades on JVM unit-test hosts where Android `.so` binaries cannot load.
 */
object OmniVoiceNativeBridge : OmniVoiceNativePort {

    private const val TAG = "OmniVoiceNativeBridge"

    @Volatile
    private var loadAttempted = false

    @Volatile
    private var loaded = false

    @Volatile
    private var failureMsg: String? = null

    private fun ensureLibraryLoaded(): Boolean {
        if (loadAttempted) return loaded
        synchronized(this) {
            if (loadAttempted) return loaded
            loadAttempted = true
            try {
                System.loadLibrary("ame_omnivoice_jni")
                loaded = true
                failureMsg = null
            } catch (t: Throwable) {
                loaded = false
                failureMsg = t.message ?: t::class.java.simpleName
                runCatching { Log.w(TAG, "libame_omnivoice_jni unavailable: $failureMsg") }
            }
            return loaded
        }
    }

    override val isNativeAvailable: Boolean
        get() = ensureLibraryLoaded()

    override val loadFailureReason: String?
        get() {
            ensureLibraryLoaded()
            return failureMsg
        }

    override fun init(
        modelPath: String,
        codecPath: String,
        device: String,
        decodeOnly: Boolean,
        vkCachePath: String
    ): Long {
        if (!ensureLibraryLoaded()) return 0L
        return nativeInit(modelPath, codecPath, device, decodeOnly, vkCachePath)
    }

    override fun free(handle: Long) {
        if (handle == 0L || !ensureLibraryLoaded()) return
        nativeFree(handle)
    }

    override fun numCodebooks(handle: Long): Int {
        if (handle == 0L || !ensureLibraryLoaded()) return 0
        return nativeNumCodebooks(handle)
    }

    override fun extractVoiceRef(handle: Long, pcm24k: FloatArray): IntArray? {
        if (handle == 0L || pcm24k.isEmpty() || !ensureLibraryLoaded()) return null
        return nativeExtractVoiceRef(handle, pcm24k)
    }

    override fun synthesize(
        handle: Long,
        text: String,
        lang: String,
        instruct: String,
        refTokens: IntArray?,
        refT: Int,
        refText: String?,
        steps: Int,
        guidanceScale: Float,
        cfgScheduleMode: Int,
        seed: Long,
        denoise: Boolean,
        tOverride: Int
    ): FloatArray? {
        if (handle == 0L || text.isBlank() || !ensureLibraryLoaded()) return null
        return nativeSynthesize(
            handle,
            text,
            lang,
            instruct,
            refTokens,
            refT,
            refText,
            steps,
            guidanceScale,
            cfgScheduleMode,
            seed,
            denoise,
            tOverride
        )
    }

    override fun cancel(handle: Long) {
        if (handle == 0L || !ensureLibraryLoaded()) return
        nativeCancel(handle)
    }

    override fun clearCancel(handle: Long) {
        if (handle == 0L || !ensureLibraryLoaded()) return
        nativeClearCancel(handle)
    }

    override fun lastError(): String {
        if (!ensureLibraryLoaded()) return failureMsg ?: "Native library unavailable"
        return nativeLastError()
    }

    override fun lastMetrics(handle: Long): OmniVoiceNativeMetrics {
        if (handle == 0L || !ensureLibraryLoaded()) return OmniVoiceNativeMetrics()
        val raw = nativeLastMetrics(handle)
        return OmniVoiceNativeMetrics(
            lmMs = raw.getOrElse(0) { 0L },
            codecMs = raw.getOrElse(1) { 0L },
            totalMs = raw.getOrElse(2) { 0L },
            frames = raw.getOrElse(3) { 0L }.toInt(),
            cfgMode = raw.getOrElse(4) { 0L }.toInt()
        )
    }

    override fun setVerboseLogging(enabled: Boolean) {
        if (!ensureLibraryLoaded()) return
        nativeSetVerboseLogging(enabled)
    }

    private external fun nativeInit(
        modelPath: String,
        codecPath: String,
        device: String,
        decodeOnly: Boolean,
        vkCachePath: String
    ): Long

    private external fun nativeFree(handle: Long)

    private external fun nativeNumCodebooks(handle: Long): Int

    private external fun nativeExtractVoiceRef(handle: Long, pcm24k: FloatArray): IntArray?

    private external fun nativeSynthesize(
        handle: Long,
        text: String,
        lang: String,
        instruct: String,
        refTokens: IntArray?,
        refT: Int,
        refText: String?,
        steps: Int,
        guidanceScale: Float,
        cfgScheduleMode: Int,
        seed: Long,
        denoise: Boolean,
        tOverride: Int
    ): FloatArray?

    private external fun nativeCancel(handle: Long)

    private external fun nativeClearCancel(handle: Long)

    private external fun nativeLastError(): String

    private external fun nativeLastMetrics(handle: Long): LongArray

    private external fun nativeSetVerboseLogging(enabled: Boolean)
}

/**
 * Packed `.rvq` codec IO matching `omnivoice.cpp`'s `rvq-file.h` exact wire layout:
 * LSB-first, `codeBits` (11) per code, `[numCodebooks, refT]` row-major, no binary header.
 */
object RvqCodecUtils {

    const val DEFAULT_NUM_CODEBOOKS = 8
    const val DEFAULT_CODE_BITS = 11

    fun unpackCodes(
        bytes: ByteArray,
        numCodebooks: Int = DEFAULT_NUM_CODEBOOKS,
        codeBits: Int = DEFAULT_CODE_BITS
    ): Pair<Int, IntArray>? {
        if (bytes.isEmpty() || numCodebooks <= 0 || codeBits <= 0 || codeBits > 30) return null
        val totalBits = bytes.size.toLong() * 8L
        val bitsPerFrame = numCodebooks.toLong() * codeBits.toLong()
        val refT = (totalBits / bitsPerFrame).toInt()
        if (refT <= 0) return null

        val nCodes = refT * numCodebooks
        val out = IntArray(nCodes)
        val mask = (1L shl codeBits) - 1L
        var acc = 0L
        var bitsInAcc = 0
        var pos = 0

        for (i in 0 until nCodes) {
            while (bitsInAcc < codeBits && pos < bytes.size) {
                val b = bytes[pos++].toLong() and 0xFFL
                acc = acc or (b shl bitsInAcc)
                bitsInAcc += 8
            }
            if (bitsInAcc < codeBits) return null
            out[i] = (acc and mask).toInt()
            acc = acc ushr codeBits
            bitsInAcc -= codeBits
        }
        return refT to out
    }

    fun packCodes(
        tokens: IntArray,
        codeBits: Int = DEFAULT_CODE_BITS
    ): ByteArray {
        if (tokens.isEmpty() || codeBits <= 0 || codeBits > 30) return ByteArray(0)
        val mask = (1L shl codeBits) - 1L
        val totalBits = tokens.size.toLong() * codeBits.toLong()
        val outLen = ((totalBits + 7L) / 8L).toInt()
        val out = ByteArray(outLen)

        var acc = 0L
        var bitsInAcc = 0
        var outPos = 0

        for (code in tokens) {
            acc = acc or ((code.toLong() and mask) shl bitsInAcc)
            bitsInAcc += codeBits
            while (bitsInAcc >= 8) {
                out[outPos++] = (acc and 0xFFL).toByte()
                acc = acc ushr 8
                bitsInAcc -= 8
            }
        }
        if (bitsInAcc > 0 && outPos < out.size) {
            out[outPos] = (acc and 0xFFL).toByte()
        }
        return out
    }

    fun readRvqFile(
        file: File,
        numCodebooks: Int = DEFAULT_NUM_CODEBOOKS,
        codeBits: Int = DEFAULT_CODE_BITS
    ): Pair<Int, IntArray>? {
        if (!file.isFile || file.length() <= 0L) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return unpackCodes(bytes, numCodebooks, codeBits)
    }

    fun writeRvqFileAtomic(
        file: File,
        numCodebooks: Int,
        refT: Int,
        tokens: IntArray,
        codeBits: Int = DEFAULT_CODE_BITS
    ): Boolean {
        if (numCodebooks <= 0 || refT <= 0 || tokens.size != numCodebooks * refT) return false
        val packed = packCodes(tokens, codeBits)
        if (packed.isEmpty()) return false
        return runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeBytes(packed)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }
}
