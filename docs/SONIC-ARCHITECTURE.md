# A.M.E M2 — SONIC FLOW Architecture

## 1. Single Authoritative Pipeline (6 Separated Concerns)

1. **Microphone Capture Session:** Single `MicCaptureLeaseManager` / `AudioRecord` owner; bounded RAM buffer; zero inference work on the audio read thread.
2. **Speech Segment:** Detected by Silero VAD for region tracking & telemetry only. **A segment ending never closes microphone capture in `FLOW` or `PRECISION`.**
3. **Decoder Stream:** Optional provisional English preview (only when `languageCode == "en"` explicitly or `ZIPFORMER_STREAMING_EN` selected).
4. **Assistant Turn:** Governed by `AudioSessionCoordinator` (`activeTurnId`, monotonic `sessionEpoch`, centralized deadlines, stale callback rejection).
5. **Final Transcript:** Three separated representations — `RAW TRANSCRIPT` (verbatim ASR), `REFINED TRANSCRIPT` (optional punctuation/self-correction cleanup), and `ACTION INTENT` (validated semantic object).
6. **Execution Request:** Bound strictly to a finalized authorized turn with `approvalId` + `exactActionDigest`. Never triggered from partials or decoder endpoints.

## 2. Three Listening Policies (`ListeningPolicy`)

| Policy | Start | During Silence (1–10 s+) | Finalize | Cancel | Use Case |
|---|---|---|---|---|---|
| **`FLOW`** | Tap | Stays **open** (all auto-close timers disabled; bounded 180 s safety cap) | Explicit **Done** | Explicit **Cancel** (discards) | Manual dictation & long thoughts |
| **`NATURAL`** | Tap / Wake | Accuracy-first adaptive pause (`0.95–1.80 s`, respects continuation words) | Adaptive EOT or explicit **Done** | Explicit **Cancel** | Hands-free conversational queries |
| **`PRECISION`** | Press & hold | Stays **open** while held | Release | Slide/Cancel | Short noisy-room commands |

## 3. Authoritative Frontend State Contract (Additions for M2)

States exposed to the independent frontend track (`design/ame-frontend-v2`) without animation-timer fakery:
`READY`, `STARTING_MICROPHONE`, `LISTENING`, `LISTENING_DURING_SILENCE`, `TRANSCRIBING`, `FINALIZING`, `REFINING`, `THINKING`, `CLARIFICATION_REQUIRED`, `APPROVAL_REQUIRED`, `EXECUTING`, `SPEAKING`, `RECOVERABLE_ERROR`, `CANCELLED`, `MICROPHONE_UNAVAILABLE`.

Additional immutable telemetry fields: `listeningPolicy`, `lastStopReason`, `provisionalTranscript`, `stableTranscript`, `rawTranscript`, `refinedTranscript`, `audioAmplitude`, `selectedLanguage`, `actualMicOwner`.
