# AME — PROJECT EVOLUTION II: COMPLETION CONTRACT & QUALIFICATION REPORT

**Branch:** `feat/ame-003-lovq-aora`  
**Base Checkpoint:** `de190ca` (Implementation baseline: `09ad162`)  
**Target Hardware Verified:** Samsung Galaxy S24 (`SM-S921B`, `RZCX10CZKRZ`, Exynos 2400 / Xclipse 940 GPU, Android 17 / API preview)  
**External Architecture References Inspected:**
- `OpenJarvis` (`C:\Ame\evolution2-evidence\refs\OpenJarvis`, **Apache-2.0**): `learning/learning_orchestrator.py`, `learning/agents/skill_discovery.py`, `learning/agents/skill_optimizer.py`, `skillorchestra/prompts/learning.py`
- `OpenUltron` (`C:\Ame\evolution2-evidence\refs\OpenUltron`, **Apache-2.0**): `ultron_voice.py`, `voice_id.py` (`WeSpeaker` ResNet34 + SHA-256 weight pinning), `ultron_desktop.py` (bounded follow-up window + stop phrases)

---

## Honest Status Classification Matrix

| Pillar / Requirement | Classification | Verification & Honest Scope |
|---|---|---|
| **01. OMNIPRESENCE FINAL (Dynamic EDGE × AORA Wiring)** | **Implemented** & **Partially physically qualified** | `AoraModelsAndState.kt` (`AoraExperienceState` learning fields), `AoraExperienceController.kt` (collects `EvolutionEngine.edgeEvents` & `snapshot`), `AoraEdgeOverlayService.kt`, and `EdgeStudioSection.kt` (`InAppEdgeOverlay`) wired to live CURIOSITY / MENTOR / SCHOLAR / VERIFICATION / CODEX events. Verified in-process EDGE signal propagation (`edgeLabel='Unknown Procedure'`) on S24. **Owner permissions on S24:** `overlayPerm=false`, `battUnrestricted=false`, `assistantRole=false`, `soundTriggerPublic=false`, `micPerm=true` (`AoraHardwareCapabilityAudit.inspect`). Screen-off wake recognition & extended multi-hour battery endurance remain unexecuted in live owner session; disk persistence (`Room` + `DataStore`) is explicitly distinguished from live `force-stop` service continuity (Android stops background services after explicit `force-stop`). |
| **02. ORIGIN X PERFORMANCE (Gemma Migration & Shader Cache)** | **Implemented** & **Physically qualified** | `LLMConfig.kt` + `OriginDefaultMigration` (`SettingsRepository.kt`) upgrades legacy `qwen-2.5-0.5b-it-litert` defaults once to `gemma-4-e2b-it-litert` while preserving `explicitOriginModelLock=true` (`SettingsViewModel.kt`). `LiteRTLMProvider.kt` persists compiled engine caches in `noBackupFilesDir/litert_shader_cache/<specId>/` (`shaderFiles=2`, `shaderBytes=11969296` verified on S24). |
| **03. CURIOSITY ULTRA** | **Implemented** & **Physically qualified** | `CuriosityClassifier` (`EvolutionSubsystems.kt`) + `EvolutionEngine.evaluateCuriosityGap` classify all 7 uncertainty categories (`MISSING_PERSONAL_INFO`, `MISSING_GENERAL_KNOWLEDGE`, `AMBIGUOUS_INSTRUCTION`, `UNKNOWN_PROCEDURE`, `MISSING_PERMISSION`, `UNSUPPORTED_CAPABILITY`, `CONTRADICTORY_INFO`), store `uncalibratedScore=null` (no fabricated confidence scores), and persist in Room `evolution_curiosity_gaps`. |
| **04. MENTOR ULTRA** | **Implemented** & **Physically qualified** | `EvolutionEngine` (`startTeachingSession`, `addTeachingStep`, `answerFollowUp`, `applyOwnerCorrection`, `recordScreenDemoStep`, `submitUnderstandingQuiz`, `runSupervisedPractice`, `suspendOrResumeTeachingSession`) enforces transactional multi-stage gating in `evolution_mentor_sessions`: skills cannot reach `VERIFIED_LEARNED` without both quiz verification AND supervised practice. |
| **05. CODEX ULTRA & OpenJarvis Trace Mining** | **Implemented** & **Physically qualified** | `CodexMatcher` enforces negation cues (`don't`, `never`, etc.), ambiguity detection (`Ambiguous`), permission gating (`PermissionMissing`), and parameter extraction; `EvolutionEngine` adds `dryRunCodexSkill`, versioned revisions (`evolution_codex_revisions`), `promoteCodexRevision` (`evalPassRate >= 0.80`), `rollbackCodexSkill`, and `OpenJarvisTraceSkillMiner` mining recurring multi-step tool traces into **unauthorized** `CANDIDATE` drafts (`authorized=false`). Interactive authorization controls added in `ModelHubScreen.kt` & `ModelHubViewModel.kt`. |
| **06. MNEMOSYNE DURABILITY & AES-256-GCM BACKUP** | **Implemented** & **Physically qualified** | Room schema upgraded `v12 -> v13` (`OpenDroidDatabase.kt`, `DatabaseModule.kt`, `EvolutionEntities.kt`, `EvolutionDao.kt`, exported `13.json`) preserving existing memories (`OpenDroidDatabaseMigrationTest` passes). Legacy `files/evolution/*.json` migration records corrupt JSON explicitly via `legacyMigrationErrors`. `EvolutionCryptoBackup` encrypts/decrypts unified bundles using `PBKDF2WithHmacSHA256` (`65,536` iters) + `AES/GCM/NoPadding` (`256-bit`, AAD `"AME-EVOLUTION-BACKUP-V1"`) and rejects wrong passphrases/tampering with `SecurityException`. Retention archival moves old traces/resolved gaps (`applyRetentionPolicy`) safely. |
| **07. SCHOLAR ULTRA** | **Implemented** & **Partially physically qualified** | `EvolutionEngine.scholarHttpClient` uses `followRedirects(false)`, bounded manual redirect loop (`MAX_REDIRECTS=3`), custom `Dns` enforcing `ScholarResearchGuard.isResolvedAddressAllowed` (blocking loopback, private RFC1918, link-local `169.254.0.0/16`, CGNAT `100.64.0.0/10`, ULA `fc00::/7`), `MAX_BODY_BYTES=256KB`, HTML `<script>`/`<style>` stripping + `TrustBoundaryEvaluator` prompt-injection quarantine, multi-source citations (`[1]..[n]`), and `VERIFIED_SOURCE` vs `UNVERIFIED_CLAIM` labeling. Offline SSRF blocking verified on S24; live external multi-URL fetch was not executed on-device during offline/security test runs. |
| **08. ASCENSION ULTRA** | **Implemented** & **Physically qualified** | Structured `EvolutionTraceEntity` persistence + `proposeAscensionCandidate`, `evaluateAscensionCandidate` (`heldOutTaskCount >= 3` & score improvement check), and `rollbackAscensionCandidate`. |
| **09. NEURALIS X COMPLETE (Desktop PEFT & Android Gate)** | **Partially implemented** / **Blocked (Host ML Toolchain)** | **Implemented & verified:** Android `NeuralisManifestVerifier` & `EvolutionEngine.verifyAndGateSignedManifest` verify HMAC-SHA256, `artifactSha256`, optional `baseModelSha256` pin, owner consent, `heldOutSamples >= 3`, held-out regression, and behavioral score (`>= 0.70`), rejecting tampered/regressing manifests cleanly (`EvolutionEngineTest` + `Evolution2S24QualificationTest`). Desktop script [`scripts/evolution/train_gemma4_lora.py`](../scripts/evolution/train_gemma4_lora.py) & [`scripts/evolution/requirements-peft.txt`](../scripts/evolution/requirements-peft.txt) implement Gemma chat-template formatting, `-100` response-only loss masking, consent/secret/dedup/contradiction-group/leakage checks, RTX 3050 6GB 4-bit QLoRA config, behavioral harness, `merge_and_unload()`, `litert_torch` export hook, and HMAC manifest generation (`--validate-schema` passed cleanly). **Blocked:** Live Gemma 4 weight fine-tuning and `.litertlm` conversion could not execute on this host because Python environments (`3.10.11` & `3.14`) lack `torch`, `transformers`, `peft`, `bitsandbytes`, `litert_torch`, and `HF_TOKEN` credentials for gated `google/gemma-4-E2B-it`. |
| **10. DREAM CONSOLIDATION** | **Implemented** & **Physically qualified** | Defers during active `AudioSessionState.SPEAKING` and executes consolidation + retention archival during healthy `STANDBY` (`EvolutionS24QualificationTest` & `Evolution2S24QualificationTest`). |
| **11. OWNER ACCEPTANCE** | **Pending Owner Review** | Technical verification & automated S24 instrumentation complete; final UX/overlay/voice acceptance by Zarro remains pending interactive owner session. |

---

## Verified Execution Receipts

1. **Full JVM Unit Tests (`:app:testDebugUnitTest`):**
   - Total: `1669` tests, `0` failures, `0` errors, `1` skipped (pre-existing platform-conditional test).
   - Summarized via `.github/scripts/summarize-junit.py` (`C:\Ame\evolution2-evidence\junit-summary.txt`).
   - Covers: Room `v12 -> v13` migration (`OpenDroidDatabaseMigrationTest` — 11 tests), AES-256-GCM encryption/tamper, `CodexMatcher` negation/ambiguity/permissions & `OpenJarvisTraceSkillMiner`, `ScholarResearchGuard` SSRF + injection neutralization, 7-category `CuriosityClassifier`, `NeuralisManifestVerifier` HMAC tamper check, and `OriginDefaultMigration` lock preservation (`EvolutionEngineTest`).
2. **Android Lint (`:app:lintDebug`):**
   - `BUILD SUCCESSFUL`, exit code `0`, `0` new lint errors (`11` filtered by pre-existing `lint-baseline.xml`).
3. **Desktop PEFT Script Schema Validation (`train_gemma4_lora.py --validate-schema --consent-verified`):**
   - Exit code `0`; verified contradiction resolution (`raw=6 -> deduped=5`), `leakage_dropped=0`, `held_out_count=3`, `mask_prefix_count=7` (`-100` masked), `mask_response_count=4`.
4. **Physical Samsung Galaxy S24 (`SM-S921B`, `RZCX10CZKRZ`) Instrumented Qualification:**
   - `EvolutionS24QualificationTest`: `OK (1 test)` in `26.791s`.
   - `Evolution2S24QualificationTest` (isolated DB `evolution2_s24_isolated_test.db`, cleaned on teardown without touching owner data): `OK (1 test)` in `34.501s`:
     - `shaderFiles=2`, `shaderBytes=11969296` (`noBackupFilesDir/litert_shader_cache/`)
     - `coldTtftMs=12860`, `coldTotalMs=14737` -> `warmTtftMs=5534`, `warmTotalMs=5966` (`qwenTotalMs=3795`, `gemmaBackend=MediaPipe-CPU` fallback path observed and recorded honestly; `gemmaInitMs=289`)
     - Co-resident ANGELIC II (`res_07_soft_angelic`) synthesis: `angelicMs=6220`, `angelicRtf=2.5100887`, `angelicSamples=59472`, `pssMb=1123.6`
     - Live EDGE signal: `edgeLabel='Unknown Procedure'`
     - S24 battery/thermal context during sustained run: `level=17%`, `temperature=38.7°C–41.0°C` (`dumpsys battery`).

---

## Remaining Owner / External Prerequisites

1. **Grant Optional Android Runtime Permissions on S24 (Manual Owner Action):**
   - Display over other apps (`ACTION_MANAGE_OVERLAY_PERMISSION`) for system-wide floating EDGE handle over third-party apps.
   - Unrestricted battery optimization & optional Default Assistant role (`RoleManager.ROLE_ASSISTANT`) for `AmeVoiceInteractionService`.
2. **Optional Desktop QLoRA Execution (External Prerequisites):**
   - Install `scripts/evolution/requirements-peft.txt` in a CUDA Python environment with a valid HuggingFace `HF_TOKEN` accepted for `google/gemma-4-E2B-it` to run live weight fine-tuning and export a merged `.litertlm` / external LoRA bundle.
