package com.opendroid.ai.core.voice

import com.opendroid.ai.core.personality.AmePersonalityMode
import com.opendroid.ai.core.personality.PersonalityProfileConfig
import com.opendroid.ai.core.personality.TentativeEmotion

/**
 * Validated, bounded unit of scheduled playback in Project ALIVE.
 */
sealed interface AudioComposerEvent {
    data class Speech(
        val text: String,
        val speedMultiplier: Float = 1.0f,
        val spokenFallback: String = text
    ) : AudioComposerEvent

    data class Expression(
        val eventType: ExpressionEventType,
        val triggerText: String,
        val targetIntensity: Float = 0.6f,
        val spokenFallback: String = triggerText,
        val explicitAssetId: String? = null
    ) : AudioComposerEvent

    data class NaturalPause(val durationMs: Int) : AudioComposerEvent
}

data class EmotionalCompositionPlan(
    val displayedText: String,
    val events: List<AudioComposerEvent>,
    val mode: WhiteExpressionMode,
    val emotion: TentativeEmotion,
    val personalityMode: AmePersonalityMode,
    val fallbackSpokenText: String,
    val selectedAssetIds: List<String> = emptyList()
)

/**
 * Coordinates inline precomputed expressive vocalizations ([ExpressionAssetLibrary]) and
 * live GPU Kokoro White clause synthesis on ONE continuous 24 kHz AudioTrack stream (`FLOW`).
 */
object EmotionalAudioComposer {

    const val MAX_EXPRESSIONS_PER_TURN = 2
    const val MIN_PAUSE_MS = 40
    const val MAX_PAUSE_MS = 280
    const val MAX_CUMULATIVE_EXPRESSION_MS = 3_200

    private data class CueMatch(
        val eventType: ExpressionEventType,
        val fallbackSpoken: String,
        val defaultIntensity: Float
    )

    private val LEADING_CUE_PATTERNS: List<Pair<Regex, CueMatch>> = listOf(
        Regex("""^(\[(?:laughs?|laughing)]|\b(?:ha){2,}h?\b[!.,\s]*)""", RegexOption.IGNORE_CASE) to
            CueMatch(ExpressionEventType.LAUGH, "Ha ha!", 0.72f),
        Regex("""^(\[giggles?]|\bhe+he+h?\b[!.,\s]*)""", RegexOption.IGNORE_CASE) to
            CueMatch(ExpressionEventType.GIGGLE, "Hehe,", 0.55f),
        Regex("""^(\[chuckles?])""", RegexOption.IGNORE_CASE) to
            CueMatch(ExpressionEventType.CHUCKLE, "Hehe,", 0.52f),
        Regex("""^(\[aww]|\ba+w{2,}\b[!.,\s]*)""", RegexOption.IGNORE_CASE) to
            CueMatch(ExpressionEventType.AWW, "Aww,", 0.55f),
        Regex("""^(\[gasps?]|\bhuh\?\s*|\bwhoa+\b[!.,\s]*)""", RegexOption.IGNORE_CASE) to
            CueMatch(ExpressionEventType.GASP, "Oh,", 0.65f),
        Regex("""^(\[sighs?])""", RegexOption.IGNORE_CASE) to
            CueMatch(ExpressionEventType.SIGH, "", 0.52f),
        Regex("""^(\[groans?]|\bu+g+h{2,}\b[!.,\s]*)""", RegexOption.IGNORE_CASE) to
            CueMatch(ExpressionEventType.GROAN, "Ugh,", 0.52f),
        Regex("""^(\[hmm]|\bh+m{2,}\b[!.,\s]*)""", RegexOption.IGNORE_CASE) to
            CueMatch(ExpressionEventType.HUM, "Mm,", 0.52f)
    )

    private val MULTI_CLAUSE_CUE_SPLIT = Regex("""(?<=[\.\!\?])\s+""")

    fun composePlan(
        rawResponseText: String,
        emotion: TentativeEmotion = TentativeEmotion.NEUTRAL,
        personalityMode: AmePersonalityMode = AmePersonalityMode.EVERYDAY,
        profileConfig: PersonalityProfileConfig = PersonalityProfileConfig(),
        mode: WhiteExpressionMode = if (profileConfig.hybridExpressionsEnabled) {
            WhiteExpressionMode.WHITE_ALIVE_HYBRID
        } else {
            WhiteExpressionMode.ENHANCED_PROSODY
        },
        capabilityProfile: VoiceBackendCapabilityProfile = VoiceCapabilityRegistry.WHITE_ALIVE_HYBRID
    ): EmotionalCompositionPlan {
        val effExpressiveness = (profileConfig.expressionIntensity * profileConfig.vocalExpressiveness)
            .coerceIn(0f, 1f)
        val perfPlan = EmotionalPerformancePlanner.plan(
            rawText = rawResponseText,
            emotion = emotion,
            personalityMode = personalityMode,
            expressivenessIntensity = effExpressiveness,
            capabilityProfile = capabilityProfile,
            expressionMode = mode
        )

        if (rawResponseText.isBlank()) {
            return EmotionalCompositionPlan(
                displayedText = rawResponseText,
                events = emptyList(),
                mode = mode,
                emotion = emotion,
                personalityMode = personalityMode,
                fallbackSpokenText = ""
            )
        }

        if (capabilityProfile.architecture == TtsModelArchitecture.OMNIVOICE_GGUF) {
            val omniRendered = ExpressiveSpeechRenderer.render(
                rawResponseText = rawResponseText,
                emotion = emotion,
                personalityMode = personalityMode,
                expressivenessIntensity = effExpressiveness,
                forKokoroBackend = false,
                expressionMode = mode,
                forOmniVoiceBackend = true
            )
            val omniEvents = mutableListOf<AudioComposerEvent>()
            val clauses = SherpaKokoroTtsEngine.splitIntoSpokenSentences(omniRendered.normalizedSpokenText)
                .ifEmpty { listOf(omniRendered.normalizedSpokenText).filter { it.isNotBlank() } }
            clauses.forEachIndexed { idx, clause ->
                appendCadencedClause(
                    events = omniEvents,
                    spokenText = clause,
                    emotion = emotion,
                    personalityMode = personalityMode,
                    clauseIndex = idx,
                    totalClauses = clauses.size,
                    profileConfig = profileConfig
                )
            }
            return EmotionalCompositionPlan(
                displayedText = omniRendered.displayedText,
                events = omniEvents,
                mode = mode,
                emotion = emotion,
                personalityMode = personalityMode,
                fallbackSpokenText = omniRendered.normalizedSpokenText
            )
        }

        if (mode != WhiteExpressionMode.WHITE_ALIVE_HYBRID ||
            !profileConfig.hybridExpressionsEnabled ||
            profileConfig.vocalExpressiveness < 0.15f
        ) {
            val speechEvents = mutableListOf<AudioComposerEvent>()
            perfPlan.segments.forEachIndexed { idx, seg ->
                if (mode != WhiteExpressionMode.ORIGINAL_WHITE && profileConfig.cadenceEnabled) {
                    appendCadencedClause(
                        events = speechEvents,
                        spokenText = seg.clauseText,
                        emotion = emotion,
                        personalityMode = personalityMode,
                        clauseIndex = idx,
                        totalClauses = perfPlan.segments.size,
                        profileConfig = profileConfig
                    )
                } else {
                    val steadyRate = if (mode == WhiteExpressionMode.ORIGINAL_WHITE) 1.0f else seg.speakingRateMultiplier
                    speechEvents += AudioComposerEvent.Speech(seg.clauseText, steadyRate)
                    if (profileConfig.naturalPausesEnabled &&
                        mode != WhiteExpressionMode.ORIGINAL_WHITE &&
                        idx < perfPlan.segments.lastIndex &&
                        seg.pauseAfterMs >= MIN_PAUSE_MS
                    ) {
                        speechEvents += AudioComposerEvent.NaturalPause(seg.pauseAfterMs.coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS))
                    }
                }
            }
            return EmotionalCompositionPlan(
                displayedText = perfPlan.displayedText,
                events = speechEvents,
                mode = mode,
                emotion = emotion,
                personalityMode = personalityMode,
                fallbackSpokenText = perfPlan.spokenText
            )
        }

        val events = mutableListOf<AudioComposerEvent>()
        var expressionCount = 0
        val chunks = perfPlan.displayedText
            .split(MULTI_CLAUSE_CUE_SPLIT)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(perfPlan.displayedText) }

        val rawChunks = rawResponseText
            .split(MULTI_CLAUSE_CUE_SPLIT)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val scanSources = if (rawChunks.size == chunks.size) rawChunks else chunks

        scanSources.forEachIndexed { idx, rawChunk ->
            var remainder = rawChunk
            if (expressionCount < MAX_EXPRESSIONS_PER_TURN) {
                for ((pattern, matchInfo) in LEADING_CUE_PATTERNS) {
                    val m = pattern.find(remainder)
                    if (m != null) {
                        val isLaughFamily = matchInfo.eventType in setOf(
                            ExpressionEventType.LAUGH,
                            ExpressionEventType.GIGGLE,
                            ExpressionEventType.CHUCKLE
                        )
                        val allowByFreq = !isLaughFamily || profileConfig.laughterFrequency >= 0.20f
                        val safeForContext = ExpressionAssetLibrary.isEventSafeForContext(
                            eventType = matchInfo.eventType,
                            emotion = emotion,
                            personalityMode = personalityMode
                        )
                        if (allowByFreq && safeForContext) {
                            events += AudioComposerEvent.Expression(
                                eventType = matchInfo.eventType,
                                triggerText = m.value.trim(),
                                targetIntensity = (matchInfo.defaultIntensity * (0.65f + 0.35f * effExpressiveness)).coerceIn(0.35f, 0.90f),
                                spokenFallback = matchInfo.fallbackSpoken
                            )
                            expressionCount += 1
                            remainder = remainder.removeRange(m.range).trimStart(' ', ',', '.', '!', '-')
                            if (remainder.isNotBlank() && profileConfig.naturalPausesEnabled) {
                                events += AudioComposerEvent.NaturalPause(65)
                            }
                        }
                        break
                    }
                }
            }

            if (remainder.isNotBlank()) {
                val renderedClause = ExpressiveSpeechRenderer.render(
                    rawResponseText = remainder,
                    emotion = emotion,
                    personalityMode = personalityMode,
                    expressivenessIntensity = effExpressiveness,
                    forKokoroBackend = true,
                    expressionMode = mode
                )
                appendCadencedClause(
                    events = events,
                    spokenText = renderedClause.normalizedSpokenText,
                    emotion = emotion,
                    personalityMode = personalityMode,
                    clauseIndex = idx,
                    totalClauses = scanSources.size,
                    profileConfig = profileConfig
                )
            }
        }

        return EmotionalCompositionPlan(
            displayedText = perfPlan.displayedText,
            events = events,
            mode = mode,
            emotion = emotion,
            personalityMode = personalityMode,
            fallbackSpokenText = perfPlan.spokenText
        )
    }

    private fun appendCadencedClause(
        events: MutableList<AudioComposerEvent>,
        spokenText: String,
        emotion: TentativeEmotion,
        personalityMode: AmePersonalityMode,
        clauseIndex: Int,
        totalClauses: Int,
        profileConfig: PersonalityProfileConfig
    ) {
        val cadence = CadencePacingEngine.planClauseCadence(
            clauseText = spokenText,
            emotion = emotion,
            personalityMode = personalityMode,
            clauseIndex = clauseIndex,
            totalClauses = totalClauses,
            profileConfig = profileConfig
        )
        if (cadence.prePauseMs >= MIN_PAUSE_MS && events.lastOrNull() !is AudioComposerEvent.NaturalPause) {
            events += AudioComposerEvent.NaturalPause(cadence.prePauseMs.coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS))
        }
        if (cadence.shapedClauseText.isNotBlank()) {
            events += AudioComposerEvent.Speech(
                text = cadence.shapedClauseText,
                speedMultiplier = cadence.targetVocalRate,
                spokenFallback = cadence.shapedClauseText
            )
            if (profileConfig.naturalPausesEnabled && clauseIndex < totalClauses - 1 && cadence.postPauseMs >= MIN_PAUSE_MS) {
                events += AudioComposerEvent.NaturalPause(cadence.postPauseMs.coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS))
            }
        }
    }

    /**
     * Feeds [plan] sequentially into an open [KokoroStreamSession] (`FLOW` single AudioTrack).
     * Never throws or stalls if any asset is missing; gracefully substitutes Kokoro spoken text.
     */
    fun streamPlanIntoSession(
        plan: EmotionalCompositionPlan,
        session: KokoroStreamSession,
        assetLibrary: ExpressionAssetLibrary?,
        isCancelled: () -> Boolean = { false }
    ): List<String> {
        val playedAssetIds = mutableListOf<String>()
        var cumulativeAssetMs = 0

        for (event in plan.events) {
            if (isCancelled()) break
            when (event) {
                is AudioComposerEvent.Expression -> {
                    val clip = if (assetLibrary != null && cumulativeAssetMs < MAX_CUMULATIVE_EXPRESSION_MS) {
                        assetLibrary.selectAndLoadClip(
                            eventType = event.eventType,
                            emotion = plan.emotion,
                            personalityMode = plan.personalityMode,
                            targetIntensity = event.targetIntensity,
                            explicitAssetId = event.explicitAssetId
                        )
                    } else {
                        null
                    }
                    if (clip != null && (cumulativeAssetMs + clip.metadata.durationMs) <= MAX_CUMULATIVE_EXPRESSION_MS) {
                        session.enqueuePrecomputedPcm(clip.samples, clip.sampleRateHz)
                        cumulativeAssetMs += clip.metadata.durationMs
                        playedAssetIds += clip.metadata.assetId
                    } else if (event.spokenFallback.isNotBlank()) {
                        session.enqueueClause(SpokenTextPreparer.applyKokoroCustomPronunciations(event.spokenFallback))
                    }
                }
                is AudioComposerEvent.NaturalPause -> {
                    session.enqueueSilenceMs(event.durationMs.coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS))
                }
                is AudioComposerEvent.Speech -> {
                    if (event.text.isNotBlank()) {
                        session.enqueueClause(event.text, event.speedMultiplier)
                    }
                }
            }
        }
        return playedAssetIds
    }
}
