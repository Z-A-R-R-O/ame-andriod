# 09 — Decisions, evidence and open questions

## ADR-001 — OpenDroid foundation
Status: selected by owner, implementation pending. Reason: hands-on preference over original JARVIS; reusable autonomous Android agent architecture. Private Android workspace is Z-A-R-R-O/ame-andriod; existing Z-A-R-R-O/Ame is a separate web project, and ame-upstream contains older OpenClaw/ZETRO work. Keep both untouched. Preserve prior alpha plan in history. ZETRO remains optional; protocol compatibility not assumed.

## ADR-002 — Voice and standby
Status: proposed. Separate lightweight wake processing from active intelligence; local wake only; prefer supported assistant APIs, use foreground fallback, no bypass. Process split and exact models require spikes. Targets in 05 are proposed.

## ADR-003 — UI and independence
Status: proposed. Native Compose complete redesign, independent app ID/key and original branding; keep upstream functionality and licenses. Owner review before final tokens and voice selection.

## Evidence checked 2026-12-16
- [Upstream README at v1.0.9](https://github.com/JMAN730/opendroid/blob/v1.0.9/README.md) — documented features, architecture, JDK 21/SDK 35.
- [Upstream manifest at v1.0.9](https://github.com/JMAN730/opendroid/blob/v1.0.9/app/src/main/AndroidManifest.xml) — existing service and permission declarations.
- [Upstream license](https://github.com/JMAN730/opendroid/blob/v1.0.9/LICENSE) — Apache 2.0; preserve copyright, license, applicable NOTICE, change markings, audit dependencies and trademarks.
- [Android workspace main](https://github.com/Z-A-R-R-O/ame-andriod/tree/main) — prior alpha README; no app source present at inspection.
- [Older upstream build](https://github.com/Z-A-R-R-O/ame-upstream/blob/main/BUILDING.md) — OpenClaw Assistant, JDK 17, not the selected foundation.
- Platform reference for implementation verification: [VoiceInteractionService](https://developer.android.com/reference/android/service/voice/VoiceInteractionService), [foreground service restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start), [IME](https://developer.android.com/develop/ui/views/touch-and-input/creating-input-method).

Not verified: exact upstream tag commit, Gradle file locations (two guessed Kotlin DSL paths returned 404), individual voice source implementation, model licenses, build success, runtime privacy, performance or assistant role feasibility. No implementation or APK produced by this documentation change. Do not treat design targets as measured results.

## ADR-004 — Project Symbiosis
Status: owner direction confirmed; implementation proposed. Ame is a second brain and virtual partner, not solely a task assistant. Prior Project Awakening docs retained as foundation. Add personal knowledge, goals, project continuity, reflection and consented proactivity; user autonomy and privacy central. Global AI capabilities are staged and provider-specific; no feature parity guarantee. Official references checked 2026-12-16: [OpenAI Realtime](https://developers.openai.com/api/docs/guides/realtime), [Gemini Live](https://docs.cloud.google.com/gemini/platform/models/live-api), [Claude PDF](https://platform.claude.com/docs/en/build-with-claude/pdf-support), [Android FGS](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start), [Android 17 background audio](https://developer.android.com/about/versions/17/changes/bg-audio). No API accounts, pricing, models or runtime integrations tested. Navigation, data schema, stage naming and candidate providers are proposed engineering decisions.
