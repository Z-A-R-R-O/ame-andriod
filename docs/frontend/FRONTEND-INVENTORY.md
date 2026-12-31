# AME — Frontend Inventory (Phase 0 Baseline)

**Recorded:** 2026-12-31  
**Backend baseline branch:** `refactor/ame-daily-use-m1` (`8b4a8d6a795307f4c33b6425426d95cc660affeb`)  
**Recommended frontend branch:** `design/ame-frontend-v2`

This inventory catalogs the existing native Kotlin/Compose UI under `upstream/opendroid/app/src/main/java/com/opendroid/ai/` without modifying any presentation code. Status tags distinguish **Functional** (wired and used in daily flows), **Partially functional** (implemented with pending qualification or incomplete states), and **Experimental** (prototype/studio/secondary surface).

## 1. Navigation & Entry Routes (`ui/Navigation.kt`)

| Route Constant | Route String | Destination Composable | ViewModel | Status |
|---|---|---|---|---|
| `OpenDroidRoutes.SPLASH` | `splash` | `SplashScreen` (`ui/screens/SplashScreen.kt`) | `StartupViewModel` | Functional |
| `OpenDroidRoutes.ONBOARDING` | `onboarding` | `OnboardingScreen` (`ui/screens/OnboardingScreen.kt`) | `OnboardingViewModel` | Functional |
| `OpenDroidRoutes.MAIN` | `main` | `MainDashboard` (`ui/Navigation.kt`) | `HomeViewModel` + tab VMs | Functional |
| `OpenDroidRoutes.BENCHMARK` | `benchmark` | `BenchmarkScreen` (`ui/screens/BenchmarkScreen.kt`) | `SettingsViewModel` | Experimental |
| `OpenDroidRoutes.VOICE_AUDITION` | `voice_audition` | `VoiceAuditionScreen` (`ui/screens/VoiceAuditionScreen.kt`) | `VoiceAuditionViewModel` | Partially functional |
| `OpenDroidRoutes.MODEL_HUB` | `model_hub` | `ModelHubScreen` (`ui/screens/ModelHubScreen.kt`) | `ModelHubViewModel` | Partially functional |
| `OpenDroidRoutes.PRIVACY_POLICY` | `privacy_policy` | `PrivacyPolicyScreen` (`ui/screens/PrivacyPolicyScreen.kt`) | None (static) | Functional |
| `OpenDroidRoutes.TERMS_OF_USE` | `terms_of_use` | `TermsOfUseScreen` (`ui/screens/TermsOfUseScreen.kt`) | None (static) | Functional |
| `OpenDroidRoutes.HELP_CENTER` | `help_center` | `HelpCenterScreen` (`ui/screens/HelpCenterScreen.kt`) | None (static) | Functional |
| `OpenDroidRoutes.LICENSE` | `license` | `LicenseScreen` (`ui/screens/LicenseScreen.kt`) | None (static) | Functional |
| `OpenDroidRoutes.ABOUT` | `about` | `AboutScreen` (`ui/screens/AboutScreen.kt`) | None (static) | Functional |
| `OpenDroidRoutes.AUTO_REPLY_SETTINGS` | `auto_reply_settings` | `AutoReplySettingsScreen` (`ui/screens/AutoReplySettingsScreen.kt`) | `AutoReplyViewModel` | Partially functional |
| `OpenDroidRoutes.NOTIFICATION_HISTORY` | `notification_history` | `NotificationHistoryScreen` (`ui/screens/NotificationHistoryScreen.kt`) | `NotificationHistoryViewModel` | Functional |
| `OpenDroidRoutes.PERMISSIONS` | `permissions` | `PermissionsScreen` (`ui/screens/PermissionsScreen.kt`) | Context / permission checks | Functional |
| `OpenDroidRoutes.CRASH_LOG` | `crash_log` | `CrashLogScreen` (`ui/screens/CrashLogScreen.kt`) | `CrashLogViewModel` | Functional |
| `OpenDroidRoutes.ROUTINES` | `routines` | `RoutinesScreen` (`ui/screens/RoutinesScreen.kt`) | `RoutineViewModel` | Partially functional |
| `OpenDroidRoutes.SOCIAL` | `social` | `SocialScreen` (`ui/screens/SocialScreen.kt`) | `SocialViewModel` | Experimental |

### Dashboard Tabs (`sealed class Screen` in `ui/Navigation.kt`)

| Tab | Route | Screen File | Current ViewModel | Visible in Bottom Bar | Status |
|---|---|---|---|---|---|
| `Screen.Home` | `home` | `ui/screens/HomeScreen.kt` | `HomeViewModel` | Yes (1/5) | Functional |
| `Screen.Chat` | `chat` | `ui/screens/ChatScreen.kt` | `ChatViewModel` | Yes (2/5) | Functional |
| `Screen.Plan` | `plan` | `ui/screens/PlanScreen.kt` | `PlanViewModel` | Yes (3/5 — labeled "Tasks") | Partially functional |
| `Screen.Space` | `space` | `ui/screens/SpaceScreen.kt` | `MemoryViewModel`, `SocialViewModel`, `MacroViewModel`, `HistoryViewModel` | Yes (4/5) | Partially functional |
| `Screen.Settings` | `settings` | `ui/screens/SettingsScreen.kt` | `SettingsViewModel` | Yes (5/5) | Functional |
| `Screen.Memory` | `memory` | `ui/screens/MemoryScreen.kt` | `MemoryViewModel` | Via Space | Partially functional |
| `Screen.Social` | `social` | `ui/screens/SocialScreen.kt` | `SocialViewModel` | Via Space / Route | Experimental |
| `Screen.Macros` | `macros` | `ui/screens/MacrosScreen.kt` | `MacroViewModel` | Via Space | Partially functional |
| `Screen.History` | `history` | `ui/screens/LogsScreen.kt` | `HistoryViewModel` | Via Space | Functional |

### Social Sub-Tabs (`ui/screens/social/`)

All **Experimental** (accessible via `SocialScreen` / `SocialViewModel`):
- `SocialOverviewTab.kt`
- `SocialAccountsTab.kt`
- `SocialAnalyticsTab.kt`
- `SocialCalendarTab.kt`
- `SocialCampaignsTab.kt`
- `SocialCommentsTab.kt`
- `SocialContentTab.kt`
- `SocialInboxTab.kt`
- `SocialReportsTab.kt`
- `SocialSettingsTab.kt`

## 2. Screen Details & Backend Coupling

| Screen (exact path under `app/src/main/java/com/opendroid/ai/`) | Purpose | ViewModel | Key User Actions | Backend State Source | Qualification |
|---|---|---|---|---|---|
| `ui/screens/HomeScreen.kt` | Primary voice/presence home, quick prompts, edge handle status | `HomeViewModel` | Tap-to-talk, open Chat/Tasks/Settings, toggle mic/edge | `experienceState`, `AudioSessionSnapshot` | Pending S24 M0/M1 |
| `ui/screens/ChatScreen.kt` | Text + voice conversation, streaming replies, inline plan/action cards | `ChatViewModel` | Send text, dictate, stop speaking, cancel, retry, approve/deny | `AudioSessionCoordinator`, agent/LLM flows | Pending S24 M0/M1 |
| `ui/screens/PlanScreen.kt` | Multi-step task plan progress, step approval & execution receipts | `PlanViewModel` | View steps, approve/cancel/retry plan | Plan DB / agent loop | Partially functional |
| `ui/screens/SpaceScreen.kt` | Hub for Memory, Social, Macros, Logs, Routines | Multi-VM | Navigate/switch workspace sections | Combined Space VMs | Partially functional |
| `ui/screens/SettingsScreen.kt` | Global settings, voice/wake/ASR/LLM/Edge/privacy config | `SettingsViewModel` | Toggle wake/mic/theme, select models, navigate sub-screens | `SettingsRepository`, `AlwaysAliveHealthStore` | Functional (needs M1 contract cleanup) |
| `ui/screens/ModelHubScreen.kt` | On-device model catalog, downloads, integrity status | `ModelHubViewModel` | Download, verify, select, delete local models | `OnDeviceModelRegistry`, `ModelRepository` | Partially functional |
| `ui/screens/VoiceAuditionScreen.kt` | Audition TTS voices (Kokoro / OmniVoice) | `VoiceAuditionViewModel` | Preview voices, select active voice | `VoiceAuditionCatalog`, TTS engines | Partially functional |
| `ui/screens/PermissionsScreen.kt` | Runtime & special Android permissions checklist | Context checks | Grant mic, overlay, accessibility, notification listener | Android `PackageManager` / Settings intents | Functional |
| `ui/screens/AutoReplySettingsScreen.kt` | Notification auto-reply rules & toggles | `AutoReplyViewModel` | Enable/edit rules, manage contacts | Auto-reply Room/prefs | Partially functional |
| `ui/screens/NotificationHistoryScreen.kt` | Observed notification log | `NotificationHistoryViewModel` | View/clear history | `notificationDao` | Functional |
| `ui/screens/CrashLogScreen.kt` | Local crash log viewer | `CrashLogViewModel` | View/export/clear crash logs | Local crash store | Functional |
| `ui/screens/RoutinesScreen.kt` | Scheduled/trigger routines | `RoutineViewModel` | Create/toggle/delete routines | Routine DB | Partially functional |
| `ui/screens/MemoryScreen.kt` | Memory entries inspection & management | `MemoryViewModel` | Search/delete/inspect memory | `MnemosyneDao` | Partially functional |
| `ui/screens/MacrosScreen.kt` | Recorded/scripted macros | `MacroViewModel` | Create/run/delete macros | Macro DB | Partially functional |
| `ui/screens/LogsScreen.kt` | Execution/history logs | `HistoryViewModel` | Filter/view action history | History DB | Functional |
| `ui/screens/BenchmarkScreen.kt` | Local benchmark runner & metrics viewer | `SettingsViewModel` | Run benchmark diagnostics | Diagnostics/provider telemetry | Experimental |
| `ui/screens/OnboardingScreen.kt` | First-run setup & permissions intro | `OnboardingViewModel` | Complete onboarding steps | `SettingsRepository` | Functional |
| `ui/screens/SplashScreen.kt` | Launch animation & profile gate | `StartupViewModel` | Auto-route to Onboarding or Main | `StartDestination` | Functional |

## 3. Reusable Components, Overlays & Presence Surfaces

| File | Role | Notes |
|---|---|---|
| `ui/components/AmeComponents.kt` | Core shared cards, buttons, headers | Shared design primitives |
| `ui/components/AmeMarkdown.kt` | Markdown message renderer | Used in Chat |
| `ui/components/AmePresenceIndicator.kt` | Animated voice/agent presence indicator | Reflects `AudioSessionState` |
| `ui/components/ContactPickerCard.kt` | Inline contact disambiguation card | Action target confirmation |
| `ui/components/PlanStepCard.kt` | Plan step progress & receipt card | Used in Chat/Plan |
| `ui/components/SocialCharts.kt` | Charts for Social analytics | Experimental |
| `ui/components/SpeechModelManagerPanel.kt` | Inline ASR/VAD model download/status panel | Embedded in Settings |
| `ui/components/VoiceInteractionSheet.kt` | Voice interaction bottom sheet | Partial/final transcript, mic & stop controls |
| `ui/lovq/EdgeStudioSection.kt` | AORA Edge appearance/behavior controls | Embedded in Settings |
| `ui/lovq/LovqAssetStore.kt` | LOVQ presence visual assets loader | Asset lookup |
| `ui/lovq/LovqFaceCanvas.kt` | LOVQ animated presence face + `InAppEdgeOverlay` | In-app overlay shell |

## 4. Theme, Typography & Design Tokens (`ui/theme/`)

- `ui/theme/AmeDesignSystem.kt` — spacing, radii, motion helpers (`rememberReducedMotionEnabled`), design tokens
- `ui/theme/Color.kt` — `DarkPalette`, `LightPalette`, `LocalOpenDroidColors`, `AppTheme.colors`
- `ui/theme/Theme.kt` — `OpenDroidTheme`, `enableOpenDroidEdgeToEdge` (API 26–36 transparent bar handling)
- `ui/theme/Type.kt` — `Typography` scale

## 5. ViewModels (`ui/viewmodel/`)

All 17 files:
- `AutoReplyViewModel.kt`
- `ChatViewModel.kt`
- `CrashLogViewModel.kt`
- `HistoryViewModel.kt`
- `HomeViewModel.kt`
- `MacroViewModel.kt`
- `MemoryViewModel.kt`
- `ModelHubViewModel.kt`
- `NotificationHistoryViewModel.kt`
- `OnboardingViewModel.kt`
- `OptimisticConfigSaver.kt` *(helper)*
- `PlanViewModel.kt`
- `RoutineViewModel.kt`
- `SettingsViewModel.kt`
- `SocialViewModel.kt`
- `StartupViewModel.kt`
- `VoiceAuditionViewModel.kt`

## 6. Android Overlays, Voice Services & System Surfaces

| File | Surface Type | Notes |
|---|---|---|
| `core/aora/AoraEdgeOverlayService.kt` | `SYSTEM_ALERT_WINDOW` edge overlay | Independent `:aora` / overlay service |
| `core/aora/AoraExperienceController.kt` | Overlay state & gesture controller | Drives `InAppEdgeOverlay` and system overlay |
| `core/aora/AoraModelsAndState.kt` | Overlay config & state models | Shared between app and overlay |
| `core/aora/AoraOverlayNavigationBridge.kt` | Pending deep-link bridge into `MainDashboard` | Consumed in `Navigation.kt` |
| `core/aora/AoraProcessBridge.kt` | Cross-process IPC bridge | `:aora` ↔ main process |
| `core/aora/AlwaysAliveHealthStore.kt` | Durable mic-off & health persistence | M1 hardened (`aora_mic_safety_state.v1`) |
| `core/aora/LumenRenderer.kt` | Perimeter glow renderer | Reactive lighting |
| `core/service/AmeVoiceInteractionService.kt` | System `VoiceInteractionService` | Optional assistant role |
| `core/service/AoraSentinelService.kt` | Foreground wake-standby service | M1 hardened against mic-off/revocation |
| `core/service/OpenDroidService.kt` | Main foreground agent/audio service | Notification controls |
| `core/service/OpenDroidNotificationListener.kt` | Notification listener service | Auto-reply & history |
| `core/service/BootReceiver.kt` | Boot restart receiver | M1 gated by `SentinelMicStartPolicy` |
| `core/service/ForegroundStart.kt` | Safe foreground service starter | API 26–36 compatibility |
