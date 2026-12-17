# AME-002 — ORIGIN: Local On-Device Intelligence Runtime

**Product:** AME (`com.zarro.ame`)  
**Engine Wrapper:** [`OriginLocalEngine.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/OriginLocalEngine.kt)  
**Underlying Runtime:** `com.google.ai.edge.litertlm` (`0.14.0`) reused via [`LiteRTLMProvider.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/llm/providers/LiteRTLMProvider.kt)

---

## 1. Compatibility Fix Discovered & Verified on Galaxy S24

During initial live instrumentation on `SM-S921B`, `litertlm-android:0.14.0`'s Flow wrapper (`Conversation.sendMessageAsync(prompt)`) threw `java.lang.NoSuchMethodError: SendChannel.close$default` against the project's newer `kotlinx-coroutines` runtime.

- **Root fix applied:** `LiteRTLMProvider.NativeSession.textChunks(prompt)` was rewritten using `callbackFlow` around the binary-compatible callback overload `conversation.sendMessageAsync(prompt, MessageCallback, emptyMap())`.
- **Outcome:** Crash eliminated cleanly on physical ARM64 Android hardware.

---

## 2. Staged Model & Integrity

- **Model ID:** `qwen-2.5-0.5b-it-litert` (`Qwen 2.5 0.5B-it (LiteRT)`)
- **Artifact:** `Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task`
- **Verified Size:** `546,660,344` bytes
- **SHA-256:** `e608953f169aeb1bd7b9155fec2559825e08453fc209b84eda3a781ed0452fd2` (bit-for-bit matched against pinned Hugging Face revision `6c237a59eedeb06a821b21f0a59b03d346ac8bc3` and validated via `ModelArtifactVerifier`).

---

## 3. Physical Galaxy S24 (`SM-S921B`, `RZCX10CZKRZ`) Measurements

Measured via `OriginAndPrismS24InstrumentedTest.originQwen05BRunsGenuineOfflineGenerationWithRealTelemetryOnS24`:

| Run | Wall Latency | TTFT | Total Gen | Output (~tokens) | Decode Speed | Total PSS | Thermal Status |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| Cold Engine Init + Prompt | `4726 ms` | `4237 ms` | `4661 ms` | `16` | `35.4 tok/s` | `1035.2 MB` | `0 (NONE)` |
| Warm Cached Engine Prompt | — | `2650 ms` | `2764 ms` | `5` | `35.1 tok/s` | `1038.7 MB` | `0 (NONE)` |

- Warm sample output observed cleanly offline: `"Two plus two is four."`
- Cold sample output showed occasional byte-level BPE decoded tokens around trailing emojis (e.g. `Ġ`/`ðŁĮŁ`) emitted by upstream `Qwen2.5-0.5B` tokenizer decoding; documented openly for future tokenizer post-filtering rather than masked.
