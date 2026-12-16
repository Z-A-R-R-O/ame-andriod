# AME-001 — PULSE FINAL QUALIFICATION REPORT
## Operation First Contact, True Self & White: Samsung Galaxy S24 Qualification & Milestone Closure

**Milestone:** AME-001 — PULSE (PULSE-01 through PULSE-08 + Operation True Self & Operation White)  
**Branch:** `feat/ame-001-pulse`  
**Application Identity:** `Ame` (`com.zarro.ame`, `versionName="0.1.0"`, `versionCode=1`, `minSdk=26`, `targetSdk=36`)  
**Physical Hardware:** Samsung Galaxy S24 (`SM-S921B` / `e1sxins`, `arm64-v8a`, Android 17 SDK 37, One UI `90000`, Build `CP2A.260605.016.S921BXXUIEZJD`, Serial `RZCX10CZKRZ`)

---

## 1. Root Causes Resolved (Operation True Self)

### 1.1 Inherited OpenDroid AI Identity
- **Root Cause:** Physical testing surfaced `"Hey! Just a heads-up, I'm OpenDroid, your Android assistant, but you can call me whatever you like."` because `AgentLoop.executeSimpleQuery()`, `SystemPrompts` (`BASE_SYSTEM_PROMPT`, `buildMainPrompt`), `PlanningPrompts` (`buildPlanningPrompt`, `buildOnDevicePlanningPrompt`, `CRITIC_SYSTEM_PROMPT`, `MERGE_SYSTEM_PROMPT`), `ReEvalPrompts`, `ReEvaluationEngine`, `LLMProvider.generate()`, `GemmaProvider`, `LiteRTLMProvider`, `GeminiProvider` mock, `OpenRouterProvider` `X-Title`, and `ModelDownloadForegroundInfoFactory` still injected `"OpenDroid"` or generic Android agent identity strings into model payloads.
- **Fix (`AmeIdentityCore.kt`, `ame-identity-v1.0`):**
  - Centralized Ame identity (`Name: Ame`, `Pronouns: she/her`, `Role: Zarro's personal AI assistant and companion`, `ZARRO FIRST. ALWAYS. ZARRO FIRST.`, transparency disclosure of active underlying model/provider and Apache-2.0 OpenDroid foundation, anti-fabrication guardrail, and comfortable conversational voice guidance).
  - Updated all conversational, agent, planning, re-evaluation, and local templates to source from `AmeIdentityCore`, while enforcing legacy identity sanitization at the universal provider boundary (`WrappedLLMProvider`) **without corrupting specialized `AutoReplyPrompts` security boundaries or deleting stored user conversations/memories**.
  - Added explicit multi-turn continuity instruction so existing conversations that historically mentioned `"OpenDroid"` switch cleanly to `"Ame"`.

### 1.2 Floating Assistant Overlay & Chat UI Refinement
- **Floating Assistant (`OpenDroidAccessibilityService.FloatingWidgetView`):** Replaced the inherited `R.drawable.bot` robot icon and heavy neon `3dp` glow borders with a minimal AURA circular canvas presence indicator driven cleanly by `AgentState` and `AudioSessionCoordinator` (`IDLE`, `LISTENING`, `THINKING`, `SPEAKING`, `INTERRUPTED`).
- **Chat Interface (`ChatScreen.kt` & `Navigation.kt`):** Eliminated brutal 30-character speaking subtitle truncation (`AgentStatusSubtitle` now uses single-line ellipsis), refined bubble max-width (`296 dp`) and tonal borderless/hairline styling, demoted loud monospace cyan provider banners to quiet footer captions via `AmeIdentityCore.formatSecondaryModelLabel`, added subtle bottom-bar divider separation, and balanced the bottom orb + message composer spacing (`14_s24_chat_refined.png`).

---

## 2. Voice Architecture & Operation White (Kokoro-82M)

### 2.1 Engine Comparison Matrix
| Path | Runtime / Storage | Offline | License | Verified Characteristics on S24 |
|---|---|---|---|---|
| **A. Native Android Offline TTS** (`com.google.android.tts` / `com.samsung.SMT`) | OS-provided (`0 B` APK) | Yes (for installed local voices) | Platform | Instant availability, supports `en-US`, `en-IN`, `ta-IN` locally (`18` offline voices `quality=400` enumerated on `SM-S921B`), OS `Voice` API does not expose speaker gender metadata. Used for Hindi/Tamil fallback and pre-download fallback. |
| **B. Sherpa-ONNX Kokoro-82M INT8 (Selected Default)** (`kokoro-int8-multi-lang-v1_0`) | Reuses bundled `sherpa-onnx 2.0.4` AAR; `132.35 MB` archive (`~151 MB` slim staged) | **Yes** | Apache 2.0 | Warm, natural neural voices **`af_heart` ("Ame White", `sid=3`, `0.96x` default)** and **`af_bella` (`sid=2`)**; SHA-256 verified weights; `24 kHz` streaming `AudioTrack` playback; S24 hardware RTF `~2.01x–2.16x` on 2 CPU threads (English/supported locales). |
| **C. ElevenLabs Cloud Voice** | Network API | No | Proprietary | Strictly opt-in (`ELEVENLABS` / user-provided key); never invoked silently when unkeyed, during local previews, or in `LOCAL_ANDROID`/`KOKORO_NEURAL` mode. |

### 2.2 Spoken-Text Preparation & Coordinator Integration
- **`SpokenTextPreparer.kt`:** Strips Markdown links `[label](url)` -> `label`, bare URLs, headings, backticks/fences, emphasis symbols, and decorative emojis while normalizing conversational pauses before synthesis, plus detects Tamil (`ta`) / Devanagari (`hi`) Unicode runs for language-aware offline voice fallback.
- **`SherpaKokoroTtsEngine.kt` & `VoiceModelManager.kt`:** Lazy-loads `OfflineTts` (`espeak-ng-data` + `lexicon-us-en.txt,lexicon-gb-en.txt`), splits speech into smooth spoken clauses, streams float PCM directly to `AudioTrack` (`USAGE_ASSISTANT`), aborts mid-generation cleanly on generation bump (`Emergency Stop` / `stopSpeaking()`), and persists Zarro's voice selection (`voiceProfileId = "ame_white"`, `ttsSpeechRate = 0.96f`) across app restarts.
- **Enumerated S24 Installed Offline Fallback Voices (`s24_tts_voices_inventory.txt`):** `18` `quality=400` local offline voices verified (`en-us-x-sfg-local`, `en-us-x-tpf-local`, `en-us-x-iog-local`, `en-in-x-ena-local`, `en-us-x-tpc-local`, `ta-in-x-tac-local`, etc.), with 3–6 live interactive `Preview` controls rendered cleanly in `Voice & Wake Detection` (`15_s24_voice_white_settings.png`, `16_s24_voice_fallback_previews.png`).

---

## 3. Physical Samsung Galaxy S24 Hardware Evidence (Final Build)

### 3.1 Final ARM64 Debug APK Receipt (`pulse-08/receipts/ame-pulse08-apk-receipt.txt`)
- **File:** `C:\Ame\pulse-evidence\pulse-08\receipts\ame-0.1.0-pulse08-true-self-arm64-debug.apk`
- **Size:** `83,428,657` bytes (`arm64-v8a`, `zipalign -c -P 16 4` OK, Debug cert SHA-256 `dc16481fb344e5a9baec3fccb67b781de96dfa4ecde7853bb94edeb4587b4554`)
- **APK SHA-256:** `0D6A6F566F703746D1CF134E4D6E5242B10FE078CAB3021CC185AACFE4494C4B`

### 3.2 Offline Hardware Test Run on `SM-S921B` (`airplane=1`, `wifi=0` -> Auto-Restored `airplane=0, wifi=1`)
**Result:** **`OK (11 tests)`** across 5 suites (`s24_white_offline_logcat.txt`):
1. **`SherpaKokoroTtsInstrumentedTest` (`WHITE_BENCH`):**
   - Lazy model load: `2,913 ms` | Sample rate: `24,000 Hz` | Java heap delta: `-1,972 KB`
   - **Ame White (`af_heart`, `sid=3`, `0.96x`):** Synthesized `3,959 ms` speech in `7,974 ms` (`RTF = 2.014`, peak amplitude `0.317`) and **played streaming PCM audio to natural completion via `AudioTrack` on S24 hardware**.
   - **Bella (`af_bella`, `sid=2`, `0.96x`):** Synthesized `2,980 ms` speech in `6,431 ms` (`RTF = 2.158`).
   - Deterministic `unload()` verified (`!engine.isLoaded`).
2. **`SherpaOnnxWakeEngineInstrumentedTest` (`KWS_BENCH`):**
   - `initMs=682`, `avg100msFrameMs=2.92`, `peakFrameMs=14.22`, `avgClipProcessingMs=37.67`, `heyAmeHits=2/2`, `standaloneAme=Ame`, `negFalsePos=0/6`, checksums & `release()` OK.
3. **`SherpaOnnxSpeechEngineInstrumentedTest` (`VAD_BENCH` + `ASR_BENCH`):**
   - **Silero VAD:** `initMs=28`, `procMs=78`, `segSamples=44928`.
   - **Whisper Base Multilingual INT8 (`loadMs=956`):**
     - `en_02.wav`: `infMs=548` / `durMs=3887` (`det=en`) -> `"Check my calendar for tomorrow morning and open settings."`
     - `ta_01.wav`: `infMs=924` / `durMs=3287` (`det=ta`) -> `"நானே காலை எடு மனிக்கு நனேவோட்டல் அமே?"` *(imperfect Tamil phrasing)*
     - `hi_01.wav`: `infMs=879` / `durMs=4223` (`det=hi`) -> `"کل سو بہت بجھے مجھے پڑنے کی یاد دلانا"` *(Perso-Arabic/Urdu script drift limitation)*
     - `tl_01.wav`: `infMs=713` / `durMs=3839` (`det=tl`) -> `"Paala lang mosa akil na mag-aral mamayang alas oto."`
     - `mix_en_hi.wav`: `infMs=743` / `durMs=5111` (`det=hi`) -> `"Hey, Ami please tomorrow morning 8th Bhajay Remind us Set Kardo"`
4. **`AndroidKeyStoreAeadCipherInstrumentationTest` & `AndroidProviderCredentialStoreInstrumentationTest`:** Hardware AES-256-GCM TEE encryption & envelope recovery (`6/6` passed).

### 3.3 Startup, Frame Timing, Memory & Thermals on `SM-S921B`
- **Cold / Warm Startup (baseline S24 measurement):** Cold median `751 ms` (`776, 751, 741`), Warm median `42 ms` (`59, 36, 42`).
- **UI `gfxinfo` (249 frames across tabs/themes on debug build):** `p50=12 ms`, `p90=34 ms`, `p95=89 ms`, `p99=150 ms`, `Janky=22 (8.84%)`, `Missed Vsync=1`.
- **Memory & Thermal Post-Kokoro:** Home PSS `228,139 KB` (`RSS: 327,477 KB`, `Native Heap: 18,852 KB`), `Thermal Status: 0` (`AP 33.3°C -> 43.9°C`, `BAT 27.3°C -> 36.6°C`).
- **Preserved App Data & Staged Weights:** Existing chat history (`14_s24_chat_refined.png`), preferences, staged `whisper-base-int8`, and staged `kokoro-int8-multi-lang-v1_0` verified intact; Accessibility & Notification Listener not auto-granted.

---

## 4. Regression Suite & Source Integrity

- **Full JVM Unit Regression (`:app:testDebugUnitTest`):** **`tests=1529, failures=0, errors=0, skipped=1`** (`true_self_unit_summary.txt` — covers `AmeIdentityCoreAndVoiceTest`, `PlanningRequestRewriterTest`, `PromptBudgetTest`, `OnDevicePlanningPromptTest`, `TextToSpeechEngineTest`, `AudioSessionCoordinatorTest`, `OperationButterQualificationTest`, `SpeechRoutingAndModelTest`, `AmeAuraUiTest`; 1 Linux NTFS test skipped on Windows).
- **Android Lint (`:app:lintDebug`):** **PASSED (`0` new issues)**; 13 pre-existing baseline issues filtered.
- **Genesis Source Integrity (`verify-genesis-source.py`):** **PASSED (`DOWNSTREAM_AME_DEVELOPMENT`)** with upstream commit `d2e5f32c82243b371c0cd6aafdb3a860b50e8f67` and tree `4a3c91e0d9770c28036a52c192c97f72fd11d8ab` intact.
- **Portable Git Backup:** `C:\Ame\pulse-evidence\pulse-08\backups\ame-andriod-genesis-pulse.bundle` (verified via `git bundle verify` and clean clone restore).

---

## 5. Honest Verdict & Remaining Deferred Items

### Deferred (Not Passed — Dedicated Interactive Session / Pre-Release CI Required)
1. **Live Interactive LLM Reply & Room Acoustics on S24:** Testing live spoken/typed Gemini identity in Zarro's active conversation (confirming live response names `Ame`), subjective listening evaluation of `Ame White` (`af_heart`) vs `Bella` (`af_bella`), real-room microphone pickup/noise wake trials, and acoustic speaker-to-mic self-trigger checks. (Note: `RTF ~2.0x` on Kokoro INT8 with 2 CPU threads means multi-sentence replies may show slight pauses between clauses on long outputs — measured honestly for Zarro's feedback.)
2. **Extended One UI Background / Battery Drain Qualification & Physical Accessibility Overlay Session:** Long-duration Doze/screen-off standby drain, Bluetooth routing, and live on-screen testing of the redesigned circular floating `FloatingWidgetView` with owner-enabled Accessibility permission.
3. **Linux Host Verification (`1` skipped NTFS unit test out of `1529`):** Mandatory before production `v1.0` release.

### Verdict: **AME-001 PULSE HARDWARE-QUALIFIED FOR OWNER PERSONAL TESTING**
All release-blocking defects from **Operation True Self** (inherited OpenDroid AI identity, floating robot icon, Chat UI refinements) and **Operation White** (Kokoro-82M `af_heart` "Ame White" + `af_bella` offline neural synthesis & live S24 `AudioTrack` playback) are fixed, staged offline on Zarro's Galaxy S24, and verified across `1529` JVM unit tests (`1` deferred Linux NTFS skip) and `11` offline S24 hardware tests.

---

## 6. Quick Owner Test Guide (On Your Galaxy S24 Right Now)
1. **Verify Fixed Identity in Chat:** Open **Ame -> Chat**, tap **+** for a fresh chat (and also test in your existing chat), ask *"Who are you?"*, *"Are you OpenDroid?"*, and *"Which AI model are you using?"* -> Ame should answer as **Ame** (`she/her`), never claim to be OpenDroid unless transparently referencing the OpenDroid Apache-2.0 foundation, and disclose the active model (`Gemini ...`).
2. **Audition Ame White (`af_heart`) & Bella (`af_bella`) Offline:** Enable **Airplane Mode**, go to **Settings -> Voice & Wake Detection** -> tap **Preview** next to **Ame White (Selected)** and **Bella** -> confirm warmth/cadence at `0.96x` (or slide Speed right in the section below after toggling **Voice Output Provider**).
3. **Test Emergency Stop & Offline Speech:** In **Voice**, speak an English query offline (`Whisper Base` is active) and tap **Stop** mid-playback or mid-listen to confirm instant silence & mic release.
4. *(Optional)* If you enable Accessibility later, confirm the floating orb now renders a minimal AURA circle instead of the inherited robot sprite.
