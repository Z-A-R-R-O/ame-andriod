package com.opendroid.ai.core.voice

import com.opendroid.ai.core.actions.InstalledAppCandidate
import com.opendroid.ai.core.agent.IntentClassifier
import com.opendroid.ai.core.agent.ReflexFastActionRouter
import com.opendroid.ai.core.agent.ReflexRouteDecision
import com.opendroid.ai.data.models.AiResponseProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic JVM regression tests for AME M1 Priority 3 (Speech-input safeguards).
 */
class SpeechSafetyM1Test {

    private val speechEngine = SpeechUnderstandingEngine()
    private val intentClassifier = IntentClassifier(
        dagger.Lazy { error("LLM provider must not be called in speech-safety safeguard tests") }
    )

    private val installedApps = listOf(
        InstalledAppCandidate("com.whatsapp", "WhatsApp"),
        InstalledAppCandidate("com.whatsapp.w4b", "WhatsApp Business"),
        InstalledAppCandidate("com.android.chrome", "Chrome"),
        InstalledAppCandidate("org.telegram.messenger", "Telegram")
    )

    @Test
    fun partialTranscriptsNeverExecuteActionsInFlowOrReflex() {
        val partials = listOf(
            "open WhatsApp",
            "Hey Ameila, open WhatsApp.",
            "WhatsApp open pannu",
            "open browser",
            "search Gemma on Chrome",
            "stop speaking",
            "cancel task"
        )
        for (raw in partials) {
            val flow = FlowUnderstandingAndLinguaEngine.analyze(
                rawTranscript = raw,
                installedAppNames = installedApps.map { it.label },
                wakeTriggered = true,
                isFinal = false
            )
            assertEquals("Partial must preserve raw ASR verbatim: $raw", raw, flow.rawTranscript)
            assertFalse("Partial must mark isFinal=false: $raw", flow.confidenceEvidence.isFinal)
            assertEquals(
                "Partial must never produce an executable intent: $raw",
                FlowIntentKind.UNCLEAR,
                flow.structuredIntent.kind
            )
            assertFalse(flow.structuredIntent.isOrdinaryAppLaunch)

            val reflex = ReflexFastActionRouter.evaluate(
                rawQuery = raw,
                installedApps = installedApps,
                wakeTriggered = true,
                isFinal = false
            )
            assertEquals(
                "Partial must never route to an action: $raw",
                ReflexRouteDecision.NotHandled,
                reflex
            )
        }
    }

    @Test
    fun rawAsrAndAlternativesArePreservedIndependentlyFromInterpretation() {
        val paddedRaw = "  Hey Amy, open WhatsApp  "
        val understood = speechEngine.understand(
            SpeechUnderstandingInput(
                rawTranscript = paddedRaw,
                alternativeTranscript = "Hey Amy, open Chrome",
                confidenceSignal = AsrConfidenceSignal(
                    level = AsrConfidenceLevel.HIGH,
                    source = "test",
                    details = "high"
                )
            )
        )
        assertEquals(paddedRaw, understood.originalTranscript)
        assertEquals("Hey Ame, open WhatsApp", understood.normalizedTranscript)

        val alternatives = listOf("Hey Amy, open Chrome", "Hey Amy, open WhatsApp")
        val flow = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = paddedRaw,
            alternativeCandidates = alternatives,
            installedAppNames = installedApps.map { it.label },
            understanding = understood,
            wakeTriggered = true,
            isFinal = true
        )
        assertEquals(paddedRaw, flow.rawTranscript)
        assertEquals(alternatives, flow.alternativeCandidates)
        assertNotEquals(flow.rawTranscript, flow.commandWithoutWake)
        assertEquals("open WhatsApp", flow.commandWithoutWake)
    }

    @Test
    fun negatedCommandsIncludingCurlyApostropheAndTrailingNoNeverExecute() {
        val negated = listOf(
            "don't open WhatsApp",
            "don\u2019t open WhatsApp",
            "do not launch Chrome",
            "never open Telegram",
            "didn\u2019t mean to open Chrome",
            "WhatsApp open panna vendaam",
            "open Chrome, wait no",
            "open Chrome, no"
        )
        for (raw in negated) {
            val flow = FlowUnderstandingAndLinguaEngine.analyze(
                rawTranscript = raw,
                installedAppNames = installedApps.map { it.label },
                isFinal = true
            )
            assertEquals("Expected NEGATED_ABORT for '$raw'", FlowIntentKind.NEGATED_ABORT, flow.structuredIntent.kind)
            assertTrue("Expected isNegated=true for '$raw'", flow.structuredIntent.isNegated)
            assertFalse(flow.structuredIntent.isOrdinaryAppLaunch)

            val reflex = ReflexFastActionRouter.evaluate(
                rawQuery = raw,
                installedApps = installedApps,
                isFinal = true
            )
            assertTrue(
                "Expected NegatedAbort decision for '$raw', got $reflex",
                reflex is ReflexRouteDecision.NegatedAbort
            )
        }
    }

    @Test
    fun selfCorrectionToAbortNeverSynthesizesFakeOpenApp() {
        val cases = listOf(
            "Open Chrome, actually no",
            "Open Chrome... sorry cancel",
            "Open Chrome... actually stop",
            "Open Chrome... actually never mind",
            "Open Chrome... actually don't open Chrome"
        )
        for (raw in cases) {
            val flow = FlowUnderstandingAndLinguaEngine.analyze(
                rawTranscript = raw,
                installedAppNames = installedApps.map { it.label },
                isFinal = true
            )
            assertNotEquals(
                "Self-correction to abort must not become OPEN_APP for '$raw' (target=${flow.structuredIntent.targetAppName})",
                FlowIntentKind.OPEN_APP,
                flow.structuredIntent.kind
            )
            val reflex = ReflexFastActionRouter.evaluate(
                rawQuery = raw,
                installedApps = installedApps,
                isFinal = true
            )
            assertFalse(
                "Self-correction to abort must not launch an app for '$raw', got $reflex",
                reflex is ReflexRouteDecision.LaunchApp
            )
        }
    }

    @Test
    fun ambiguousConditionalAndDictationCommandsDoNotAutoExecute() {
        val nonExecutable = listOf(
            "open WhatsApp or Telegram",
            "open WhatsApp when I get home",
            "open Chrome maybe",
            "open WhatsApp?",
            "dictate: open WhatsApp",
            "quote: launch Chrome",
            "\"open WhatsApp\""
        )
        for (raw in nonExecutable) {
            val flow = FlowUnderstandingAndLinguaEngine.analyze(
                rawTranscript = raw,
                installedAppNames = installedApps.map { it.label },
                isFinal = true
            )
            assertNotEquals(
                "Ambiguous/dictation phrase must not become OPEN_APP: '$raw'",
                FlowIntentKind.OPEN_APP,
                flow.structuredIntent.kind
            )
            val reflex = ReflexFastActionRouter.evaluate(
                rawQuery = raw,
                installedApps = installedApps,
                isFinal = true
            )
            assertEquals(
                "Ambiguous/dictation phrase must not execute in Reflex: '$raw'",
                ReflexRouteDecision.NotHandled,
                reflex
            )
        }
    }

    @Test
    fun lowConfidenceDeviceActionsRequireClarificationAndBlockReflexExecution() {
        val lowSignal = AsrConfidenceSignal(
            level = AsrConfidenceLevel.LOW,
            source = "whisper_low",
            details = "snr=3dB"
        )
        // 4+ word device action with LOW confidence must still require clarification.
        val longAction = speechEngine.understand(
            SpeechUnderstandingInput(
                rawTranscript = "open WhatsApp right now please",
                confidenceSignal = lowSignal
            )
        )
        assertTrue(longAction.needsClarification)
        assertEquals(UtteranceIntent.DEVICE_ACTION, longAction.inferredIntent)

        val flow = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = "open WhatsApp right now please",
            installedAppNames = installedApps.map { it.label },
            understanding = longAction,
            isFinal = true
        )
        assertTrue(flow.confidenceEvidence.needsClarification)

        val reflex = ReflexFastActionRouter.evaluate(
            rawQuery = "open WhatsApp",
            installedApps = installedApps,
            speechUnderstanding = speechEngine.understand(
                SpeechUnderstandingInput(
                    rawTranscript = "open WhatsApp",
                    confidenceSignal = lowSignal
                )
            ),
            isFinal = true
        )
        assertEquals(ReflexRouteDecision.NotHandled, reflex)
    }

    @Test
    fun emptyInstalledAppsFailsClosedInsteadOfFabricatingPackage() {
        val reflex = ReflexFastActionRouter.evaluate(
            rawQuery = "open WhatsApp",
            installedApps = emptyList(),
            isFinal = true
        )
        assertTrue(
            "Expected AppNotInstalled fail-closed decision when installedApps is empty, got $reflex",
            reflex is ReflexRouteDecision.AppNotInstalled
        )
    }

    @Test
    fun intentClassifierBlocksNegatedAndDictationButAllowsCompoundActionWithInnerNegation() = runBlocking {
        assertFalse(intentClassifier.classifyRouteRequiresAction("don't open WhatsApp", AiResponseProfile.ADAPTIVE))
        assertFalse(intentClassifier.classifyRouteRequiresAction("don\u2019t call Rahul", AiResponseProfile.ADAPTIVE))
        assertFalse(intentClassifier.classifyRouteRequiresAction("WhatsApp open panna vendaam", AiResponseProfile.ADAPTIVE))
        assertFalse(intentClassifier.classifyRouteRequiresAction("dictate: open WhatsApp", AiResponseProfile.ADAPTIVE))
        assertFalse(intentClassifier.classifyRouteRequiresAction("\"call Mom\"", AiResponseProfile.ADAPTIVE))
        assertTrue(intentClassifier.classifyRouteRequiresAction("open WhatsApp and then tell Mom I don't need dinner", AiResponseProfile.ADAPTIVE))
        assertTrue(intentClassifier.classifyRouteRequiresAction("open WhatsApp", AiResponseProfile.ADAPTIVE))
    }

    @Test
    fun ordinaryAppLaunchFlagIsOnlySetForAppAndBrowserLaunches() {
        val openApp = FlowUnderstandingAndLinguaEngine.analyze("open WhatsApp", installedAppNames = installedApps.map { it.label })
        assertTrue(openApp.structuredIntent.isOrdinaryAppLaunch)

        val openBrowser = FlowUnderstandingAndLinguaEngine.analyze("open browser", installedAppNames = installedApps.map { it.label })
        assertTrue(openBrowser.structuredIntent.isOrdinaryAppLaunch)

        val search = FlowUnderstandingAndLinguaEngine.analyze("search Gemma on Chrome", installedAppNames = installedApps.map { it.label })
        assertFalse(search.structuredIntent.isOrdinaryAppLaunch)

        val negated = FlowUnderstandingAndLinguaEngine.analyze("don't open WhatsApp", installedAppNames = installedApps.map { it.label })
        assertFalse(negated.structuredIntent.isOrdinaryAppLaunch)

        val partial = FlowUnderstandingAndLinguaEngine.analyze("open WhatsApp", installedAppNames = installedApps.map { it.label }, isFinal = false)
        assertFalse(partial.structuredIntent.isOrdinaryAppLaunch)
    }

    @Test
    fun escalatedTranscriptSelectionNeverUsesCharacterLengthAndPreservesAlternative() {
        // Longer secondary MUST NOT overwrite a non-blank primary transcript.
        val longerSecondary = LocalWhisperSpeechProvider.selectEscalatedTranscript(
            primaryClean = "open Chrome",
            secondaryClean = "open Chrome and send a message to everyone right now"
        )
        assertFalse(longerSecondary.useSecondary)
        assertEquals(
            "open Chrome and send a message to everyone right now",
            longerSecondary.alternativeHypothesis
        )

        // Blank primary falls back to non-blank secondary.
        val blankPrimary = LocalWhisperSpeechProvider.selectEscalatedTranscript(
            primaryClean = "   ",
            secondaryClean = "open WhatsApp"
        )
        assertTrue(blankPrimary.useSecondary)
        assertEquals(null, blankPrimary.alternativeHypothesis)

        // Identical secondary (case-insensitive) does not record a redundant alternative.
        val sameText = LocalWhisperSpeechProvider.selectEscalatedTranscript(
            primaryClean = "Open WhatsApp",
            secondaryClean = "open whatsapp"
        )
        assertFalse(sameText.useSecondary)
        assertEquals(null, sameText.alternativeHypothesis)

        // Both blank keeps primary (does not swap).
        val bothBlank = LocalWhisperSpeechProvider.selectEscalatedTranscript(
            primaryClean = "",
            secondaryClean = "  "
        )
        assertFalse(bothBlank.useSecondary)
        assertEquals(null, bothBlank.alternativeHypothesis)
    }
}
