# 13 — Model gateway, tools, research and creation

## Gateway
Reuse existing OpenDroid adapters only after contract tests. Capability registry per provider/model: text, image, audio, file, streaming, tool calling, structured output, context limits, local availability, quota/cost, region, data handling, last probe. Distinguish on-device from LAN and cloud. BYOK for personal use; optional backend broker with authenticated short-lived client sessions, server secrets and quotas. Never embed shared production key in APK.

Routing: deterministic local handler for simple command → capable installed local model when preferred → configured cloud when allowed → clear unavailable state. No silent cloud escalation; ask before sensitive upload. Bounded retries for read/model calls only, timeouts and circuit breaker; don't retry uncertain writes. Cap tokens, steps, time and cost; display estimated vs reported usage. Cancellation propagates to active streams and jobs. Heavy models unloaded when idle; separate download, checksum, license, storage and thermal validation.

Candidate provider pathways (not approved or tested):
- [OpenAI Realtime](https://developers.openai.com/api/docs/guides/realtime) for realtime voice and tool sessions; text/vision/tool adapter as supported by selected API.
- [Gemini Live](https://docs.cloud.google.com/gemini/platform/models/live-api) for bidirectional audio/video and tools where supported.
- [Claude PDF support](https://platform.claude.com/docs/en/build-with-claude/pdf-support) for document input and qualified reasoning/tool use.
- Existing OpenAI-compatible/Ollama/LAN and other OpenDroid routes after testing. LAN is not offline-on-phone.
- Existing LiteRT-LM model manager for supported on-device models. Benchmark actual S24 RAM/thermal and model license. No desktop-sized model promise.
Reference docs inspected 2026-12-16; verify exact model access, regional availability, credentials, prices and API contract at integration.

## Tools and connectors
Typed schema, account/resource scope, read/write class, risk, timeout, permission, confirmation, availability. Validate parameters independently of model, restrict data and destinations, use OAuth authorization code + PKCE where supported; encrypted token storage/revoke. MCP optional: reviewed servers, pinned supported protocol, tool inspection, auth, endpoint restrictions and injection handling. No arbitrary shell or unreviewed server auto-install. Prefer official APIs.

Versioned event envelope: version, sessionId, requestId, sequence, type, payload. Event types text.delta, transcript.partial/final, tool.proposed/approved/started/finished, citation.added, artifact.ready, usage.updated, job.updated, session.cancelled/error. Validate ordering, duplicates, consent expiry and cancellation; no tokens/raw audio in telemetry. Policy gate is independent of provider/personality. Agent output is untrusted data.

## Research
Plan query → search/fetch → dedupe → rank primary and recent sources → extract claim references → synthesize → verify citation relevance → disclose uncertainty and date. Source record URL, title, publisher, published/accessed date, page/offset, claimId, excerpt. Never invent citations or say searched without returned evidence. Respect copyright, access controls and paywalls; protect private query context. Guard injection, SSRF, malformed files. Cache labeled stale. Current facts require live source. Deep research background execution only with durable service.

## Files and artifacts
Document picker/share for text, markdown, image, PDF text initially. Scans require explicit OCR with quality warning. Validate signatures, size/page caps, memory, parse timeout and malformed content; no macros or embedded code. Chunk/index with provenance and project scope, optional cloud only with consent. Export markdown/text first via scoped URI, then qualified PDF/DOCX/XLSX/PPTX libraries. Media generation optional provider with cost/rights check and preview. Code/data sandbox optional remote isolated service, no phone shell, secrets or network by default, resource cap and verified outputs. Clean temporary files; show real artifact, never pretend screenshot is editable.
