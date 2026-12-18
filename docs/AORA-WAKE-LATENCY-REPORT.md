# AORA WAKE LATENCY REPORT
## P3 — Monotonic Cross-Process Wake Timeline & Prewarm Pipeline

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. End-to-End Monotonic Wake Instrumentation (`AoraLiveDiag`)

Added monotonic `SystemClock.elapsedRealtimeNanos()` cross-process stage markers across `:aora` and `:app`:

1. `AoraSentinelService.handleWakeFromSentinel`:
   - Captures `tWakeNs` at `LocalWakeWordDetector` trigger.
   - Measures synchronous standby `AudioRecord` release (`releaseMicMs`) required by Samsung Exynos AudioFlinger to avoid cross-PID capture contention.
   - Attaches `EXTRA_WAKE_DETECT_NS`, `EXTRA_RELEASE_MIC_MS`, `EXTRA_IPC_SEND_NS` to `ACTION_SENTINEL_WAKE` IPC Intent.
2. `OpenDroidService.onStartCommand` (`ACTION_SENTINEL_WAKE`):
   - Computes `ipcTravelMs = (tIpcRecvNs - tIpcSendNs) / 1e6`.
   - Calls `AudioSessionCoordinator.notifyExternalSentinelWake(phrase, wakeTail)`.
   - Logs `asrReadyMs` (`tAsrReadyNs - tIpcRecvNs`) and `totalWakeToAsrMs` (`tAsrReadyNs - tWakeNs`).

## 2. Serial Blocking Eliminations

- **Asynchronous Multi-Engine Prewarm (`LocalWhisperSpeechProvider.prewarmStreamingCompanion`):**
  - Offloaded Silero VAD initialization, Zipformer streaming companion load, and GTCRN neural denoiser prep onto dedicated `prewarmExecutor` (never queueing behind `decodeExecutor`).
  - `LocalWhisperSpeechProvider.startCapture` skips synchronous `vadPort.initialize()` when already prewarmed, cutting directly into `vadPort.reset()` + `audioSource.start()`.
- **Continuous Zero-Loss Pre-Roll:**
  - `wakeTail` (`1,400 ms` from `LLMConfig.toWakeEngineConfig()`) continues to pass directly through `AoraProcessBridge.EXTRA_WAKE_TAIL_FLOATS` -> `RoutedSpeechRecognitionEngine.acceptWakePreRoll` -> `LocalWhisperSpeechProvider` before live mic frames arrive.

## 3. Baseline vs Live S24 Qualification Status

- **Observed Baseline (`08cd8e8` / `AlwaysAliveS24QualificationTest`):** `kwsInitMs=1079 ms`, `decodeAvgMs=41.2 ms` (`3/3` positive wake assets, `0` conversation false triggers, `0` echo triggers).
- **Post-Instrumentation Live S24 `totalWakeToAsrMs`:** **PENDING S24 RECONNECTION** (phone battery depleted at `6%` before interactive wake-timeline ADB capture could run on updated APK).
