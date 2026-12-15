# Previous AME Android alpha plan

Archived verbatim from the initial workspace README for context; superseded as the proposed primary foundation by ADR-001. No existing ZETRO code is removed.

# AME for Android

AME is a minimal Android voice assistant client designed to connect to ZETRO.

**Priority:** working behavior first. Keep the interface simple; defer decorative polish.

## Current alpha scope

- Native Android application shell (Jetpack Compose).
- Push-to-talk speech recognition, started only after the user taps the microphone.
- Text input fallback.
- Android Text-to-Speech output.
- Explicit connection state and a backend boundary for ZETRO integration.
- No always-on microphone, autonomous device actions, or hidden telemetry in the first alpha.

## Build

Open the project in Android Studio with JDK 17 and Android SDK Platform 35 installed, or run:

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

## Project status

This repository is the AME Android application workspace. It is currently bootstrapping its own Android foundation.

The selected upstream reference is [WakeHermesClaw / OpenClaw Assistant](https://github.com/yuga-hashimoto/openclaw-assistant). **This repository is not yet a fork and does not contain copied upstream source.** The upstream fork/import and license review remain separate steps. AME's ZETRO event contract is maintained in [ZETRO](https://github.com/Z-A-R-R-O/zetro).

## Privacy baseline

- Request microphone permission only after the user taps the mic.
- Never record in the background in this alpha.
- Do not store or transmit transcripts until a configured backend is connected and the user submits a turn.
- Device capabilities require explicit implementation, Android permissions, and approval.
