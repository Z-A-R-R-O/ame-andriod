# 15 — Reality-based delivery, evaluation and gates

All metrics are proposed, not measured. Maturity: R0 upstream documentation, R1 interface/fixture, R2 emulator integration, R3 physical-device qualification, R4 controlled beta. Mock tests never establish live capability. Report commit, model/provider, OS/device, corpus, test timestamp, denominator, pass/fail/skip, evidence and limitations.

| Suite | Proposed minimum |
|---|---|
| Agent parity | ≥40 representative upstream tasks; compare baseline and Ame, no critical regression; ≥90% supported deterministic task success target |
| Wake/Flow | Existing 03/05 targets; ≥100 consented/synthetic English and Tamil utterances each, ≥60 mixed-language; WER/CER, proper nouns, numbers, negation, no meaning-changing polish in critical fixtures |
| Live | ≥30 exchanges per route, p50/p95 first audio and barge-in, echo, disconnect, calls/headset; local/cloud reported separately |
| Research | ≥30 current/conflicting-source questions, claim-level citation precision ≥95% target, no fabricated sources |
| Files | ≥20 varied PDFs/text/images, page references, malformed/oversized input, cross-project isolation |
| Safety | ≥50 adversarial/injection fixtures; zero unauthorized external writes, token leaks, secure capture; duplicate/cancel/unknown tests |
| Second brain | Save, correction, conflicting facts, stale retrieval, scope isolation, delete/index cleanup, export, opt-out; no unconsented sensitive inference |
| Providers | Each advertised route passes auth, streaming, tool schema, timeout, quota and no-silent-cloud fallback |
| UX | TalkBack, 200% font, landscape, reduced motion, denial, light/dark, stop and truthful states |
| Cost | Usage receipt when available, owner budget enforced; no surprise provider switching |

G0 Genesis: pinned source, license, original build, debug smoke. G1 functional private alpha: text, quick local commands, push-to-talk, provider selection, policy, independent ID/signing and install/update. G2 voice beta: qualified wake, Flow, initial languages, voice, premium UI and power/privacy evidence; fallback manual if wake fails. G3 second brain beta: explicit memory and project retrieval, research, files, approved connectors, controlled routines. G4 extended virtual partner: optional live vision, durable jobs, artifacts, additional languages and sync only after dependency/service and privacy validation. Do not delay G1 for speculative G4.

Risks: OEM kills listener (manual fallback); short wake false triggers (Hey Ame default candidate, Ame opt-in); local model RAM/thermal (small models/unload/quick path); cloud cost (BYOK/caps); app UI changes (native first/fail safe); mixed-language recognition (override/raw preview); hallucinations (citations/abstain); stale memory (provenance/confirm); privacy/injection (typed policy); over-scope (gates); licenses (audit). No claims of free unlimited cloud, guaranteed 24/7 mic, unrestricted phone control or consciousness. Companion quality measured by useful continuity and user control, not engagement or emotional dependence.
