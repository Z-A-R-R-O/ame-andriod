# 06 — Security, privacy and action policy

## Threat model
Powerful Accessibility, notification, microphone, contact and screen capabilities create risk of credential leakage, mistaken recipients, untrusted prompt injection, exported-component abuse, unsafe actions, cloud disclosure and compromised dependencies. The upstream manifest is broad; audit every permission, service, receiver and Shizuku path before adoption. Remove or gate unnecessary permissions. No root, security bypass or hidden telemetry.

## Trust and consent
- Wake detector local and opt-in; volatile audio only before activation. Clear indicator and immediate kill switch. No microphone auto-reenable after revocation or force-stop.
- Separate consents for screen, accessibility, notifications, microphone, cloud STT/LLM/TTS, memory learning and routines. Never capture secure/password/OTP/banking content. Redact before any approved upload.
- Cloud requests explicitly route only necessary context to configured provider; offline-only never transmits. Store credentials in Android Keystore-backed encrypted storage; no logs, backups or analytics containing tokens/transcripts. Review upstream backup/network configuration and TLS.
- Memory entries include provenance, consent, sensitivity, retention and delete/export; sensitive facts opt-in. Deletion clears derived entries and caches where feasible, disclose external provider retention.
- Treat model output, webpage, app content, notifications, OCR and MCP tools as untrusted. Never grant permission or override policy based on text from them.

## Action risk
Read-only, non-sensitive local tasks may run after explicit request. Reversible device changes are scoped and show undo where possible. External messages, calls, bookings, purchases, deletions, sharing and account changes require clear final preview and confirmation of exact target and content. Payment assistance limited to preparation; user completes through authorized app UI. Lock-screen sensitive actions require user authentication/unlock; wake voice is not authentication. No unattended destructive or financial actions. Don't retry ambiguous side effects automatically; verify receipts or request review.

Policy gate validates typed parameters, app/recipient, active authorization, session freshness and risk before each action. Use idempotency keys, allowlisted capabilities, cancellation and audit receipts; least privilege and no arbitrary shell commands by default. Export logs redacted and user-controlled.

## Verification
Test injection from UI/notifications/MCP, wrong contact, locked device, revoked permission, secure window, background audio egress, provider failure, duplicate send, cancellation mid-plan, token leakage, malicious model file, exported intents and restore/delete. No critical/high unresolved exploitable security findings for beta. Document incident process: stop affected feature, revoke keys, patch, notify affected users appropriately, release verified fix. Keep dependency SBOM and license inventory.

## Revision 2 — Second brain safeguards
Memory scope, provenance, correction, expiry, deletion and explicit sensitive-data consent per [11](11-second-brain.md). Scope project retrieval, connectors and remote jobs; no password/OTP semantic memory, ambient screen/audio history or emotional manipulation. Realtime audio/video is active-session only. [12](12-real-world-android.md) and [13](13-models-tools-research.md) add real adapter boundaries. Verify zero unauthorized external writes in adversarial suite.
