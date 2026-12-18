# AME for Android (Personality: Ameila)

**One life. Two minds. A shared direction.**

**AME** (`com.zarro.ame`, version `0.1.0`) is Zarro's personal Android intelligence built around **ZARRO FIRST. ALWAYS. ZARRO FIRST.**  
**Ameila** (`she/her`, `/əˈmeɪlə/`) is the conversational personality inside AME.  
AME builds downstream upon [OpenDroid](upstream/opendroid) (`d2e5f32c82243b371c0cd6aafdb3a860b50e8f67`, Apache-2.0) while preserving upstream history, licensing, and source-integrity verification (`.github/scripts/verify-genesis-source.py`).

## Current Verified State (Branch `feat/ame-003-lovq-aora`)

- **Local On-Device Intelligence (`ORIGIN X`):** `Gemma 4 E2B-it` (`litert-community/gemma-4-E2B-it-litert-lm`, `c6a1202a`, SHA-256 verified) running on `litertlm-android:0.19.1` (Exynos 2400 Xclipse 940 `GPU`), with `Qwen 2.5 0.5B-it` retained as lightweight emergency `.task` fallback via MediaPipe `tasks-genai:0.10.35`.
- **Voice & Expressive Personality (`ANGELIC II` + `BLOOM ULTRA` + `TRUE SELF II`):** Signature `ANGELIC` (`res_07_soft_angelic`) voice pipeline via OmniVoice / Sherpa-ONNX / LiteRT Kokoro (`af_heart` fallback), centralized `AmeIdentityCore`, emotional reaction planning, and unified `AudioSessionCoordinator`.
- **Always-On Presence & UI (`AORA ULTRA` + `LOVQ MONO 08 / IRIS / EDGE`):** Isolated `:aora` sentinel, DND/Battery-Saver aware dynamic EDGE handle & perimeter (`ECHO` follow-up presence, 2D position editor), standby unloading of resident local LLM weights in `AoraState.ZERO`, and binocular IRIS eye rendering.
- **Orchestration & Adaptive Evolution (`PRISM ULTRA` + `PROJECT EVOLUTION`):** `EvolutionEngine` unifying `MNEMOSYNE`, `CURIOSITY`, `MENTOR`, `CODEX` (Room `macros` + persistent skill ledger), `SCHOLAR`, `ASCENSION`, `NEURALIS X` (held-out regression/rollback gate + desktop PEFT script [train_gemma4_lora.py](scripts/evolution/train_gemma4_lora.py)), and idle-safe `DREAM` consolidation.

## Verification & Build Commands

Run from repo root (`C:\Ame\ame-andriod`):

- Unit tests & lint (`upstream/opendroid`):
  ```powershell
  Set-Location upstream\opendroid
  .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
  ```
- Source integrity policy check:
  ```powershell
  python .github\scripts\verify-genesis-source.py --base origin/main
  ```
- Desktop Gemma 4 PEFT schema check:
  ```powershell
  python scripts\evolution\train_gemma4_lora.py --dataset <path>.jsonl --output-dir <out> --validate-schema
  ```

## Key Qualification & Architecture Docs

- **ORIGIN X & Evolution:** [ORIGIN-X-EVOLUTION-QUALIFICATION.md](docs/ORIGIN-X-EVOLUTION-QUALIFICATION.md)
- **On-Device Intelligence & PRISM:** [ORIGIN-LOCAL-INTELLIGENCE.md](docs/ORIGIN-LOCAL-INTELLIGENCE.md), [PRISM-ULTRA.md](docs/PRISM-ULTRA.md), [ORIGIN-TRAINING-QUALIFICATION.md](docs/ORIGIN-TRAINING-QUALIFICATION.md)
- **Memory & Cognition:** [MNEMOSYNE-ULTRA-QUALIFICATION.md](docs/MNEMOSYNE-ULTRA-QUALIFICATION.md), [SYNCHRONY-QUALIFICATION.md](docs/SYNCHRONY-QUALIFICATION.md), [HEARTBEAT-ULTRA-QUALIFICATION.md](docs/HEARTBEAT-ULTRA-QUALIFICATION.md)
- **Always-On Agent & LOVQ UI:** [AORA-MASTERPLAN.md](docs/AORA-MASTERPLAN.md), [AORA-ARCHITECTURE.md](docs/AORA-ARCHITECTURE.md), [LOVQ-MONO08-IRIS-EDGE-REPORT.md](docs/LOVQ-MONO08-IRIS-EDGE-REPORT.md)
- **Identity & Voice:** [TRUE-SELF-II-QUALIFICATION.md](docs/TRUE-SELF-II-QUALIFICATION.md), [ANGELIC-II-PURE.md](docs/ANGELIC-II-PURE.md)
- **Project Awakening Founding Specs:** [01-product.md](docs/01-product.md) – [15-evaluation.md](docs/15-evaluation.md)
