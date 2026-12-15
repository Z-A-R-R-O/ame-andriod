# 08 — Build, CI and release

## Build plan
Current Android workspace contains documentation only. Upstream [README](https://github.com/JMAN730/opendroid/blob/v1.0.9/README.md) specifies JDK 21, SDK 35, ./gradlew assembleDebug, output app/build/outputs/apk/debug/app-debug.apk. These are upstream instructions, not verified workspace commands. Confirm actual Gradle wrapper, build scripts, SDK/NDK/CMake needs and available variants at import. The older JDK 17 OpenClaw build instructions are not applicable by default.

CI stages: checkout pinned sources; verify toolchain and dependency locks; compile, lint, unit tests; instrumented emulator smoke; dependency/license and secret scans; package debug artifact with SHA-256 and source receipt. Pin GitHub Actions to reviewed immutable revisions; least privilege, protected environments, no secret access for untrusted PRs. Never commit keystores or passwords.

## Release controls
Proposed application ID com.zarro.ame, initial v0.1.0; verify availability and manifest references. Use stable independently generated release key; encrypted offline backup with recovery test, protected signing secrets and certificate fingerprint validation. Signing key changes require explicit migration plan; cannot upgrade an existing install signed with a different key. Keep original OpenDroid installed separately. Do not reuse upstream private keys.
Release receipt: commit/tag, upstream SHA, application ID, versionName/code, toolchain, artifact SHA-256, signing certificate SHA-256, dependency/model inventory, test report, known limitations and install instructions. Verify with apksigner and APK metadata tooling. Private beta only until distribution policy/licensing review; no upload or public publish without approval.

## Test matrix
CI: Kotlin unit, state machine, audio buffer, fake engines, policy, provider fallback, storage migration, Compose UI, emulator install/launch. Device: S24 cold/warm, standby screen-off, wake accuracy, immediate speech, multilingual dictation, IME, interruption, airplane mode, permissions revoked, boot/force-stop, battery/thermal, upgrades and rollback. Manual external actions only with disposable test accounts and explicit approval. No test claims without artifacts/logs.

## Rollback
Disable unstable feature flags; retain prior signed APK and compatible data export. Do not downgrade database destructively; schema migration tests and recovery paths. If signing or provenance mismatch, stop release, retain private diagnostics and rebuild from verified input. Publish nothing unverified.

## Revision 2 — Staged release
G1 independently signed functional alpha; G2 voice beta; G3 intelligence/second-brain beta; G4 optional extended features. See [15](15-evaluation.md). Feature availability reflects actual qualification. Optional remote job service needs separate threat model, quotas, auth, deletion, monitoring and operating-cost approval. No public release or purchases without owner approval.
