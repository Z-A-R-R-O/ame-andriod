# AME — SONIC REBUILD Test Corpus & Audio Replay Harness

**Status:** Preparation ready — **awaiting owner-spoken English, Tamil, and Tanglish recordings on S24.**  
**Priority:** Speech accuracy over latency.

## 1. Failure Taxonomy (Recorded Per Attempt)

| Code | Definition |
|---|---|
| `CLIP_LEAD` | Leading syllable/word lost during wake-to-command or tap-to-talk handoff |
| `CLIP_TAIL` | Final word(s) cut off before speaker finished |
| `PREMATURE_END` | Endpointing closed while speaker paused mid-utterance |
| `HALLUCINATION` | Spurious text emitted during silence, noise, or filler breath |
| `WRONG_INTENT` | Action executed when dictation/question was intended, or wrong target/negation ignored |
| `SCRIPT_DRIFT` | Tanglish/Tamil utterance transliterated or translated inconsistently with expected intent |

## 2. Evaluation Corpus Structure (Target: >= 30 Total Per Qualified Route)

Record real owner-spoken `.wav` files (16 kHz mono PCM, dry close-mic + ambient room noise) stored **outside Git** (private corpus path) with a JSON manifest matching this schema:

```json
{
  "id": "ta-cmd-001",
  "language": "ta-en",
  "category": "wake_command",
  "expected_transcript": "WhatsApp open pannu",
  "expected_intent": "OPEN_APP",
  "expected_target": "com.whatsapp",
  "should_execute": true,
  "has_mid_pause_ms": 600,
  "environment": "quiet_room"
}
```

### Prompt Matrix

| Bucket | Language | Count | Examples / Edge Cases |
|---|---|---:|---|
| Direct commands | English | 6 | "Open WhatsApp", "Set a timer for 5 minutes", "Turn on flashlight" |
| Wake + immediate command | English | 6 | "Hey Ame open camera", "Hey Ame check battery" (verify leading words survive) |
| Paused speech / endpointing | English | 6 | Natural 500–900 ms mid-sentence pause ("Send a message to... Amma saying I'm home") |
| Negation & correction | English | 4 | "Don't open WhatsApp, open Messages", "Cancel that, actually check weather" |
| Tamil commands & questions | Tamil | 6 | Everyday spoken Tamil app opens, time/weather questions, short dictation |
| Tanglish commands & dictation | Tanglish | 6 | "WhatsApp open pannu", "5 minutes timer podu", "Indha note la save pannu — meeting naalaiku" |
| Silence / background noise | None | 6 | 3–10 s room tone, fan noise, TV bleed, breath/cough (hallucination gate) |

## 3. Audio Replay Harness Design

Deterministic offline replay without re-recording every iteration:

1. **Input:** 16 kHz mono PCM `.wav` + JSON manifest above.
2. **Runner:** Feeds audio frames in fixed 20 ms chunks (320 samples) through:
   - VAD / adaptive endpointing (`SonicUltraEndpoint`)
   - Wake-to-command ring-buffer handoff (for `wake_command` bucket)
   - `WhisperCppDecoder` (pinned model + actual backend logged)
   - Intent classifier / `ReflexFastActionRouter`
3. **Metrics emitted (CSV/JSON):**
   - Exact transcript, normalized WER / CER, leading-word survival flag
   - Endpoint close timestamp vs. true speech-end timestamp (ms delta)
   - Failure taxonomy tags (`CLIP_LEAD`, `CLIP_TAIL`, `PREMATURE_END`, `HALLUCINATION`, `WRONG_INTENT`, `SCRIPT_DRIFT`)
   - Denominator (total attempts), success count, failure count, p50/p95 monotonic latency (for successful attempts only)
4. **Privacy rule:** Keep raw owner audio and full diagnostic transcripts out of Git and diagnostic logs. Only aggregate metrics, IDs, and pass/fail codes are committed.
