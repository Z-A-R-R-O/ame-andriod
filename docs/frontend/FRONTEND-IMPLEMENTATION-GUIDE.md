# AME — Frontend Implementation Guide (Parallel Track)

**Owner frontend branch:** `design/ame-frontend-v2`  
**Backend branch:** `refactor/ame-daily-use-m1` (and subsequent milestone branches)

## 1. Ownership Boundaries (Zero Merge Conflicts)

| Area | Owner | Backend Track |
|---|---|---|
| Layout, visual hierarchy, spacing, typography, colors, animations, icons | **Owns** | Do not touch |
| `ui/designsystem/`, `ui/theme/`, `ui/home/`, `ui/chat/`, `ui/activity/`, `ui/space/`, `ui/onboarding/` | **Owns** | Do not touch |
| `core/voice/`, `core/aora/`, `core/service/`, `core/agent/`, `core/llm/`, `core/cognition/`, `data/db/`, `cpp/` | Read via contract | **Owns** |
| `docs/frontend/FRONTEND-CONTRACT-V1.md` | Shared interface (bump version on breaking change) | Shared interface |

## 2. How to Develop UI Independently Today

1. Branch from `refactor/ame-daily-use-m1` (`8b4a8d6a795307f4c33b6425426d95cc660affeb`) into `design/ame-frontend-v2`.
2. Build new screens against `AmeUiState` and `AmeUserAction` using `AmePreviewData` inside `@Preview` functions only.
3. Never hardcode fake providers, fake transcripts, or fake success receipts inside runtime ViewModels or production defaults.
4. Keep every existing secondary route in `OpenDroidRoutes` reachable (especially `PERMISSIONS`, `MODEL_HUB`, `VOICE_AUDITION`, `CRASH_LOG`, `AUTO_REPLY_SETTINGS`, `ROUTINES`).

## 3. Non-Negotiable Safety UX Rules

- **Microphone truth:** Always render `actualMicOwner` distinctly from `micEnabledByUser` and `wakeArmed`. Never show "Listening" unless `actualMicOwner == "SPEECH_RECOGNITION"`.
- **Raw vs interpreted transcripts:** When displaying recognition results, keep `rawTranscript` inspectable separately from `interpretedIntent`.
- **Exact approvals:** Approval UI must display the exact resolved action/target/content returned by backend; never auto-approve on timeout or partial text.
- **Honest states:** Show `recoveryReason` and `availableNextActions` on errors or revoked permissions; show actual `activeAsrProvider` / `activeLlmProvider` / `activeTtsProvider`.
