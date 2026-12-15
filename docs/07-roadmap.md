# 07 — Project Awakening roadmap

All milestones are PLANNED. IDs are proposed tracker keys, not existing GitHub issues. Sequence depends on baseline and technical spikes; no dates promised.

| ID | Work | Exit evidence |
|---|---|---|
| AME-000 Genesis | Pin OpenDroid, import source, license/dependency audit, original build, CI | SHA, original debug APK, build logs, baseline test matrix |
| AME-001 Pulse | Wake detector, single audio owner, assistant-role spike, foreground fallback | Real-device wake/false-wake tests, reboot/lock/mic-revoke behavior |
| AME-002 Flow | Audio capture, streaming STT, local final STT, raw/polish/command, IME | No dropped onset, editable insert, no automatic send, accuracy report |
| AME-003 Lingua | English/Tamil/Tanglish language routing, locale/voice support | Mixed-language corpus and semantic task results |
| AME-004 Voice | TTS adapters, audio focus, streaming and interrupt | Barge-in, echo, route/call interruption and offline tests |
| AME-005 Identity | Compose tokens, home/live/overlay/plan/memory/settings | Screenshot tests, TalkBack, real-device interaction and performance |
| AME-006 Feather | Cold/warm startup, standby memory, battery, model lifecycle | Repeated S24 benchmarks and target/actual report |
| AME-007 Soul | Core persona, provider routing, memory control, opt-in routines | Policy and memory tests; no silent data disclosure |
| AME-008 Awakening | Independent ID/signing, full regression and beta release | Signed APK, checksum, install/upgrade, receipts, review |

## AME-000 Codex handoff
1. Read AGENTS.md and these docs; inspect private workspace and upstream tag. Record exact commit and source license/NOTICE. Do not import the older OpenClaw repo by mistake.
2. Determine actual build files and JDK/SDK from source. Upstream README says JDK 21 + SDK 35; verify. Preserve upstream history and original attribution; make import separately reviewable.
3. Build untouched upstream debug artifact in isolated CI; report exact commands, toolchain, output, test counts and blockers. No production secrets required for debug. Audit manifests and dependency/model licenses.
4. Add baseline smoke/regression fixtures for text, push-to-talk, provider selection, local model management, agent action verification, memory, cancellation and permission denial.
5. Open draft PR with evidence and unresolved issues. Do not mark Genesis complete until successful build and required baseline tests. Do not merge or publish automatically.

## Definition of done (each milestone)
Implementation + tests + documentation + privacy review + performance impact + rollback + reviewer approval. Each PR has one coherent scope, explicit status and reproducible evidence. Feature flags default off for unqualified capability. Track upstream compatibility. Any changes to user-facing scope or targets use an ADR.

## Revision 2 — Symbiosis extension
Existing AME-000 through 008 are retained; 008 is voice/private beta gate, not completion of the full vision. Introduce an independently signed private alpha at G1 after baseline and minimum safety/identity work, so user can test early. IDs below proposed, not created issues. All planned.

| ID | Scope | Evidence |
|---|---|---|
| AME-009 Mind | Memory provenance, project scopes, knowledge retrieval, corrections/deletion, reflection | Second brain suite, cross-project isolation, offline recall |
| AME-010 Atlas | Search/research, citations, freshness, PDF/image/file context | Research and files suite |
| AME-011 Reach | Typed tool registry, scoped connectors, real Android integrations | Tool safety and per-adapter tests |
| AME-012 Create | Editable drafts, export, optional media and isolated sandbox | Format checks, privacy/cost gates |
| AME-013 Continuity | Opt-in routines, briefings, remote jobs only with real service, optional live vision | Cancel/revoke, durable receipts, active capture evidence |
| AME-014 Symbiosis | Integrated second-brain beta, companion continuity and regression | G3/G4 as qualified; no unverified features |

AME-007 Soul establishes minimum memory controls/personality and provider routing; 009 deepens knowledge architecture. Gate dependencies in [15-evaluation.md](15-evaluation.md) take precedence over numerical sequence. No work on 009+ before baseline; scope each PR individually.
