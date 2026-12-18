# AORA Android & Samsung Galaxy S24 Compatibility Guide

## 1. Supported Execution Paths
1. **Standard Compliant Foreground Sentinel (`AoraSentinelService`):**
   - Declared with `android:foregroundServiceType="microphone"` and `android:process=":aora"`.
   - Must be enabled/started while AME is in the foreground (Settings or Voice Sheet), or from a user-initiated notification/assistant interaction, per Android 14–17 background microphone FGS restrictions.
   - Provides persistent silent low-priority notification (`Ameila · Active Listening Ready`) with one-tap **Pause** and **Mic Off** actions.
2. **Public Digital Assistant Integration (`RoleManager.ROLE_ASSISTANT`):**
   - Implemented via `AmeVoiceInteractionService` and `AmeVoiceInteractionSessionService`.
   - Users can assign AME as their system Digital Assistant from Settings (**Set Default Assistant**) to invoke Ameila quickly via system gestures while preserving all Android keyguard protections.
3. **Boot Startup Behavior (`BootReceiver`):**
   - On `BOOT_COMPLETED`, Android 15–17 restricts silent background starting of `microphone` foreground services for ordinary third-party apps unless granted system exemption or assistant status. `BootReceiver` safely attempts start inside `runCatching` and fails closed cleanly without crashing if restricted by OS policy.
4. **Samsung One UI Battery Optimization ("Sleeping / Deep Sleeping Apps"):**
   - One UI Aggressive App Standby may throttle background services unless the user sets **AME -> Battery -> Unrestricted**. Settings provides a direct shortcut (**Battery Settings**) using public `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`.

## 2. Explicit OS Limitations (Honest Disclosure)
- **No Always-On Hardware DSP Hotword:** Third-party APKs cannot load models onto Samsung/Exynos `SoundTrigger` DSP without privileged OEM permissions (`CAPTURE_AUDIO_HOTWORD`).
- **No Screen-Off Wake After OS FGS Timeout Without User Exemption:** On Android 14+, screen-off continuous listening requires compliant active FGS + battery optimization exemption configured explicitly by Zarro.
- **No Biometric / Lock-Screen Bypass:** Optional `OwnerVoiceProfile` is strictly an anti-stranger convenience filter on standalone `"Ame"`, never an authentication credential. When `KeyguardManager.isKeyguardLocked` is true, sensitive device actions stay blocked.
