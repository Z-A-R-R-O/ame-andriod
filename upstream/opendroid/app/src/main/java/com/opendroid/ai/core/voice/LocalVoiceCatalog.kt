package com.opendroid.ai.core.voice

/**
 * Clean descriptor for an Android TTS voice enumerated directly from the device's
 * installed TTS engine(s), without fabricating unsupported metadata such as gender.
 */
data class InstalledVoiceDescriptor(
    val name: String,
    val enginePackage: String,
    val localeTag: String,
    val displayLabel: String,
    val quality: Int,
    val latency: Int,
    val isNetworkRequired: Boolean,
    val isInstalled: Boolean,
    val isProposedDefault: Boolean = false
)

/**
 * Architecture boundary for optional future local neural TTS (e.g., Sherpa-ONNX Kokoro INT8
 * or Piper VITS, which already exist in the bundled sherpa-onnx AAR as `OfflineTts`).
 */
interface OfflineNeuralTtsPort {
    val engineName: String
    val license: String
    fun isModelReady(): Boolean
    fun synthesizePcm(text: String, speed: Float): FloatArray?
    fun release()
}

/**
 * Curated offline voice ranking and transparent metadata presentation for Operation Velvet.
 */
object LocalVoiceCatalog {

    const val METADATA_HONESTY_NOTE =
        "Android's public Voice API does not report speaker gender. Tap Preview to audition offline voices directly on your device."

    const val DEFAULT_PREVIEW_SAMPLE =
        "Hi Zarro, I'm Ameila inside AME. My voice runs softly and calmly right here on your phone."

    /**
     * Curated priority order among offline `en-US` and `en-IN` voices verified on physical hardware
     * (preferring specific neural local voices over the generic `en-IN-language` fallback).
     */
    val PROPOSED_LOCAL_PRIORITY: List<String> = listOf(
        "en-us-x-sfg-local",
        "en-us-x-tpf-local",
        "en-us-x-iog-local",
        "en-in-x-ena-local",
        "en-us-x-tpc-local",
        "en-in-x-enc-local",
        "en-us-x-iob-local",
        "en-in-x-end-local",
        "en-us-x-iom-local"
    )

    private val friendlyVoiceSuffixes: Map<String, String> = mapOf(
        "en-us-x-sfg-local" to "English (US) · Studio Local A",
        "en-us-x-tpf-local" to "English (US) · Studio Local B",
        "en-us-x-iog-local" to "English (US) · Conversational A",
        "en-us-x-tpc-local" to "English (US) · Conversational B",
        "en-us-x-iob-local" to "English (US) · Conversational C",
        "en-us-x-iom-local" to "English (US) · Conversational D",
        "en-us-x-iol-local" to "English (US) · Conversational E",
        "en-us-x-tpd-local" to "English (US) · Warm Local",
        "en-in-x-ena-local" to "English (India) · Clear Local A",
        "en-in-x-enc-local" to "English (India) · Clear Local B",
        "en-in-x-end-local" to "English (India) · Clear Local C",
        "en-in-x-ene-local" to "English (India) · Clear Local D",
        "ta-in-x-tac-local" to "Tamil (India) · Local A",
        "ta-in-x-tad-local" to "Tamil (India) · Local B"
    )

    fun friendlyDisplayName(voiceName: String, localeTag: String): String {
        friendlyVoiceSuffixes[voiceName]?.let { return it }
        return if (voiceName.endsWith("-language")) {
            "$localeTag · System Default"
        } else {
            "$localeTag · $voiceName"
        }
    }

    /** Picks the best installed offline voice matching priority order and optional language hint. */
    fun selectBestVoice(
        voices: List<InstalledVoiceDescriptor>,
        userPreferredVoiceName: String,
        detectedLanguageTag: String? = null
    ): InstalledVoiceDescriptor? {
        val installedOffline = voices.filter { it.isInstalled && !it.isNetworkRequired }
        if (installedOffline.isEmpty()) return null

        // If spoken utterance is explicitly Tamil/Hindi and a matching installed offline voice exists, prefer it.
        if (detectedLanguageTag != null) {
            val langMatches = installedOffline
                .filter { it.localeTag.startsWith(detectedLanguageTag, ignoreCase = true) }
                .sortedWith(compareByDescending<InstalledVoiceDescriptor> { !it.name.endsWith("-language") }.thenByDescending { it.quality })
            if (langMatches.isNotEmpty()) {
                return langMatches.first()
            }
        }

        // Respect Zarro's explicit saved voice selection when installed offline.
        val preferredTrimmed = userPreferredVoiceName.trim()
        if (preferredTrimmed.isNotEmpty()) {
            installedOffline.firstOrNull { it.name == preferredTrimmed }?.let { return it }
        }

        // Fall back to the highest-priority curated local voice present on the phone.
        for (candidate in PROPOSED_LOCAL_PRIORITY) {
            installedOffline.firstOrNull { it.name == candidate }?.let { return it }
        }

        return installedOffline
            .sortedWith(compareByDescending<InstalledVoiceDescriptor> { !it.name.endsWith("-language") }.thenByDescending { it.quality })
            .firstOrNull()
    }
}
