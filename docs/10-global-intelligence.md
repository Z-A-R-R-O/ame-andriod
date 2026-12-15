# 10 — Project Symbiosis: global AI capabilities

Status: proposed specification, 2026-12-16. Ame is a second brain and virtual partner, not a collection of chatbot features. OpenDroid v1.0.9 remains the selected foundation. No feature below is implemented or qualified merely by being documented. Consumer AI subscriptions do not confer API access or credits; actual provider capability, authentication, region, terms, cost and model availability must be tested.

## Unified experience
| Mode | Purpose | Realistic delivery |
|---|---|---|
| Ask | Natural conversation, writing, translation, streaming answers | Alpha |
| Quick | Deterministic local commands, app launch, timers, arithmetic | Alpha |
| Think | Complex analysis, compare options, planning, code and math with verification | Alpha cloud; local limited |
| Live | Interruptible voice, optional camera/photo/screen context during active session | Voice beta; vision later |
| Research | Fresh search, source/date comparisons, cited synthesis | Intelligence beta |
| Work | Multi-step plans, tool execution, approval, progress, receipts | Limited alpha; durable jobs later |
| Create | Drafts, study notes, documents, optional generated media | Text first; exports and media later |
| Remember | Project knowledge, explicit memory, reflection, retrieval | Intelligence beta |
| Offline | Local wake, deterministic actions, installed STT/LLM/TTS and memory | Local baseline first |

Modes are routing choices, not mandatory separate models. Owner can override automatic selection. Show actual model, route, tools, offline state and relevant cost. Support text/image/file input with explicit picker and consent; camera/screen only during visibly active sessions.

## Capability inspirations, not parity claims
- ChatGPT-like streaming conversation, multimodal input, structured tool use and optional realtime audio: provider APIs plus Ame UI and policy.
- Gemini-like live audio/video and contextual assistance: supported Live API and consented capture; no ambient camera or continuous screen upload.
- Claude-like project/document analysis: scoped document indexing, source references, project context; context/file limits.
- Perplexity-like research: licensed search API, source retrieval, citations and freshness checks; no made-up sources.
- Wispr Flow-like dictation: IME, streaming STT, final correction, raw/clean preview, code switching; quality benchmark required.
- Siri-like device actions: Android supported intents/API first, bounded permissioned UI automation fallback. Not unrestricted phone control.
- Work agent: scoped OAuth/MCP/REST adapters for GitHub, calendar, mail drafts, knowledge and files. Each needs a real integration; no password scraping.
- Create: editable text/markdown export first, tested document generators and optional image generation later. No device shell execution; code sandbox only isolated with quotas and no secrets.
- Scheduling: local best-effort reminders and opt-in routines; reliable remote research/monitoring requires an actual durable service.

## Real workflows
1. Ask a question, interrupt, clarify and switch provider while preserving authorized session context.
2. Share a lecture PDF, receive page-grounded explanation, take a quiz and review weak topics.
3. Review an authorized GitHub PR, inspect diff and checks, prepare a patch or issue; explicit confirmation before write, no automatic merges.
4. Ask for current Android guidance: retrieve recent official sources, cite claims, distinguish facts and interpretation.
5. Speak a mixed-language message; resolve recipient, show exact draft, approve, verify result or report unknown.
6. Ask for a reminder: resolve time zone and ambiguity, create supported reminder and show receipt.
7. Resume a previous goal: retrieve relevant project facts with provenance, ask if stale, propose next step, never assume permission to act.

Capability state: PLANNED / EXPERIMENTAL / QUALIFIED / UNAVAILABLE; execution route LOCAL / CLOUD / REMOTE_SERVICE; permission state; model prerequisite; cost and last verification. Do not advertise unqualified features as working. See 15-evaluation.md.
