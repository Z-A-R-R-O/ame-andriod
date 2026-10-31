# AME for Android

AME is a minimal Android voice assistant client designed to connect to ZETRO.

**Priority:** working behavior first. Keep the interface simple; defer decorative polish.

## Current alpha scope

- Native Android application shell (Jetpack Compose).
- Push-to-talk speech recognition, started only after the user taps the microphone.
- Text input fallback.
- Android Text-to-Speech output.
- Secure WebSocket client for the AME protocol v0.1 (`wss://` + bearer token).
- In-app gateway URL/token fields, with the token kept in memory only.
- Streaming assistant events and explicit connection/session state.
- Protocol validation, increasing inbound sequence checks, and a 64 KB event-size limit.
- A backend boundary for the ZETRO conversation adapter.
- No always-on microphone, autonomous device actions, or hidden telemetry in the first alpha.

## Build

Open the project in Android Studio with JDK 17 and Android SDK Platform 35 installed, or run:

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

## Project status

This repository is the AME Android application workspace. The Android alpha compiles and its initial unit tests pass in GitHub Actions. A successful CI run builds the debug APK and publishes it as a 14-day workflow artifact.

The selected upstream reference is [WakeHermesClaw / OpenClaw Assistant](https://github.com/yuga-hashimoto/openclaw-assistant). **This repository is not yet a fork and does not contain copied upstream application source.** The upstream fork/import and license review remain separate steps. AME's ZETRO event contract is maintained in [ZETRO](https://github.com/Z-A-R-R-O/zetro). Read [the gateway boundary](docs/ZETRO-GATEWAY.md) before configuring a server. The ZETRO-side gateway adapter is not implemented or deployed yet.

## Privacy baseline

- Request microphone permission only after the user taps the mic.
- Never record in the background in this alpha.
- Do not store or transmit transcripts until a configured backend is connected and the user submits a turn.
- Device capabilities require explicit implementation, Android permissions, and approval.
