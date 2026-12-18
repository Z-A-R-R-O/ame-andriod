# AME for Android (Personality: Ameila)

**One life. Two minds. A shared direction.**

**AME** (`com.zarro.ame`, version `0.1.0`) is Zarro's personal Android intelligence built around **ZARRO FIRST. ALWAYS. ZARRO FIRST.**  
**Ameila** (`she/her`, `/əˈmeɪlə/`) is the conversational personality inside AME.  
AME builds downstream upon [OpenDroid](upstream/opendroid) (`d2e5f32c82243b371c0cd6aafdb3a860b50e8f67`, Apache-2.0) while preserving upstream history, licensing, and source-integrity verification (`.github/scripts/verify-genesis-source.py`).

## Current Verified State (Branch `feat/ame-003-lovq-aora`)

- **Local On-Device Intelligence (`ORIGIN X`):** `Gemma 4 E2B-it` (`litert-community/gemma-4-E2B-it-litert-lm`, `c6a1202a`, SHA-256 verified) running on `litertlm-android:0.19.1` (Exynos 2400 Xclipse 940 `GPU`), with `Qwen 2.5 0.5B-it` retained as lightweight emergency `.task` fallback via MediaPipe `tasks-genai:0.10.35`.
- **Voice & Expressive Personality (`ANGELIC II` + `BLOOM ULTRA` + `TRUE SELF II`):** Signature `ANGELIC` (`res_07_soft_angelic`) voice pipeline via OmniVoice / Sherpa-ONNX / LiteRT Kokoro (`af_heart` fallback), centralized `AmeIdentityCore`, emotional reaction planning, and unified `AudioSessionCoordinator`.
- **Always-On Presence, PROJECT FLOW & EDGE LIVE (`AORA ULTRA` + `HEAR VII CRYSTAL` + `LINGUA ULTRA` + `LOVQ`):** Isolated `:aora` offline 6-phrase Sherpa-ONNX wake sentinel with live speech-safe AGC & capped VAD floor, `1.4 s` live pre-roll IPC handoff without overlap beep, 5-part `FlowUnderstandingAndLinguaEngine` (wake stripping, Tanglish/Tamil/English, negations & self-corrections), mandatory `EnglishOutputPolicy` output lock, deterministic `ReflexFastActionRouter` + exact-match `InstalledAppResolver`, global interactive EDGE card with genuine clause-synced highlight, inline `Allow`/`Remember`/`Deny`/disambiguation cards, and direct `⚙` Settings navigation.
- **Orchestration & Adaptive Evolution (`PRISM ULTRA` + `EVOLUTION II` × `OPERATION APEX`):** `EvolutionEngine` backed by Room `v13` (`8` durable EVOLUTION tables, atomic backup restore preventing stale overwrite of newer owner knowledge, `PBKDF2`/`AES-256-GCM` encrypted export/restore), `CURIOSITY ULTRA` (7 uncertainty categories), `MENTOR ULTRA` (real step-executed supervised practice), `CODEX ULTRA` (negation/ambiguity/permission gating + `OpenJarvis` Apache-2.0 trace mining into unauthorized candidates), `SCHOLAR ULTRA` (SSRF/redirect/size/prompt-injection guarded research), `ASCENSION ULTRA`, `NEURALIS X` (HMAC-SHA256 + base-pin verification gate + desktop QLoRA pipeline [train_gemma4_lora.py](scripts/evolution/train_gemma4_lora.py)), and `DREAM`.

## Verification & Build Commands

Run from repo root (`C:\Ame\ame-andriod`):

- Unit tests & lint (`upstream/opendroid`):
  ```powershell
  Set-Location upstream\opendroid
  .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
  ```
- Source integrity policy check:
  ```powershell
  python .github\scripts\verify-genesis-source.py
  ```
- Desktop Gemma 4 PEFT schema check:
  ```powershell
  python scripts\evolution\train_gemma4_lora.py --dataset <path>.jsonl --output-dir <out> --consent-verified --validate-schema
  ```

## Key Qualification & Architecture Docs

- **PROJECT FLOW (HEAR VII CRYSTAL × LINGUA ULTRA × AORA × EDGE LIVE × LUMEN):** [PROJECT-FLOW-MASTERPLAN.md](docs/PROJECT-FLOW-MASTERPLAN.md), [LOVQ-OPERATION-LUMEN.md](docs/LOVQ-OPERATION-LUMEN.md), [HEAR-VII-CRYSTAL-REPORT.md](docs/HEAR-VII-CRYSTAL-REPORT.md), [LINGUA-ULTRA-QUALIFICATION.md](docs/LINGUA-ULTRA-QUALIFICATION.md), [WISPR-FLOW-ARCHITECTURE-RESEARCH.md](docs/WISPR-FLOW-ARCHITECTURE-RESEARCH.md), [EDGE-LIVE-IMPLEMENTATION.md](docs/EDGE-LIVE-IMPLEMENTATION.md), [WAKE-TO-ACTION-QUALIFICATION.md](docs/WAKE-TO-ACTION-QUALIFICATION.md), [ACTION-PERMISSION-SECURITY.md](docs/ACTION-PERMISSION-SECURITY.md)
- **OMNIPRESENCE — Always Alive Reports:** [OMNIPRESENCE-ARCHITECTURE.md](docs/OMNIPRESENCE-ARCHITECTURE.md), [OMNIPRESENCE-IMPLEMENTATION.md](docs/OMNIPRESENCE-IMPLEMENTATION.md), [OMNIPRESENCE-WAKE-BENCHMARK.md](docs/OMNIPRESENCE-WAKE-BENCHMARK.md), [OMNIPRESENCE-PHYSICAL-QUALIFICATION.md](docs/OMNIPRESENCE-PHYSICAL-QUALIFICATION.md), [OMNIPRESENCE-ENDURANCE-REPORT.md](docs/OMNIPRESENCE-ENDURANCE-REPORT.md)
- **OPERATION APEX Reports:** [APEX-PERFORMANCE-REPORT.md](docs/APEX-PERFORMANCE-REPORT.md), [EVOLUTION-II-BEHAVIORAL-QUALIFICATION.md](docs/EVOLUTION-II-BEHAVIORAL-QUALIFICATION.md), [OMNIPRESENCE-PHYSICAL-QUALIFICATION.md](docs/OMNIPRESENCE-PHYSICAL-QUALIFICATION.md), [NEURALIS-X-READINESS.md](docs/NEURALIS-X-READINESS.md), [EVOLUTION-II-COMPLETION-CONTRACT.md](docs/EVOLUTION-II-COMPLETION-CONTRACT.md)
- **ORIGIN X & Evolution:** [ORIGIN-X-EVOLUTION-QUALIFICATION.md](docs/ORIGIN-X-EVOLUTION-QUALIFICATION.md)
- **On-Device Intelligence & PRISM:** [ORIGIN-LOCAL-INTELLIGENCE.md](docs/ORIGIN-LOCAL-INTELLIGENCE.md), [PRISM-ULTRA.md](docs/PRISM-ULTRA.md), [ORIGIN-TRAINING-QUALIFICATION.md](docs/ORIGIN-TRAINING-QUALIFICATION.md)
- **Memory & Cognition:** [MNEMOSYNE-ULTRA-QUALIFICATION.md](docs/MNEMOSYNE-ULTRA-QUALIFICATION.md), [SYNCHRONY-QUALIFICATION.md](docs/SYNCHRONY-QUALIFICATION.md), [HEARTBEAT-ULTRA-QUALIFICATION.md](docs/HEARTBEAT-ULTRA-QUALIFICATION.md)
- **Always-On Agent & LOVQ UI:** [AORA-MASTERPLAN.md](docs/AORA-MASTERPLAN.md), [AORA-ARCHITECTURE.md](docs/AORA-ARCHITECTURE.md), [LOVQ-MONO08-IRIS-EDGE-REPORT.md](docs/LOVQ-MONO08-IRIS-EDGE-REPORT.md)
- **Identity & Voice:** [TRUE-SELF-II-QUALIFICATION.md](docs/TRUE-SELF-II-QUALIFICATION.md), [ANGELIC-II-PURE.md](docs/ANGELIC-II-PURE.md)
- **Project Awakening Founding Specs:** [01-product.md](docs/01-product.md) – [15-evaluation.md](docs/15-evaluation.md)
