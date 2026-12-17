# AME — OPERATION TRUE SELF II
## Official Product (AME), Personality (Ameila) & Visual Identity (Butterfly)

**Core Principle:** `ZARRO FIRST. ALWAYS. ZARRO FIRST.`

## 1. Official Identity
- **Official Product / Platform Name:** `AME` (`res/values/strings.xml` `app_name = "AME"`)
- **Conversational Personality:** `Ameila` (`she/her`; intentional spelling `Ameila`, never autocorrected to `Amelia`)
- **Verified Pronunciation:** `/əˈmeɪlə/` (`uh-MAY-luh / Ah-may-lah`), added to Kokoro custom lexicon (`assets/tts/lexicon-ame-custom.txt`: `ameila ə m ˈ eɪ l ə`) and LiteRT Kokoro eSpeak respelling rules (`SpokenTextPreparer.kt`: `uh-may-la`)
- **Recognized Addressing Aliases:** `AME`, `Ame`, `Amy` (assistant-context scoped via `SpeechUnderstandingEngine` + `PersonalDictionary` so human contacts like `"Call Amy"` / `"Call Amelia"` remain protected)
- **Preserved System Boundaries:** `applicationId = "com.zarro.ame"`, package namespace `com.opendroid.ai`, `OpenDroidDatabase`, Keystore aliases, and OpenDroid Apache-2.0 attribution remain untouched so existing user data and repository history remain compatible.

## 2. Visual Brand Mark
- Source silhouette extracted cleanly from the owner-provided asymmetric monochrome butterfly (`generate_butterfly_assets.py`):
  - Adaptive launcher background: Obsidian `#0C0D12` (`values/ic_launcher_background.xml`)
  - Monochrome themed icon: white silhouette (`drawable/ic_launcher_monochrome.xml`)
  - Dual light & dark in-app branding (`drawable/ic_ame_butterfly_dark.xml`, `drawable/ic_ame_butterfly_light.xml`, tintable `drawable/ic_ame_butterfly.xml`)
  - Status-bar notification icon (`drawable/ic_notification_ame.xml`)
  - Floating Accessibility presence widget (`OpenDroidAccessibilityService.FloatingWidgetView`) renders the butterfly path on Canvas with dynamic AURA state accents.
  - Splash, Home, About, Onboarding, Chat, Settings, Privacy, Terms, Help Center, and Logs migrated to AME / Ameila branding; obsolete `drawable/bot.png` removed.

## 3. Centralized AI Identity Enforcement
- `AmeIdentityCore` upgraded to `ame-identity-v4.0`:
  - `enforceIdentityPrompt()` upgrades legacy `[ame-identity-v2.0]`, `[ame-identity-v3.0]`, stale `You are OpenDroid` / `You are Ame` / provider-name prompts to `ame-identity-v4.0` while leaving non-conversational technical helpers (`pong`, intent routing) untouched.
  - All wrapped cloud providers (Gemini, Claude, OpenAI, etc.) and local/offline providers (Ollama, LiteRT-LM, Gemma On-Device) share `AmeIdentityCore` consistently across `complete()`, `streamComplete()`, `generate()`, new sessions, legacy sessions, and model switches.
