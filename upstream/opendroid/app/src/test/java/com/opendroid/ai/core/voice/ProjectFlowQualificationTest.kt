package com.opendroid.ai.core.voice

import com.opendroid.ai.core.actions.AppResolutionOutcome
import com.opendroid.ai.core.actions.InstalledAppCandidate
import com.opendroid.ai.core.actions.InstalledAppResolver
import com.opendroid.ai.core.agent.AutoApprovalPolicy
import com.opendroid.ai.core.agent.ReflexFastActionRouter
import com.opendroid.ai.core.agent.ReflexRouteDecision
import com.opendroid.ai.core.personality.AmeIdentityCore
import com.opendroid.ai.core.personality.EnglishOutputPolicy
import com.opendroid.ai.core.personality.ValidatedResponseEnvelope
import com.opendroid.ai.data.models.AutoMode
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.effectiveGrantedActions
import com.opendroid.ai.data.models.isScopedLaunchRemembered
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectFlowQualificationTest {

    private val s24InstalledApps = listOf(
        InstalledAppCandidate("com.whatsapp.w4b", "WhatsApp Business"),
        InstalledAppCandidate("com.whatsapp", "WhatsApp"),
        InstalledAppCandidate("com.android.chrome", "Chrome"),
        InstalledAppCandidate("com.samsung.android.app.notes", "Samsung Notes"),
        InstalledAppCandidate("com.google.android.keep", "Keep Notes")
    )

    @Test
    fun continuousWakeCommandStripsOnlyWakePhraseAndPreservesCommand() {
        val result = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = "Hey Ameila, open WhatsApp.",
            installedAppNames = s24InstalledApps.map { it.label },
            wakeTriggered = true
        )
        assertEquals("Hey Ameila, open WhatsApp.", result.rawTranscript)
        assertEquals("open WhatsApp.", result.commandWithoutWake)
        assertEquals("Hey Ameila", result.confidenceEvidence.matchedWakePhrase)
        assertEquals(FlowIntentKind.OPEN_APP, result.structuredIntent.kind)
        assertEquals("WhatsApp", result.structuredIntent.targetAppName)

        // Enforce identity prompt with language output lock when writing Ameila identity
        val identityHeader = AmeIdentityCore.buildIdentityHeader(compact = true)
        assertTrue(identityHeader.contains("LANGUAGE OUTPUT LOCK", ignoreCase = true))
    }

    @Test
    fun wakeOnlyUtteranceReportsWakeOnlyWithoutFakeCommand() {
        val result = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = "Hey Ameila",
            installedAppNames = s24InstalledApps.map { it.label },
            wakeTriggered = true
        )
        assertEquals("", result.commandWithoutWake)
        assertEquals(FlowIntentKind.WAKE_ONLY, result.structuredIntent.kind)
    }

    @Test
    fun tanglishTamilEnglishAndSelfCorrectionIntentParsing() {
        val openTanglish = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = "WhatsApp open pannu",
            installedAppNames = s24InstalledApps.map { it.label }
        )
        assertEquals(FlowIntentKind.OPEN_APP, openTanglish.structuredIntent.kind)
        assertEquals("WhatsApp", openTanglish.structuredIntent.targetAppName)
        assertEquals("ta-en", openTanglish.confidenceEvidence.languageTag)

        val chromeSearch = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = "Chrome la Gemma pathi search pannu",
            installedAppNames = s24InstalledApps.map { it.label }
        )
        assertEquals(FlowIntentKind.WEB_SEARCH, chromeSearch.structuredIntent.kind)
        assertEquals("Gemma", chromeSearch.structuredIntent.queryText)

        val negated = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = "WhatsApp open panna vendaam",
            installedAppNames = s24InstalledApps.map { it.label }
        )
        assertEquals(FlowIntentKind.NEGATED_ABORT, negated.structuredIntent.kind)
        assertTrue(negated.structuredIntent.isNegated)

        val selfCorrected = FlowUnderstandingAndLinguaEngine.analyze(
            rawTranscript = "Open Chrome... illa, WhatsApp open pannu",
            installedAppNames = s24InstalledApps.map { it.label }
        )
        assertEquals(FlowIntentKind.OPEN_APP, selfCorrected.structuredIntent.kind)
        assertEquals("WhatsApp", selfCorrected.structuredIntent.targetAppName)
        assertNotNull(selfCorrected.structuredIntent.correctedFromClause)
    }

    @Test
    fun exactAppResolutionPrefersWhatsAppOverWhatsAppBusinessAndFlagsAmbiguity() {
        val exactWhatsApp = InstalledAppResolver.resolve("WhatsApp", s24InstalledApps)
        assertTrue(exactWhatsApp is AppResolutionOutcome.Resolved)
        assertEquals("com.whatsapp", (exactWhatsApp as AppResolutionOutcome.Resolved).candidate.packageName)

        val bizWhatsApp = InstalledAppResolver.resolve("WhatsApp Business", s24InstalledApps)
        assertTrue(bizWhatsApp is AppResolutionOutcome.Resolved)
        assertEquals("com.whatsapp.w4b", (bizWhatsApp as AppResolutionOutcome.Resolved).candidate.packageName)

        val ambiguousNotes = InstalledAppResolver.resolve("Notes", s24InstalledApps)
        assertTrue("Expected ambiguous match for generic 'Notes'", ambiguousNotes is AppResolutionOutcome.Ambiguous)

        val routed = ReflexFastActionRouter.evaluate("Hey Ameila, open WhatsApp.", s24InstalledApps, wakeTriggered = true)
        assertTrue(routed is ReflexRouteDecision.LaunchApp)
        assertEquals("com.whatsapp", (routed as ReflexRouteDecision.LaunchApp).candidate.packageName)

        val missingApp = ReflexFastActionRouter.evaluate("Open Signal", s24InstalledApps)
        assertTrue(missingApp is ReflexRouteDecision.AppNotInstalled)
    }

    @Test
    fun englishOutputLockEnforcesEnglishAcrossPromptsAndEnvelopes() {
        val enforcedPrompt = AmeIdentityCore.enforceIdentityPrompt("You are Gemini, a helpful assistant.", activeProvider = "Gemini")
        assertTrue(enforcedPrompt.contains("LANGUAGE OUTPUT LOCK", ignoreCase = true))

        assertFalse(EnglishOutputPolicy.isCompliantEnglishResponse("வணக்கம் ஜாரோ, வாட்ஸ்அப் திறக்கிறேன்."))
        assertTrue(EnglishOutputPolicy.isCompliantEnglishResponse("WhatsApp is open, Zarro!"))

        val sanitizedEnvelope = ValidatedResponseEnvelope.buildFrom(
            rawText = "வணக்கம் சாரோ!",
            providerName = "On-device",
            modelId = "gemma-4"
        )
        assertTrue(EnglishOutputPolicy.isCompliantEnglishResponse(sanitizedEnvelope.displayText))
        assertTrue(sanitizedEnvelope.displayText.any { it in 'a'..'z' || it in 'A'..'Z' })
    }

    @Test
    fun scopedAppLaunchPermissionIsNarrowlyScopedAndPreservesAutoApprovalSafety() {
        val cfg = LLMConfig(
            rememberedLaunchActions = mapOf("OPEN_APP:com.whatsapp" to 123456L)
        )
        assertTrue(cfg.isScopedLaunchRemembered("OPEN_APP:com.whatsapp"))
        assertFalse(cfg.isScopedLaunchRemembered("OPEN_APP:com.whatsapp.w4b"))
        assertFalse(cfg.isScopedLaunchRemembered("SEND_SMS"))

        val smsPlan = Plan(
            planId = "p1",
            goal = "Send SMS",
            estimatedDuration = "1s",
            estimatedSteps = 1,
            steps = listOf(PlanStep("s1", 1, "Send SMS", "SEND_SMS", mapOf("to" to "123", "body" to "hi")))
        )
        assertFalse(
            AutoApprovalPolicy.shouldAutoApprove(
                mode = AutoMode.AUTO,
                granted = cfg.effectiveGrantedActions().keys,
                plan = smsPlan,
                userText = "Send SMS"
            )
        )
    }
}
