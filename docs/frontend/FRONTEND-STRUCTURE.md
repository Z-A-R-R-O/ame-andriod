# AME — Proposed Frontend Structure (v2)

**Branch:** `design/ame-frontend-v2` (owner-controlled)  
**Backend contract:** `docs/frontend/FRONTEND-CONTRACT-V1.md`

This structure keeps the existing Kotlin + Jetpack Compose + Material 3 + Hilt stack and organizes presentation code into clean, conflict-resistant packages aligned with the contract.

## 1. Primary Navigation (5 Destinations)

| Slot | Destination | Route | Replaces / Absorbs |
|---:|---|---|---|
| 1 | **Home** | `home` | Current `HomeScreen` — live presence, armed/capture status, quick voice/dictate entry, active turn status |
| 2 | **Chat** | `chat` | Current `ChatScreen` — conversation stream, raw/final transcript pills, inline approvals & clarification cards |
| 3 | **Activity** | `activity` | Elevates `PlanScreen` + `LogsScreen` + `NotificationHistoryScreen` into unified task/execution/receipt history |
| 4 | **Space** | `space` | Current `SpaceScreen` — Memory, Routines, Macros, and optional Social (kept secondary, never blocking core flows) |
| 5 | **Settings** | `settings` | Current `SettingsScreen` — Models, Voice, Wake/Edge, Permissions & Privacy, Diagnostics, Legal/About |

All existing secondary routes (`MODEL_HUB`, `VOICE_AUDITION`, `PERMISSIONS`, `AUTO_REPLY_SETTINGS`, `NOTIFICATION_HISTORY`, `CRASH_LOG`, `ROUTINES`, `BENCHMARK`, `SOCIAL`, `PRIVACY_POLICY`, `TERMS_OF_USE`, `HELP_CENTER`, `LICENSE`, `ABOUT`) remain accessible so no capability is lost.

## 2. Recommended Package Layout

```text
ui/
├── designsystem/          # 1. Colors, Typography, Shapes, Motion, Spacing, core buttons/cards
│   ├── AmeTokens.kt
│   ├── AmeTheme.kt
│   ├── AmeTypography.kt
│   └── components/
├── navigation/            # 2. App NavHost, 5-tab shell, secondary routes, deep-link bridge
│   ├── AmeRoutes.kt
│   └── AmeAppShell.kt
├── contract/              # Adapters mapping backend flows -> FrontendContractV1 UiState
│   ├── AmeUiState.kt      # Immutable snapshots (no Room/Android SDK types leaking into UI)
│   ├── AmeUserAction.kt   # Sealed actions mapped to backend coordinators
│   └── AmePreviewData.kt  # @Preview-only sample states (NEVER used in production paths)
├── home/                  # 3. Home destination
├── chat/                  # 4. Conversation destination (raw vs interpreted transcript, streaming)
├── voice/                 # 5. Voice interaction sheet, dictation bar, waveform, barge-in controls
├── overlay/               # 6. AORA Edge overlay UI + EdgeStudio settings panel
├── presence/              # 7. LOVQ presence canvas & motion binding
├── activity/              # 8. Activity & execution history (Plans, receipts, notification history)
├── approvals/             # 9. Exact-action approval dialog/sheet + clarification picker
├── space/                 # 10. Memory, Routines, Macros, Social tabs
├── models/                # 11. ModelHub & speech model download/availability cards
├── settings/              # 12. Settings screens & Voice Audition
├── permissions/           # 13. Permissions & privacy dashboard (live mic-off + revoke state)
├── diagnostics/           # 14. Crash logs, runtime telemetry, benchmark view
└── onboarding/            # 15. Splash, Onboarding, and error/recovery screens
```

## 3. Feature Preservation Rules

1. **Zero feature loss:** Move or wrap existing screens incrementally; never delete a working secondary route until its replacement is wired and verified.
2. **State separation:** Composables render immutable `AmeUiState` snapshots and emit `AmeUserAction` events. They never call `AudioRecord`, `WhisperCppDecoder`, `Room`, or `SharedPreferences` directly.
3. **Preview isolation:** All fake/sample states live solely in `ui/contract/AmePreviewData.kt` annotated for `@Preview` use and excluded from runtime defaults.
