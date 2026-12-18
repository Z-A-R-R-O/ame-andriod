# LINGUA ULTRA QUALIFICATION
## 5-Part Voice Understanding, Tamil/Tanglish Support & Mandatory English Output Lock

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Five-Part Voice Representation

Implemented in `FlowUnderstandingAndLinguaEngine.kt` (`FlowTranscriptUnderstanding`):

1. **`rawTranscript`:** Unaltered ASR surface output preserved for auditability.
2. **`alternativeCandidates`:** Preserved secondary/streaming hypotheses when present.
3. **`correctedTranscript`:** Normalized output incorporating Personal Dictionary & app-name phonetic recovery.
4. **`structuredIntent` (`FlowStructuredIntent`):** Deterministic intent classification (`OPEN_APP`, `OPEN_BROWSER`, `WEB_SEARCH`, `STOP_SPEAKING`, `CANCEL_TASK`, `NEGATED_ABORT`, `CONVERSATION`, `WAKE_ONLY`, `UNCLEAR`), target entity, negation flag, and self-correction provenance (`correctedFromClause`).
5. **`confidenceEvidence` (`FlowConfidenceEvidence`):** Confidence tier, stripped `matchedWakePhrase`, detected `languageTag` (`en`, `ta`, `ta-en`, etc.), ambiguous entity list, and English clarification prompt.

## 2. Wake Stripping, Tanglish Parsing, Negations & Self-Corrections

Verified by `ProjectFlowQualificationTest` and `FlowAsrAndWhatsAppS24Test`:
- **Wake Stripping Without ASR Corruption:** Raw ASR preserves `"Hey Ameila, open WhatsApp."`; `FlowUnderstandingAndLinguaEngine.stripWakePrefix(...)` removes only the leading wake phrase (`"Hey Ameila"`), passing `"open WhatsApp."` cleanly to intent routing. Bare wake-only utterances (`"Hey Ameila"`) classify as `FlowIntentKind.WAKE_ONLY` and respond calmly in English (`"I'm listening, Zarro."`).
- **Tanglish / Romanized Tamil Understanding:**
  - `"WhatsApp open pannu"` -> `FlowIntentKind.OPEN_APP` (`targetAppName = "WhatsApp"`, `languageTag = "ta-en"`).
  - `"Chrome la Gemma pathi search pannu"` -> `FlowIntentKind.WEB_SEARCH` (`queryText = "Gemma"`).
- **Negation Safety Gate:** `"WhatsApp open panna vendaam"` and `"Don't open WhatsApp"` classify as `NEGATED_ABORT` (`isNegated = true`) and never execute `OPEN_APP`.
- **Self-Correction Resolution:** `"Open Chrome... illa, WhatsApp open pannu"` and `"Open Chrome... actually WhatsApp"` resolve to the final corrected target `"WhatsApp"` (`correctedFromClause` recorded).
- **Android ICU Regex Fix:** Initial S24 ART run caught `PatternSyntaxException` on a variable-length lookbehind (`(?<=\b(?:open|launch|start)\s+)`). Replaced with ICU-safe capturing groups and re-verified on `SM-S921B`.

## 3. Mandatory English Output Lock (`EnglishOutputPolicy`)

Implemented in `EnglishOutputPolicy.kt`, `AmeIdentityCore.kt`, `ValidatedResponseEnvelope.kt`, `AgentLoop.kt`, and `AoraExperienceController.kt`:
- Appends `LANGUAGE OUTPUT LOCK (MANDATORY)` directive inside `AmeIdentityCore.buildIdentityHeader(...)` so LLM providers understand Tamil/Tanglish input cleanly while replying in English.
- Guards non-quoted assistant replies through `EnglishOutputPolicy.enforceAssistantText(...)` in `ValidatedResponseEnvelope.buildFrom`, `AgentLoop.speakAndSaveMessage`, `FlowUnderstandingAndLinguaEngine`, and `AoraExperienceController`.
- Adds **`Tanglish (ta-en)`** alongside `Auto`, `English`, `Tamil`, `Hindi`, and `Tagalog` in Settings -> Voice & Wake Detection.
