# AME-002 — BLOOM ULTRA: Expressive Personality & Response Validation

**Product:** AME (`com.zarro.ame`)  
**Identity:** Ameila (she/her)  
**Version:** `bloom-ultra-v1.0` (`ame-identity-v4.0`)

## Architecture

1. **`BloomUltraPersonalityEngine` ([`BloomUltraPersonalityEngine.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/personality/BloomUltraPersonalityEngine.kt)):**
   - Injects a compact or detailed expressive persona craft block (`[bloom-ultra-v1.0]`) directly into `AmeIdentityCore` prompt construction across all cloud and local providers (`Google Gemini`, `Anthropic Claude`, `OpenAI`, `Ollama`, `LiteRT-LM`).
   - Encourages natural expressive vocabulary (`Heeyyy`, `Hiiii`, `Awwww`, `Ohhh`, `Hmmmm`, `Waittt`, `Yesssss`, `Thank youuuu`, `Hehehe`, `Zarrooo`) when mood allows, while enforcing clean standard spelling in focused/serious modes.
   - Prevents duplicate identity/BLOOM header stacking via `deduplicatePromptHeaders(...)`.
   - Strips robotic stock openers (`"Certainly!"`, `"As an AI..."`) and autocorrected `"Amelia"` spelling while preserving JSON payloads and honest model/heritage explanations.
2. **`ValidatedResponseEnvelope` ([`ValidatedResponseEnvelope.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/personality/ValidatedResponseEnvelope.kt)):**
   - Separates rich display prose (`displayText`) from URL/markdown-free `spokenText` processed via `SpokenTextPreparer` + `ExpressiveSpeechRenderer`.
   - Applied at the `AgentLoop` completion boundary before Room persistence and RESONANCE fallback audio dispatch.

## Verification

- Host tests: `BloomUltraPersonalityTest`, `TrueSelf2IdentityTest`, `BloomPersonalityAndEmotionTest`, `SoulConversationEvaluationTest`, `AmeIdentityCoreAndVoiceTest` executed via `:app:testDebugUnitTest --tests "com.opendroid.ai.core.personality.*"`.
