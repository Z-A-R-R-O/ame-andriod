# LINGUA ADAPTIVE QUALIFICATION
## P5 — Seamless English, Tamil & Tanglish Understanding and Contextual Prompting

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Contextual Prompt Biasing & Post-Processing (`LocalWhisperSpeechProvider.kt` & `WhisperCppDecoder.kt`)

- Added contextual `initial_prompt` forwarding (`buildInitialPromptHint`) into `WhisperCppDecoder.decode(...)` -> `WhisperCppNativeBridge.nativeTranscribe`, biasing decoding toward owner vocabulary (`"Ameila, Zarro, WhatsApp, Chrome, pannu"` + custom terms) without overriding non-target names such as `Zorro`.
- Added Tamil-script command normalization (`TAMIL_SCRIPT_TO_TANGLISH_GLOSSES`) in `FlowUnderstandingAndLinguaEngine.kt`: handles mixed or Tamil-script Whisper Turbo output (`"வாட்ஸ்அப் ஓபன் பண்ணு"`, `"குரோம்"`, `"ஓபன் பண்ணு"`, `"வேண்டாம்"`, `"இல்ல"`, `"நிறுத்து"`) identically to romanized Tanglish.

## 2. Verification Summary

| Scenario | Route / Behavior | Result |
|---|---|---|
| `"Hey Ameila, வாட்ஸ்அப் ஓபன் பண்ணு"` | `OPEN_APP` -> `"WhatsApp"` | **PASS** (`SonicUltraEndpointAndModelTest`) |
| `"Hey Ameila, WhatsApp open pannu"` | `OPEN_APP` -> `"com.whatsapp"` | **PASS** (`FlowAsrAndWhatsAppS24Test`, `ProjectFlowQualificationTest`) |
| `"Hey Ameila, don't open WhatsApp."` | `NEGATED_ABORT` (zero launch) | **PASS** (`SonicUltraEndpointAndModelTest`, `ProjectFlowQualificationTest`) |
| `"Hey Ameila, open Chrome... actually WhatsApp."` | `OPEN_APP` -> `"WhatsApp"` | **PASS** (`SonicUltraEndpointAndModelTest`, `ProjectFlowQualificationTest`) |
| Mandatory English Output Lock after Tamil input | `EnglishOutputPolicy` compliant | **PASS** (`FlowAsrAndWhatsAppS24Test`) |

- **Live Acoustic S24 Spoken Tanglish Benchmark (`WHISPER_LARGE_V3_TURBO_Q5` Vulkan GPU vs `OMNILINGUAL_300M_INT8`):** **PENDING S24 RECONNECTION**.
