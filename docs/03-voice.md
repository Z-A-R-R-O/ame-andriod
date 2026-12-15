# 03 — Pulse / Flow / Lingua / Voice

## Pulse — always-ready, low-power
Opt-in wake phrases “Ame” and “Hey Ame”; tune short-word threshold separately because ordinary speech can trigger it. Test pronunciations and accents, false activations from TV/music and Ame's own voice. Prefer Android default assistant role/VoiceInteractionService when supported; investigate available hotword APIs and hardware support on S24. Alternative: user-started microphone foreground service with persistent notification, explicit permissions and stop action. No background microphone restart bypass. Boot receiver restores configuration and exposes a lawful resume path; do not promise mic startup after reboot, force-stop, Doze or OEM kill. Manual tap, assistant invocation, widget/quick settings where supported are fallbacks.

Use local wake detector with low-power processing, a short volatile ring buffer (initial 1–2 s, subject to privacy/performance tests) and voice activity detection. Discard standby audio continuously; only post-activation command and necessary overlap are sent to STT. Never write standby audio to disk or network. Show listening status immediately; don't play a long acknowledgement that blocks speech.

## Flow — system-wide voice input
Capture one mono PCM stream; choose device-supported rate and resample as needed (16 kHz candidate for STT). Handle audio focus, Bluetooth, calls, permission revocation, noisy rooms, interruptions and backpressure. Pipeline: capture → VAD/noise handling → incremental STT → endpoint → final transcript → optional formatter → editable preview/intent. Chunked Whisper inference is not true native streaming; evaluate streaming recognizer for partials plus final Whisper pass. Avoid dropped or duplicate words at boundaries. Tune endpoint based on utterance, support long dictation and manual stop. Preserve raw text in session; user can undo formatting.
Modes: Raw (verbatim), Flow (punctuation, fillers and explicit self-corrections; preserve facts/names/numbers/negation), Command (separate explicit intent gate). Dictation defaults to text, never executes embedded commands. IME uses InputConnection with explicit insertion; do not read secure/password fields or clipboard by default; never auto-send. Optional cloud STT/formatter requires consent and clearly identified provider. No cloud fallback in offline-only mode.

## Lingua
Initial benchmark: English, Tamil, Tanglish; next Hindi, Tagalog and French, then Japanese/Korean as models qualify. Allow auto-detect, manual override and per-session preferred languages; code-switch without forced translation. Preserve proper names, dates, numbers and mixed scripts; user-select transliteration/translation separately. Separate transcription language, UI locale and TTS voice selection. Localize resources, layouts, plural forms, accessibility and RTL where applicable. Evaluate word/character error rate and semantic command success independently; don't claim all languages are equal quality.

## Voice
Streaming TTS where supported, expressive feminine voice chosen by owner, adjustable pace and voice; no impersonation or cloned voices without appropriate rights. Local Android TTS or qualified lightweight engine fallback; premium cloud TTS opt-in. Sentence buffering and cancellation on barge-in; investigate echo cancellation, audio focus, headset route changes and self-trigger rejection. Continuous follow-up is time-bounded and visibly active. No always-open conversational mic by default.
 
## Candidates (not approved dependencies)
- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx): keyword spotting, streaming STT, VAD and TTS.
- [whisper.cpp](https://github.com/ggml-org/whisper.cpp): multilingual local final STT, benchmark quantized models.
- [Dictus](https://github.com/getdictus/dictus-android): IME reference; audit licensing before reuse.
- Wispr Flow: behavioral quality reference only, no proprietary assets/code.

Spike candidates independently, check code/model licenses, APK size, ABI, latency, memory, offline performance and reproducible model checksums. Keep fallback engines behind stable interfaces.

## Acceptance
Wake without network; capture immediate commands with no leading-word loss in ≥95% of scripted trials; 100 positive and 100 negative wake samples per phrase minimum, plus 8-hour background false-wake session. Initial target ≥95% intended wakes and ≤1 false wake per 8 h (tune on real device); no background audio egress. Barge-in stops speech within 250 ms p95 target. Validate long dictation, 30+ mixed-language utterances, numeric/contact fidelity, calls/Bluetooth, mic revoked, lock screen and offline. More metrics in 05-performance.md.

## Revision 2 — Live companion
Compare cascaded STT→LLM→TTS with qualified realtime audio APIs for interruption, natural turn-taking and first audio. Cloud audio only during explicit active session with indicator and budget; opt-in camera/screen separately. Fallback to cascaded/local voice or text. Hey Ame is default candidate; short Ame opt-in separately until false-wake gate met. Preserve continuity without keeping cloud microphone open.
