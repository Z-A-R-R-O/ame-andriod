# AME — OPERATION LIFELIKE QUALIFICATION & OWNER ACCEPTANCE PACKAGE

**Starting checkpoint:** `274f378` (`feat/ame-002-cognition`, `flash5-qualified`)  
**Target hardware:** Samsung Galaxy S24 (`SM-S921B`, Exynos 2400, Xclipse 940 GPU, ARM64)  
**Product / Personal Identity:** `AME` / `Ameila` (`she/her`) · Signature Voice: `ANGELIC` (`res_07_soft_angelic`)

---

## 1. Engineering Changes Delivered

### HEAR IV — Real-Time Listening & Multilingual ASR
- **Streaming Partial Correction & Personal Names:** Updated `PersonalVocabularyPostProcessor.formatStreamingTranscript` in [SpeechRecognitionModels.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/SpeechRecognitionModels.kt) and callers in [LocalWhisperSpeechProvider.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/LocalWhisperSpeechProvider.kt) to forward `personalDictionary` and `learnedCorrections` during live Zipformer partial emissions. Added Zipformer/Whisper Indian-English phonetic variants (`Hazaro`, `Hezaro`, `Heyzaro`, `Jaaro`, `Zorro`) and `Ameela` in [PersonalDictionary.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/PersonalDictionary.kt).
- **Incomplete Sentence Pause Preservation:** Updated `adaptiveHangoverSamples` in [LocalWhisperSpeechProvider.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/LocalWhisperSpeechProvider.kt) to inspect the live trailing token/punctuation (`and`, `but`, `or`, `so`, `because`, `if`, `wait`, `um`, `uh`, `hmm`, `,`, `...`) and hold up to `~0.76s–0.90s` instead of cutting mid-thought at `440 ms`.
- **Accuracy vs. Speed Routing (`BALANCED` vs `FAST`):** Kept `FAST` finalizing immediately via Zipformer while letting `BALANCED` stream live Zipformer partials on screen and refine finalized utterances through installed `Whisper Base INT8`.

### BLOOM VI — Real Emotional Conversation
- **Prompt & Personality Calibration:** Upgraded [BloomUltraPersonalityEngine.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/personality/BloomUltraPersonalityEngine.kt) and [AmeIdentityCore.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/personality/AmeIdentityCore.kt) across both `INSTANT` (`buildFastConversationPrompt` / `buildTinyLocalConversationPrompt`) and `ADAPTIVE`/`DEEP` (`buildSimpleConversationPrompt`), instructing Ameila to react genuinely first and providing tone calibration across greeting, gratitude, victory celebration, and calm troubleshooting while suppressing playful name stretching during serious issues.
- **Response Cleanup & Elongation Preservation:** Extended `TRAILING_STOCK_OFFER_REGEX` in `BloomUltraPersonalityEngine` and fixed [SpokenTextPreparer.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/SpokenTextPreparer.kt) so `...` hesitation ellipses are preserved rather than flattened by `.replace("..", ".")`.

### ANGELIC LIVE & Reliable Voice Replies
- **Expressive Synthesis Continuity:** Updated [ExpressiveSpeechRenderer.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/ExpressiveSpeechRenderer.kt) to retain soft laughter (`Haha,` / `Hehe,`) inside warm gratitude turns, preserve natural sustained vowels (`Heyyyy`, `Yessss`, `Finallyyy`, `Reallyyy`, `Awwww`, `thank youuuu`, `Hmmmm`), and strip all internal stage tags cleanly.
- **Transient Focus Pause/Resume & Call Safety:** Extended `AudioFocusController` ([AudioSessionModels.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/AudioSessionModels.kt), [AndroidAudioControllers.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/AndroidAudioControllers.kt)) to expose caller-specific focus blocks (`Paused during active phone or voice call`, `Paused during incoming call ringtone`, `Blocked by another app holding exclusive audio focus`). Added pre-`AudioTrack` pause gating in [OmniVoiceTtsEngine.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/OmniVoiceTtsEngine.kt) and transient focus pause/resume/ducking to [MediaPipeKokoroTtsEngine.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/MediaPipeKokoroTtsEngine.kt) and [RoutedNeuralTtsEngine.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/RoutedNeuralTtsEngine.kt).

---

## 2. Physical Samsung Galaxy S24 Evidence (`RZCX10CZKRZ`)

### Live Gemini 2.5 Flash (`HYBRID`, `INSTANT`, `ALWAYS_SPEAK`) Conversations
Measured via `HeartbeatS24InstrumentedTest#lifelikeEndToEndS24AuditionAndEmotionalDeliveryComparison` ([s24_lifelike_log.txt](file:///C:/Ame/lifelike-evidence/s24_lifelike_log.txt)):
- **Turn 1 (`Hey Ameila!`):**
  - Cool run (`ANGELIC (OmniVoice)`): `ttftMs=1009`, `firstClauseMs=1077`, `totalMs=1301`, `onsetMs=3299`, `reply="Heyyyyyyy, Zarroooo! Hehe... what's on your mind today?"`
  - Post-export thermal fallback (`Kokoro White`): `reply="Heyyyyyyy, Zarroooo! Hehe... what's up?"` (`onsetMs=10523` cold OpenCL compile, `3033–3474` warm)
- **Turn 2 (`You're adorable.`):**
  - `ttftMs=567–752`, `firstClauseMs=598–794`, `onsetMs=2736` (`ANGELIC (OmniVoice)`), `reply="Awwwww! Haha... reallyyy? Thank youuuu!"`
- **Turn 3 (`We finally did it!`):**
  - `ttftMs=513–950`, `firstClauseMs=581–968`, `onsetMs=2705` (`ANGELIC (OmniVoice)`), `reply="Yesssssss! Finallyyy! Hahahaha, that is just incredible, Zarroooo!"`
- **Turn 4 (`Wait, I think something is wrong.`):**
  - `ttftMs=563`, `firstClauseMs=572`, `onsetMs=2463` (`ANGELIC (OmniVoice)` — `< 2.5s` warm target!), post-fix clean non-stretched reply: `"Hmmmm... okay, let's figure this out. What happened?"`

### HEAR IV Multi-Engine Comparison (Identical Audio on S24)
- **End-to-End `BALANCED` (`01_bloom6_greeting.wav` 24k -> 16k):**
  - `eosWallMs=506`, `partial="Zarro what's the surp"`, `final="Hey Zarro, what's up?"` (`whisper-base-int8`, `totalMs=4843` including cold Whisper load).
- **Staged Multilingual Assets (`Whisper Base INT8` vs `Omnilingual 300M INT8`):**
  - `asr_eval/en_02.wav`: Whisper `773 ms` (`Check my calendar for tomorrow morning and open`) vs Omnilingual `1115 ms` (`check my calendar for to-morrow morning and open`)
  - `asr_eval/hi_01.wav`: Whisper auto-detect emitted Urdu script (`1429 ms`), whereas Omnilingual `1845 ms` emitted accurate Devanagari (`कल सुभह आठ बजे मुझे पढ़ने की याद दिलाना`)
  - `asr_eval/ta_01.wav`: Omnilingual `798 ms` (`நானே காலே எட்ணு மனிக்கு நினைவோட்டல் அமை`) vs Whisper `1460 ms` (`நானே காலை 8 மனைக்கு நனேவோட்டல் அமே`)
  - `asr_eval/mix_en_hi.wav`: Whisper `1433 ms` vs Omnilingual `1314 ms`

### Before vs. After Expressive ANGELIC Audio Package
- **Before (Operation HEARTBEAT baseline, `40` WAVs):** [audition_wavs](file:///C:/Ame/heartbeat-evidence/audition_wavs) ([manifest_40.txt](file:///C:/Ame/heartbeat-evidence/manifest_40.txt))
- **After (Operation LIFELIKE, `34` fresh WAVs):** [audition_wavs](file:///C:/Ame/lifelike-evidence/audition_wavs) ([lifelike_manifest.txt](file:///C:/Ame/lifelike-evidence/audition_wavs/lifelike_manifest.txt))
  - Cool thermal RTF on `BLOOM VI` expressions (`01–04`): `0.59–0.69` (`1198–1259 ms` synthesis, peak `0.500`).
  - Side-by-side identical-phrase emotional delivery sets: `05–07_cmp1_*`, `08–10_cmp2_*`, `11–13_cmp3_*` across `PLAYFUL`/`CALM`/`CELEBRATION`/`CARING`/`AMUSEMENT`/`FOCUSED`/`THOUGHTFUL`.

---

## 3. Host Regression, Physical 50-Turn Qualification & APK Receipts

- **Host Unit Regression (`:app:testDebugUnitTest --max-workers=2`):** `tests=1646, failures=0, errors=0, skipped=1` ([junit_summary.txt](file:///C:/Ame/lifelike-evidence/junit_summary.txt)).
- **Host Lint & Release Build (`:app:lintDebug :app:assembleRelease -PallowUnsignedRelease -PtargetAbi=arm64-v8a`):** `BUILD SUCCESSFUL` (`0` new lint errors).
- **Physical Galaxy S24 `Synchrony50TurnS24InstrumentedTest` (`RZCX10CZKRZ`):** `OK (1 test)` in `102.674 s` ([s24_50turn_log.txt](file:///C:/Ame/lifelike-evidence/s24_50turn_log.txt)).
- **APK SHA-256 Receipts** ([LIFELIKE-SHA256-RECEIPTS.txt](file:///C:/Ame/lifelike-evidence/receipts/LIFELIKE-SHA256-RECEIPTS.txt)):
  - `app-debug.apk` (`164,623,208` bytes): `19CCE6488285B75476291EF51DFF798CCD3B600BFF62FBD0D533016F5BF6EEE2`
  - `app-debug-androidTest.apk` (`2,433,108` bytes): `5A91F32572FE50767724BADF2F8DC8F8B08E77998F318656FDC3727BA52B17B8`
  - `app-release-unsigned.apk` (`106,370,679` bytes): `DF44C646107FCF65821D03D3C7AB2A544799542A5702D1AFE94ED57D4C3B3F27`

---

## 4. Open Owner Listening & Manual Verification Gates

Per Operation LIFELIKE Section 07, completion remains **pending owner acceptance** after Zarro tests the installed S24 build directly across:
1. Live microphone responsiveness, pause preservation, Indian English, and mixed-language accuracy in the Chat UI.
2. Conversational expressiveness and emotional text accuracy in everyday usage.
3. Side-by-side listening comparison of [lifelike_manifest.txt](file:///C:/Ame/lifelike-evidence/audition_wavs/lifelike_manifest.txt) (`01–34`) vs [manifest_40.txt](file:///C:/Ame/heartbeat-evidence/manifest_40.txt).
4. Playback reliability, barge-in, and focus pause/resume behavior alongside real apps/calls.
