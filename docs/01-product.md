# 01 — Product requirements

Status: proposed specification, 2026-12-16. Primary device: Samsung Galaxy S24; confirm OS, RAM and thermal conditions during qualification.

## Vision
Ame is a personal Android intelligence layer, not a reskinned chatbot. She is charming, warm and concise; supports independent decision-making, flags mistakes constructively, and respects the owner's boundaries. ZARRO FIRST means prioritize the owner's stated goals, privacy and wellbeing, not unconditional compliance or manipulation.

## Core journeys
| ID | Journey | Acceptance |
|---|---|---|
| P01 | Say “Hey Ame, open calendar” with display on | Local wake, preserve command onset, launch app or give truthful failure |
| P02 | Speak naturally while writing | Raw or polished dictation; preview changes; insert into active editable field through IME; never send automatically |
| P03 | Switch Tamil/English mid-command | Preserve intent, names and language; request clarification if uncertain |
| P04 | Lose connectivity | Wake and local commands still work; offline model if installed; transparent unavailability otherwise |
| P05 | Ask for a multi-app task | Plan, policy-check, execute, verify and show receipts; stop/cancel at any time |
| P06 | Interrupt Ame speaking | Cancel playback promptly; capture new input without self-trigger |
| P07 | Reboot or revoke microphone | Restore permitted standby only; show actual state and manual fallback |
| P08 | Review memory | Inspect, edit, export or delete eligible entries; disable learning and remove stored data |
| P09 | Ask for a proactive routine | Opt in, inspect schedule and revoke; no unapproved external actions |
| P10 | Change provider | Choose installed/local/cloud; distinguish cost, privacy, network and capability |

## Scope
P0: reproducible upstream build, explicit consent, push-to-talk fallback, efficient wake, audio capture, reliable task execution, permission controls and regression parity.
P1: Flow dictation, English/Tamil/Tanglish, voice interruption, Compose redesign, local fallback, provider configuration and memory controls.
P2: Hindi, Tagalog, French, Japanese, Korean; more languages after qualification; opt-in routines, optional ZETRO adapter, advanced voice providers.

Non-goals: unrestricted access to all Android apps; bypassing lock screen, permissions or secure fields; silent recording; always-resident LLM; cloning a commercial product's proprietary code or identity; unattended financial transactions. No claim of identical quality to Wispr Flow until comparative tests exist.

## Release definition
A private beta ships only with signed installable APK, provenance, no known critical security defect, reproducible CI, physical-device checks, explicit known limitations and rollback. User can always switch to manual text/push-to-talk.

## Revision 2 — Beyond assistant
Project Symbiosis is a second brain and virtual partner, with persistent personal/project knowledge, thought partnership and controlled proactive intelligence. [10](10-global-intelligence.md) defines global capabilities, [11](11-second-brain.md) the central memory/companion requirements, and [15](15-evaluation.md) delivery gates. Earlier P0/P1 foundation/voice scope remains; do not interpret expansion as mandatory alpha scope.
