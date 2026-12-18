# WISPR FLOW ARCHITECTURE RESEARCH & INDEPENDENT AME ADAPTATION

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Documented Public Principles Studied

Research conducted across Wispr Flow's published architectural documentation (`wisprflow.ai/features`, `wisprflow.ai/why-flow`, `wisprflow.ai/research/supporting-languages`):

1. **Disfluency, Filler & False-Start Editing:** Stripping hesitation artifacts and resolving mid-utterance course corrections (`"... actually ..."`, `"... no, wait ..."`) before delivering final text rather than dumping raw ASR tokens directly.
2. **Contextual Styling & Screen-Aware Noun Recovery:** Using active app context, installed entity names, and domain terms to recover proper capitalization and domain spellings cleanly.
3. **Personal Dictionary + Self-Correction Learning Loop:** Remembering user-corrected spellings (`PersonalDictionaryEntry`, `LearnedSpeechCorrection`) with outcome counters (`helpedCount`, `revertedCount`) instead of repeatedly misrecognizing personal or app names.
4. **Multilingual & Accented Code-Switching:** Combining acoustic language/accent awareness with explicit user language selection for regional pronunciation patterns.

## 2. Independent Offline-First AME Engineering Decisions

- **Strict Provenance & Offline Privacy:** Zero external proprietary Wispr APIs or binaries were used. Every capability is implemented natively in Kotlin over AME's existing Sherpa-ONNX / `VoiceModelManager` / `AudioSessionCoordinator` stack.
- **Separated 5-Part Representation:** Unlike flat transcript rewriting, `FlowUnderstandingAndLinguaEngine` preserves `rawTranscript` alongside `correctedTranscript` and `structuredIntent` so misheard nouns or ambiguous app matches can surface transparent disambiguation in EDGE rather than silently corrupting user intent.
- **Outcome Counters on Learned Corrections:** Extended `LearnedSpeechCorrection` in `PersonalDictionary.kt` with `helpedCount` and `revertedCount`, and seeded default entries for `WhatsApp` and `Gemma`.
- **Android-Specific Execution Safety:** Added ICU-safe capturing regexes and deterministic exact-match app resolution (`InstalledAppResolver`) tailored for mobile package disambiguation (`WhatsApp` vs `WhatsApp Business`).
