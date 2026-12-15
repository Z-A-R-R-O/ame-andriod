# 05 — Feather performance and validation

Budgets below are proposed engineering targets, NOT measurements. Adjust only with recorded baseline, trade-off and owner review.

| Metric | Initial target | Measurement |
|---|---|---|
| Wake reaction | p95 ≤300 ms | End of wake phrase to detector event, local, warm |
| Listening feedback | p95 ≤500 ms | End of wake phrase to visual/haptic acknowledgment |
| Cold app startup | p95 ≤1.5 s | Process cold launch to first usable input; no model loading |
| First partial STT | p95 ≤800 ms | Speech onset to meaningful partial; streaming engine |
| End-of-speech to final STT | p95 ≤1.5 s | 5–10 s utterance, named installed model |
| Barge-in | p95 ≤250 ms | User speech onset to playback stop |
| Standby memory | ≤80 MB PSS | Listener-only steady state; also record total app PSS |
| Standby battery overhead | ≤3 percentage points/24 h | Matched baseline with wake disabled vs enabled, repeated |
| Offline wake | 100% network independent | Airplane-mode test; accuracy separately |
| False wakes | ≤1 / 8 h target | Background speech/music corpus and real use |
| Wake recall | ≥95% target | Balanced phrase/accent/noise sample set |

## Protocol
Record model, device variant, OS, build SHA, settings, provider, battery state, network, screen state, ambient noise and temperature. At least 30 latency samples each cold/warm; report p50/p95/max and failures, not only averages. Measure screen-on/off, Doze, reboot, low battery, thermal throttling, background restrictions, airplane mode and Bluetooth. Repeat 24 h battery runs with similar radio/screen conditions; disclose variability. Use Macrobenchmark, Perfetto, dumpsys meminfo/batterystats and in-app monotonic event tracing with no transcript content. Emulator only for CI smoke; physical S24 required for final wake/battery/thermal claims.

## Optimization
Lazy initialize Hilt dependencies and model runtime; unload after configurable idle timeout; no permanent CPU wake locks; use bounded ring buffer and cooperative cancellation. Benchmark process split instead of assuming lower RAM. Download models separately with hash, version, free-space check, cancel/pause and rollback. Use R8/resource shrinking only after regression tests; inspect native ABI and APK size. Respect Android/OEM restrictions; expose degraded mode rather than silently keeping mic active. Preserve agent reliability and privacy over speed.

## Revision 2 — Runtime measurement
Separate standby, model load, inference, network, tools and first audible output; benchmark time-to-first-token/audio and total task latency by route. Do not promise cloud latency or local large-model quality. Budget and unload heavy models separately; measure full-app PSS as well as listener. [15-evaluation.md](15-evaluation.md) adds quality and cost gates.
