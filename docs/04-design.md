# 04 — Identity and UX

Direction: quiet premium minimalism; Apple-level attention to detail, not a copy of iOS or sci-fi neon. Native Compose, Material accessibility semantics, restrained motion and original assets.

## Tokens (proposed)
Light: canvas #F5F4F0, surface #FFFFFF, ink #242424, muted #66645F, accent #75658F. Dark: canvas #151519, surface #222228, ink #F4F3F6, muted #B4B0BE, accent #C7B9E4. Verify contrast and dynamic color alternatives. Type: system sans or licensed variable font; 12/14/16/20/28/36 sp, honor system font scaling. Space 4/8/12/16/24/32 dp; corners 12/20/28 dp. Touch ≥48 dp. Motion 120–240 ms for feedback, 250–350 ms for transitions, reduced-motion alternative; animation never delays capture or actions.

## Screen system
| Screen | Content and behavior |
|---|---|
| Home | Greeting, input, microphone, recent context, shortcuts; explicit offline/standby state |
| Live | Large transcript, listening/thinking/speaking state, cancel, mute, accessible waveform tied to real audio |
| Island/session | Minimal native assistant session or permission-based overlay; no secure-screen capture, touch passthrough, dismissible |
| Conversation | Text and voice timeline, editable transcript, citations where available, action receipts |
| Plans | Step progress, approval sheets, cancel, retry safely, error details |
| Flow/IME | Language, raw/polished toggle, preview, undo, insert; no auto-send |
| Memory | Search, edit, consent scope, provenance, delete, export |
| Studio | Providers/models, downloads, budgets, voice, wake sensitivity, diagnostics |
| Privacy | Permissions, data routing, retention, microphone kill switch, action log |
| Routines | User-approved automation schedule and disable controls |
| Onboarding | Explain benefits then request minimum permissions one at a time; skip allowed |

Design states for every screen: loading, empty, offline, partial, permission denied, failure, cancellation and success. Keep real text and controls usable at 200% font scale, landscape and small screens; test TalkBack, contrast, dark/light, keyboard and safe insets. No decorative intro blocking startup. Branding and icon assets must be original or appropriately licensed.

## Revision 2 — Experience
See [14-experience.md](14-experience.md) for Today, Mind, Conversation, Activity and Studio, project resumption, sources, memory controls and live presence. UI tokens remain proposed; do not sacrifice speed or truthful state for decoration.
