package com.opendroid.ai.core.voice

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

@Serializable
enum class IdentityApprovalStatus(val label: String) {
    APPROVED("Approved"),
    PROVISIONAL("Provisional"),
    EXPERIMENTAL("Experimental")
}

/**
 * Immutable versioned voice identity metadata for Ame's OmniVoice Adaptive speaker conditioning
 * (Operation RESONANCE / AETHER II).
 */
@Serializable
data class VoiceIdentityProfile(
    val identityId: String,
    val displayName: String,
    val shortLabel: String,
    val subtitle: String,
    val instructHint: String,
    val generationSeed: Long = 101L,
    val approvalStatus: IdentityApprovalStatus = IdentityApprovalStatus.PROVISIONAL,
    val referenceWavName: String = "",
    val referenceText: String = ResonanceIdentityCatalog.ANCHOR_TEXT,
    val referenceSha256: String = "",
    val rvqFileName: String = "${identityId}_01_anchor.rvq",
    val compactReferenceText: String = ResonanceIdentityCatalog.COMPACT_ANCHOR_TEXT,
    val compactRvqFileName: String = "${identityId}_compact.rvq",
    val modelRevision: String = DEFAULT_MODEL_REVISION,
    val codecRevision: String = DEFAULT_CODEC_REVISION,
    val defaultPace: Float = KokoroModelSpec.DEFAULT_SPEED,
    val defaultCfgGuidance: Float = 2.0f,
    val provenanceNote: String = DEFAULT_PROVENANCE_NOTE,
    val customPronunciations: Map<String, String> = DEFAULT_PRONUNCIATIONS
) {
    fun cacheRevisionTag(): String =
        "$modelRevision|$codecRevision|$referenceSha256|${referenceText.hashCode()}|${compactReferenceText.hashCode()}"

    companion object {
        const val DEFAULT_MODEL_REVISION = "omnivoice-base-Q8_0:2882d887"
        const val DEFAULT_CODEC_REVISION = "omnivoice-tokenizer-Q4_K_M:988fc32b"
        const val DEFAULT_PROVENANCE_NOTE =
            "Runtime: omnivoice.cpp (MIT) + k2-fsa/OmniVoice code (Apache-2.0); Weights: k2-fsa/OmniVoice (CC-BY-NC); Speaker: Synthesized in Ame RESONANCE."

        val DEFAULT_PRONUNCIATIONS: Map<String, String> = linkedMapOf(
            "Zarro" to "Zarro",
            "Ameila" to "Ameila",
            "AME" to "AME",
            "Ame" to "Ame",
            "Zenro" to "Zenro"
        )
    }
}

/**
 * Validated in-memory RVQ speaker reference ready for `ov_synthesize`.
 */
data class CachedVoiceReference(
    val identityId: String,
    val tokens: IntArray,
    val refT: Int,
    val numCodebooks: Int,
    val refText: String,
    val isCompact: Boolean,
    val revisionTag: String
)

@Serializable
private data class RvqCacheSidecar(
    val identityId: String,
    val revisionTag: String,
    val refText: String,
    val numCodebooks: Int,
    val refT: Int,
    val rvqSha256: String,
    val isCompact: Boolean
)

@Serializable
data class VoiceIdentityStoreSnapshot(
    val activeIdentityId: String = ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID,
    val approvedIdentityId: String? = ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID,
    val angelicIdentityMigrated: Boolean = false,
    val profiles: List<VoiceIdentityProfile> = ResonanceIdentityCatalog.CANDIDATES
)

/**
 * Ensures OmniVoice prompts never receive unsupported CMUdict bracketed phonemes like `[Z AA1 R OW0]`,
 * which S24 testing proved causes garbled BPE output ("He's our only...").
 */
object VoicePronunciationGuard {

    private val CMU_BRACKET_REGEX = Regex("""\[[A-Z0-9\s]{4,}\]""")
    private val NONVERBAL_WHITELIST = setOf(
        "[laughter]",
        "[sigh]",
        "[confirmation-en]",
        "[question-en]",
        "[question-ah]",
        "[question-oh]",
        "[question-ei]",
        "[question-yi]",
        "[surprise-ah]",
        "[surprise-oh]",
        "[surprise-wa]",
        "[surprise-yo]",
        "[dissatisfaction-hnn]"
    )

    fun sanitizePronunciationReplacement(replacement: String, fallback: String): String {
        val cleaned = CMU_BRACKET_REGEX.replace(replacement, "").trim()
        return cleaned.ifBlank { fallback }
    }

    fun applyValidatedPronunciations(
        text: String,
        pronunciations: Map<String, String> = VoiceIdentityProfile.DEFAULT_PRONUNCIATIONS
    ): String {
        if (text.isBlank() || pronunciations.isEmpty()) return text
        var result = text
        for ((term, rawReplacement) in pronunciations) {
            val cleanTerm = term.trim()
            if (cleanTerm.isEmpty()) continue
            val safeReplacement = sanitizePronunciationReplacement(rawReplacement, cleanTerm)
            if (safeReplacement.equals(cleanTerm, ignoreCase = false)) continue
            val possessivePattern = Regex("""\b${Regex.escape(cleanTerm)}['’]s\b""", RegexOption.IGNORE_CASE)
            result = result.replace(possessivePattern, "$safeReplacement's")
            val wordPattern = Regex("""\b${Regex.escape(cleanTerm)}\b""", RegexOption.IGNORE_CASE)
            result = result.replace(wordPattern, safeReplacement)
        }
        return CMU_BRACKET_REGEX.replace(result) { match ->
            if (match.value in NONVERBAL_WHITELIST) match.value else ""
        }.replace(Regex("""\s{2,}"""), " ").trim()
    }

    fun isSupportedNonverbalTag(tag: String): Boolean = tag in NONVERBAL_WHITELIST

    private val LETTER_TWO_DIGIT_REGEX = Regex("""\b([A-Za-z])(\d{2})\b""")
    private val AMEILA_POSS_REGEX = Regex("""\bAmeila['’]s\b""", RegexOption.IGNORE_CASE)
    private val AMEILA_REGEX = Regex("""\bAmeila\b""", RegexOption.IGNORE_CASE)
    private val AME_ACRO_POSS_REGEX = Regex("""\bAME['’]s\b""")
    private val AME_ACRO_REGEX = Regex("""\bAME\b""")

    private val TEENS = arrayOf(
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
        "sixteen", "seventeen", "eighteen", "nineteen"
    )
    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty",
        "sixty", "seventy", "eighty", "ninety"
    )
    private val ONES = arrayOf(
        "", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine"
    )

    private fun twoDigitWords(n: Int): String = when {
        n < 10 -> "oh ${ONES[n]}"
        n in 10..19 -> TEENS[n - 10]
        n % 10 == 0 -> TENS[n / 10]
        else -> "${TENS[n / 10]}-${ONES[n % 10]}"
    }

    /**
     * OmniVoice-only spoken phonetic normalization at the native C++ synthesis boundary.
     * Converts "Ameila" -> "Uh may luh", "AME" -> "A M E", and "S24" -> "S twenty-four"
     * while preserving "Zarro" intact (matching ANGELIC's own reference prompt; hyphenating
     * "Zah-roo" caused English BPE misarticulation in "Hey, Zarro!").
     */
    fun applyOmniVoiceSpokenPhonetics(
        text: String,
        pronunciations: Map<String, String> = VoiceIdentityProfile.DEFAULT_PRONUNCIATIONS
    ): String {
        if (text.isBlank()) return text
        var out = text
        val ameilaCustom = pronunciations["Ameila"]?.takeIf { !it.equals("Ameila", ignoreCase = true) }
        if (ameilaCustom == null) {
            out = AMEILA_POSS_REGEX.replace(out, "Uh may luh's")
            out = AMEILA_REGEX.replace(out, "Uh may luh")
        }
        val ameCustom = pronunciations["AME"]?.takeIf { !it.equals("AME", ignoreCase = false) }
        if (ameCustom == null) {
            out = AME_ACRO_POSS_REGEX.replace(out, "A M E's")
            out = AME_ACRO_REGEX.replace(out, "A M E")
        }
        out = LETTER_TWO_DIGIT_REGEX.replace(out) { m ->
            val letter = m.groupValues[1]
            val num = m.groupValues[2].toIntOrNull()
            if (num != null) "$letter ${twoDigitWords(num)}" else m.value
        }
        return out
    }
}

/**
 * Curated Operation RESONANCE candidate catalog synthesized strictly on device from OmniVoice VoiceDesign.
 */
object ResonanceIdentityCatalog {

    const val ANGELIC_IDENTITY_ID = "res_07_soft_angelic"
    const val SWEET_SPARK_PREVIOUS_ID = "res_01_sweet_spark"
    const val PROVISIONAL_DEFAULT_ID = ANGELIC_IDENTITY_ID
    const val ANCHOR_TEXT = "Hey Zarro! I am Ame, and everything is ready whenever you want to begin."
    const val COMPACT_ANCHOR_TEXT = "Hey Zarro, ready when you are."

    const val ANGELIC_REFERENCE_WAV = "res_07_soft_angelic_01_anchor.wav"
    const val ANGELIC_REFERENCE_SHA256 = "0cfd813988f1d563c69fb50e2fff3460d95ed9a5779b83708be70dcc4abbbac5"

    val CANDIDATES: List<VoiceIdentityProfile> = listOf(
        VoiceIdentityProfile(
            identityId = ANGELIC_IDENTITY_ID,
            displayName = "ANGELIC",
            shortLabel = "ANGELIC",
            subtitle = "Ameila signature · Soft, warm British angelic grace",
            instructHint = "female, young adult, moderate pitch, british accent",
            generationSeed = 718L,
            approvalStatus = IdentityApprovalStatus.APPROVED,
            referenceWavName = ANGELIC_REFERENCE_WAV,
            referenceSha256 = ANGELIC_REFERENCE_SHA256,
            defaultPace = 1.0f,
            provenanceNote = "Runtime: omnivoice.cpp (MIT) + k2-fsa/OmniVoice (Apache-2.0); Weights: k2-fsa/OmniVoice (CC-BY-NC); Golden Ref: Soft-Angelic-gratitude.wav (H_res_07_soft_angelic_s02, 16 steps FULL CFG, seed 718).",
            rvqFileName = "res_07_soft_angelic_01_anchor.rvq",
            compactRvqFileName = "res_07_soft_angelic_compact.rvq"
        ),
        VoiceIdentityProfile(
            identityId = SWEET_SPARK_PREVIOUS_ID,
            displayName = "Sweet Spark (Previous)",
            shortLabel = "Sweet Spark",
            subtitle = "Previous provisional identity · Bright youthful spark (recoverable)",
            instructHint = "female, young adult, high pitch",
            generationSeed = 101L,
            approvalStatus = IdentityApprovalStatus.PROVISIONAL,
            rvqFileName = "res_01_sweet_spark_01_anchor.rvq",
            compactRvqFileName = "res_01_sweet_spark_compact.rvq"
        ),
        VoiceIdentityProfile(
            identityId = "res_02_velvet_cute",
            displayName = "Velvet Cute",
            shortLabel = "Velvet Cute",
            subtitle = "Moderate pitch · Soft velvet warmth, mature calm clarity",
            instructHint = "female, young adult, moderate pitch",
            generationSeed = 204L,
            approvalStatus = IdentityApprovalStatus.PROVISIONAL,
            rvqFileName = "res_02_velvet_cute_01_anchor.rvq",
            compactRvqFileName = "res_02_velvet_cute_compact.rvq"
        ),
        VoiceIdentityProfile(
            identityId = "res_03_playful_chime",
            displayName = "Playful Chime",
            shortLabel = "Playful Chime",
            subtitle = "Very high pitch · Lively, teasing, animated conversational bounce",
            instructHint = "female, young adult, very high pitch",
            generationSeed = 317L,
            approvalStatus = IdentityApprovalStatus.PROVISIONAL,
            rvqFileName = "res_03_playful_chime_01_anchor.rvq",
            compactRvqFileName = "res_03_playful_chime_compact.rvq"
        ),
        VoiceIdentityProfile(
            identityId = "res_04_close_comfort",
            displayName = "Close Comfort",
            shortLabel = "Close Comfort",
            subtitle = "High pitch whisper · Close, gentle late-night reassurance",
            instructHint = "female, young adult, high pitch, whisper",
            generationSeed = 409L,
            approvalStatus = IdentityApprovalStatus.PROVISIONAL,
            rvqFileName = "res_04_close_comfort_01_anchor.rvq",
            compactRvqFileName = "res_04_close_comfort_compact.rvq"
        ),
        VoiceIdentityProfile(
            identityId = "res_05_silky_charm",
            displayName = "Silky Charm",
            shortLabel = "Silky Charm",
            subtitle = "High pitch · Expressive anime-inspired charm without exaggeration",
            instructHint = "female, young adult, high pitch, japanese accent",
            generationSeed = 523L,
            approvalStatus = IdentityApprovalStatus.PROVISIONAL,
            rvqFileName = "res_05_silky_charm_01_anchor.rvq",
            compactRvqFileName = "res_05_silky_charm_compact.rvq"
        ),
        VoiceIdentityProfile(
            identityId = "res_06_crisp_sunny",
            displayName = "Crisp Sunny",
            shortLabel = "Crisp Sunny",
            subtitle = "High pitch · Clear North American diction and upbeat energy",
            instructHint = "female, young adult, high pitch, canadian accent",
            generationSeed = 612L,
            approvalStatus = IdentityApprovalStatus.PROVISIONAL,
            rvqFileName = "res_06_crisp_sunny_01_anchor.rvq",
            compactRvqFileName = "res_06_crisp_sunny_compact.rvq"
        ),
        // Recoverable Sweet Spark remains selectable; ANGELIC is promoted as primary approved signature identity above.
        VoiceIdentityProfile(
            identityId = "res_08_warm_calm",
            displayName = "Warm Calm",
            shortLabel = "Warm Calm",
            subtitle = "Moderate pitch · Balanced, steady everyday focus companion",
            instructHint = "female, young adult, moderate pitch",
            generationSeed = 844L,
            approvalStatus = IdentityApprovalStatus.PROVISIONAL,
            rvqFileName = "res_08_warm_calm_01_anchor.rvq",
            compactRvqFileName = "res_08_warm_calm_compact.rvq"
        )
    )

    fun findById(id: String?): VoiceIdentityProfile {
        val clean = id?.trim().orEmpty()
        return CANDIDATES.firstOrNull { it.identityId == clean }
            ?: CANDIDATES.first()
    }
}

/**
 * Manages persisted speaker identity profiles, `.rvq` cache invalidation, approval tracking,
 * and portable JSON backup/restore under `files/voice_models/identities/`.
 */
class VoiceIdentityManager(
    private val identitiesDir: File
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val lock = Any()
    private val storeFile: File get() = File(identitiesDir, STORE_FILE_NAME)

    fun loadSnapshot(): VoiceIdentityStoreSnapshot = synchronized(lock) {
        if (!storeFile.isFile) {
            return@synchronized VoiceIdentityStoreSnapshot()
        }
        val raw = runCatching { storeFile.readText() }.getOrNull().orEmpty()
        if (raw.isBlank()) return@synchronized VoiceIdentityStoreSnapshot()
        val parsed = runCatching { json.decodeFromString<VoiceIdentityStoreSnapshot>(raw) }.getOrNull()
            ?: return@synchronized VoiceIdentityStoreSnapshot()
        val mergedProfiles = mergeWithCatalog(parsed.profiles)
        val shouldMigrateAngelic = !parsed.angelicIdentityMigrated && (
            parsed.activeIdentityId == ResonanceIdentityCatalog.SWEET_SPARK_PREVIOUS_ID ||
                parsed.activeIdentityId.isBlank() ||
                parsed.approvedIdentityId == null
            )
        val resolvedActive = when {
            shouldMigrateAngelic -> ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID
            else -> mergedProfiles.firstOrNull { it.identityId == parsed.activeIdentityId }?.identityId
                ?: ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID
        }
        val resolvedApproved = when {
            shouldMigrateAngelic -> ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID
            else -> parsed.approvedIdentityId
        }
        val upgraded = parsed.copy(
            activeIdentityId = resolvedActive,
            approvedIdentityId = resolvedApproved,
            angelicIdentityMigrated = true,
            profiles = mergedProfiles
        )
        if (!parsed.angelicIdentityMigrated) {
            persistSnapshotLocked(upgraded)
        }
        upgraded
    }

    fun getActiveProfile(preferredId: String? = null): VoiceIdentityProfile {
        val snapshot = loadSnapshot()
        val targetId = preferredId?.takeIf { it.isNotBlank() } ?: snapshot.activeIdentityId
        return snapshot.profiles.firstOrNull { it.identityId == targetId }
            ?: snapshot.profiles.firstOrNull()
            ?: ResonanceIdentityCatalog.findById(targetId)
    }

    fun listProfiles(): List<VoiceIdentityProfile> = loadSnapshot().profiles

    fun approveIdentity(
        identityId: String,
        paceOverride: Float? = null
    ): VoiceIdentityProfile = synchronized(lock) {
        val current = loadSnapshot()
        val updated = current.profiles.map { profile ->
            when {
                profile.identityId == identityId -> profile.copy(
                    approvalStatus = IdentityApprovalStatus.APPROVED,
                    displayName = profile.displayName.removeSuffix(" (Provisional)"),
                    defaultPace = (paceOverride ?: profile.defaultPace).coerceIn(0.75f, 1.30f)
                )
                profile.approvalStatus == IdentityApprovalStatus.APPROVED -> profile.copy(
                    approvalStatus = IdentityApprovalStatus.PROVISIONAL
                )
                else -> profile
            }
        }
        val chosen = updated.firstOrNull { it.identityId == identityId }
            ?: ResonanceIdentityCatalog.findById(identityId)
        persistSnapshotLocked(
            current.copy(
                activeIdentityId = chosen.identityId,
                approvedIdentityId = chosen.identityId,
                angelicIdentityMigrated = true,
                profiles = updated
            )
        )
        chosen
    }

    fun selectActiveIdentity(identityId: String): VoiceIdentityProfile = synchronized(lock) {
        val current = loadSnapshot()
        val chosen = current.profiles.firstOrNull { it.identityId == identityId }
            ?: ResonanceIdentityCatalog.findById(identityId)
        persistSnapshotLocked(
            current.copy(
                activeIdentityId = chosen.identityId,
                angelicIdentityMigrated = true
            )
        )
        chosen
    }

    /**
     * Resolves a validated `.rvq` speaker reference for [profile]. Returns `null` if missing or if its
     * sidecar metadata revision mismatches the current model/codec/reference hash (automatic cache invalidation).
     */
    fun loadValidatedReference(
        profile: VoiceIdentityProfile,
        preferCompact: Boolean
    ): CachedVoiceReference? {
        if (preferCompact && profile.compactRvqFileName.isNotBlank()) {
            loadSingleRvq(
                profile = profile,
                fileName = profile.compactRvqFileName,
                refText = profile.compactReferenceText,
                isCompact = true
            )?.let { return it }
        }
        return loadSingleRvq(
            profile = profile,
            fileName = profile.rvqFileName,
            refText = profile.referenceText,
            isCompact = false
        )
    }

    fun saveValidatedReference(
        profile: VoiceIdentityProfile,
        tokens: IntArray,
        refT: Int,
        numCodebooks: Int,
        isCompact: Boolean
    ): Boolean = synchronized(lock) {
        val fileName = if (isCompact && profile.compactRvqFileName.isNotBlank()) {
            profile.compactRvqFileName
        } else {
            profile.rvqFileName
        }
        if (fileName.isBlank()) return@synchronized false
        val rvqFile = File(identitiesDir, fileName)
        if (!RvqCodecUtils.writeRvqFileAtomic(rvqFile, numCodebooks, refT, tokens)) {
            return@synchronized false
        }
        val sidecar = RvqCacheSidecar(
            identityId = profile.identityId,
            revisionTag = profile.cacheRevisionTag(),
            refText = if (isCompact) profile.compactReferenceText else profile.referenceText,
            numCodebooks = numCodebooks,
            refT = refT,
            rvqSha256 = sha256Hex(rvqFile),
            isCompact = isCompact
        )
        runCatching {
            File(identitiesDir, "$fileName.meta.json").writeText(json.encodeToString(sidecar))
            true
        }.getOrDefault(false)
    }

    fun invalidateCachesForIdentity(identityId: String) = synchronized(lock) {
        val profile = getActiveProfile(identityId)
        listOfNotNull(
            profile.rvqFileName.takeIf { it.isNotBlank() },
            profile.compactRvqFileName.takeIf { it.isNotBlank() }
        ).forEach { name ->
            File(identitiesDir, name).delete()
            File(identitiesDir, "$name.meta.json").delete()
        }
    }

    fun exportSnapshotJson(): String = json.encodeToString(loadSnapshot())

    fun importSnapshotJson(rawJson: String): Result<VoiceIdentityStoreSnapshot> = synchronized(lock) {
        runCatching {
            val parsed = json.decodeFromString<VoiceIdentityStoreSnapshot>(rawJson)
            val merged = parsed.copy(profiles = mergeWithCatalog(parsed.profiles))
            persistSnapshotLocked(merged)
            merged
        }
    }

    private fun loadSingleRvq(
        profile: VoiceIdentityProfile,
        fileName: String,
        refText: String,
        isCompact: Boolean
    ): CachedVoiceReference? {
        if (fileName.isBlank()) return null
        val rvqFile = File(identitiesDir, fileName)
        if (!rvqFile.isFile || rvqFile.length() <= 0L) return null

        val metaFile = File(identitiesDir, "$fileName.meta.json")
        if (metaFile.isFile) {
            val meta = runCatching { json.decodeFromString<RvqCacheSidecar>(metaFile.readText()) }.getOrNull()
                ?: return null
            if (meta.identityId != profile.identityId || meta.revisionTag != profile.cacheRevisionTag()) {
                // Model/codec/reference revision changed -> invalidate stale `.rvq` cache safely.
                rvqFile.delete()
                metaFile.delete()
                return null
            }
            val actualHash = sha256Hex(rvqFile)
            if (actualHash != meta.rvqSha256) {
                rvqFile.delete()
                metaFile.delete()
                return null
            }
        }

        val unpacked = RvqCodecUtils.readRvqFile(rvqFile, RvqCodecUtils.DEFAULT_NUM_CODEBOOKS) ?: return null
        val (refT, tokens) = unpacked
        return CachedVoiceReference(
            identityId = profile.identityId,
            tokens = tokens,
            refT = refT,
            numCodebooks = RvqCodecUtils.DEFAULT_NUM_CODEBOOKS,
            refText = refText,
            isCompact = isCompact,
            revisionTag = profile.cacheRevisionTag()
        )
    }

    private fun persistSnapshotLocked(snapshot: VoiceIdentityStoreSnapshot) {
        runCatching {
            identitiesDir.mkdirs()
            val tmp = File(identitiesDir, "$STORE_FILE_NAME.tmp")
            tmp.writeText(json.encodeToString(snapshot))
            if (storeFile.exists()) storeFile.delete()
            if (!tmp.renameTo(storeFile)) {
                tmp.copyTo(storeFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun mergeWithCatalog(saved: List<VoiceIdentityProfile>): List<VoiceIdentityProfile> {
        val byId = saved.associateBy { it.identityId }
        val baseMerged = ResonanceIdentityCatalog.CANDIDATES.map { canonical ->
            val stored = byId[canonical.identityId]
            if (stored == null) {
                canonical
            } else {
                val upgradedDisplayName = when (canonical.identityId) {
                    ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID ->
                        if (stored.displayName == "Soft Angelic") canonical.displayName else stored.displayName
                    ResonanceIdentityCatalog.SWEET_SPARK_PREVIOUS_ID ->
                        if (stored.displayName == "Sweet Spark (Provisional)") canonical.displayName else stored.displayName
                    else -> stored.displayName
                }
                val upgradedStatus = if (
                    canonical.identityId == ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID &&
                    stored.approvalStatus == IdentityApprovalStatus.PROVISIONAL &&
                    stored.displayName == "Soft Angelic"
                ) {
                    IdentityApprovalStatus.APPROVED
                } else {
                    stored.approvalStatus
                }
                stored.copy(
                    displayName = upgradedDisplayName,
                    shortLabel = if (canonical.identityId == ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID) canonical.shortLabel else stored.shortLabel,
                    subtitle = if (canonical.identityId == ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID || canonical.identityId == ResonanceIdentityCatalog.SWEET_SPARK_PREVIOUS_ID) canonical.subtitle else stored.subtitle,
                    approvalStatus = upgradedStatus,
                    referenceWavName = canonical.referenceWavName.ifBlank { stored.referenceWavName },
                    referenceSha256 = canonical.referenceSha256.ifBlank { stored.referenceSha256 },
                    defaultPace = if (canonical.identityId == ResonanceIdentityCatalog.ANGELIC_IDENTITY_ID && stored.displayName == "Soft Angelic") canonical.defaultPace else stored.defaultPace,
                    modelRevision = canonical.modelRevision,
                    codecRevision = canonical.codecRevision,
                    provenanceNote = canonical.provenanceNote
                )
            }
        }
        val extraCustom = saved.filter { item ->
            ResonanceIdentityCatalog.CANDIDATES.none { it.identityId == item.identityId }
        }
        return baseMerged + extraCustom
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val STORE_FILE_NAME = "voice_identities.json"
    }
}
