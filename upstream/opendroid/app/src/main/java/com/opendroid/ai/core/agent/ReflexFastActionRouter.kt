package com.opendroid.ai.core.agent

import com.opendroid.ai.core.actions.AppResolutionOutcome
import com.opendroid.ai.core.actions.InstalledAppCandidate
import com.opendroid.ai.core.actions.InstalledAppResolver
import com.opendroid.ai.core.voice.AsrConfidenceLevel
import com.opendroid.ai.core.voice.FlowIntentKind
import com.opendroid.ai.core.voice.FlowTranscriptUnderstanding
import com.opendroid.ai.core.voice.FlowUnderstandingAndLinguaEngine
import com.opendroid.ai.core.voice.SpeechUnderstandingResult

sealed interface ReflexRouteDecision {
    data object StopSpeaking : ReflexRouteDecision
    data object CancelTask : ReflexRouteDecision
    data class NegatedAbort(val messageEnglish: String) : ReflexRouteDecision
    data class LaunchApp(
        val requestedName: String,
        val candidate: InstalledAppCandidate,
        val scopedLaunchKey: String,
        val understanding: FlowTranscriptUnderstanding
    ) : ReflexRouteDecision
    data class DisambiguateApp(
        val requestedName: String,
        val candidates: List<InstalledAppCandidate>,
        val understanding: FlowTranscriptUnderstanding
    ) : ReflexRouteDecision
    data class AppNotInstalled(
        val requestedName: String,
        val understanding: FlowTranscriptUnderstanding
    ) : ReflexRouteDecision
    data class OpenBrowser(
        val scopedLaunchKey: String,
        val understanding: FlowTranscriptUnderstanding
    ) : ReflexRouteDecision
    data class WebSearch(
        val query: String,
        val scopedLaunchKey: String,
        val understanding: FlowTranscriptUnderstanding
    ) : ReflexRouteDecision
    data object WakeOnly : ReflexRouteDecision
    data object NotHandled : ReflexRouteDecision
}

/**
 * REFLEX Fast Action Router — deterministic (<5 ms) command-to-action routing for
 * everyday OS & multilingual Tanglish/Tamil/English intents before heavyweight LLM planning.
 */
object ReflexFastActionRouter {

    fun scopedLaunchKeyForApp(packageName: String): String =
        "OPEN_APP:${packageName.lowercase()}"

    fun evaluate(
        rawQuery: String,
        installedApps: List<InstalledAppCandidate>,
        speechUnderstanding: SpeechUnderstandingResult? = null,
        wakeTriggered: Boolean = false,
        isFinal: Boolean = true
    ): ReflexRouteDecision {
        // Partial transcripts must NEVER execute actions.
        if (!isFinal) {
            return ReflexRouteDecision.NotHandled
        }
        val understanding = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = rawQuery,
            installedAppNames = installedApps.map { it.label },
            understanding = speechUnderstanding,
            wakeTriggered = wakeTriggered,
            isFinal = isFinal
        )
        val intent = understanding.structuredIntent
        val blockExecutableForUncertainty = !understanding.confidenceEvidence.isFinal ||
            understanding.confidenceEvidence.needsClarification ||
            understanding.confidenceEvidence.level == AsrConfidenceLevel.LOW ||
            speechUnderstanding?.needsClarification == true
        return when (intent.kind) {
            FlowIntentKind.WAKE_ONLY -> ReflexRouteDecision.WakeOnly
            FlowIntentKind.STOP_SPEAKING -> ReflexRouteDecision.StopSpeaking
            FlowIntentKind.CANCEL_TASK -> ReflexRouteDecision.CancelTask
            FlowIntentKind.NEGATED_ABORT -> {
                val target = intent.targetAppName?.let { "opening $it" } ?: "that action"
                ReflexRouteDecision.NegatedAbort("Okay, I won't proceed with $target.")
            }
            FlowIntentKind.OPEN_BROWSER -> {
                if (blockExecutableForUncertainty) return ReflexRouteDecision.NotHandled
                ReflexRouteDecision.OpenBrowser(
                    scopedLaunchKey = "OPEN_BROWSER",
                    understanding = understanding
                )
            }
            FlowIntentKind.WEB_SEARCH -> {
                if (blockExecutableForUncertainty) return ReflexRouteDecision.NotHandled
                val q = intent.queryText?.trim().orEmpty()
                if (q.isEmpty()) {
                    ReflexRouteDecision.OpenBrowser("OPEN_BROWSER", understanding)
                } else {
                    ReflexRouteDecision.WebSearch(
                        query = q,
                        scopedLaunchKey = "WEB_SEARCH",
                        understanding = understanding
                    )
                }
            }
            FlowIntentKind.OPEN_APP -> {
                if (blockExecutableForUncertainty) return ReflexRouteDecision.NotHandled
                val requested = intent.targetAppName?.trim().orEmpty()
                if (requested.isEmpty()) return ReflexRouteDecision.NotHandled
                when (val resolved = InstalledAppResolver.resolve(requested, installedApps)) {
                    is AppResolutionOutcome.Resolved -> ReflexRouteDecision.LaunchApp(
                        requestedName = requested,
                        candidate = resolved.candidate,
                        scopedLaunchKey = scopedLaunchKeyForApp(resolved.candidate.packageName),
                        understanding = understanding
                    )
                    is AppResolutionOutcome.Ambiguous -> ReflexRouteDecision.DisambiguateApp(
                        requestedName = requested,
                        candidates = resolved.candidates,
                        understanding = understanding
                    )
                    is AppResolutionOutcome.NotFound -> {
                        // Fail closed: never fabricate a synthetic LaunchApp package when the app list is empty.
                        ReflexRouteDecision.AppNotInstalled(requested, understanding)
                    }
                }
            }
            else -> ReflexRouteDecision.NotHandled
        }
    }
}
