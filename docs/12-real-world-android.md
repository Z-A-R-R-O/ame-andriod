# 12 — Reality layer: Android integrations

No root, mandatory Shizuku or hidden security bypass. Audit broad upstream permissions and remove/gate privileged paths. Default-assistant role is a candidate, not guaranteed hardware hotword support. Android background microphone restrictions and OEM behavior may suspend wake capability; force-stop and revoked permission must be respected. Android 17 adds background audio hardening for affected target SDKs. Boot restores settings and a supported resume path, not guaranteed recording. Manual tap, assistant invocation and push-to-talk always available.

| Task | Preferred route | Boundary |
|---|---|---|
| Open app | Launcher/deep-link intent | Missing app or unsupported URI => explain |
| Alarm/timer | AlarmClock intent or app timer | Exact alarms depend on eligibility/permission |
| Calendar | Insert intent/scoped API | Confirm time zone, recurrence and write |
| Contact/call | Picker/ACTION_DIAL | Resolve ambiguous contact, user authorizes |
| Messaging/email | Compose/share or supported API | Draft by default, confirmed external send only |
| Volume/flashlight | AudioManager/CameraManager where supported | Verify result; hardware/policy can block |
| Wi-Fi/Bluetooth | Settings panels/system dialog | Ordinary apps cannot silently toggle all settings |
| Screen context | User-selected share, assistant context, permitted capture | Secure windows/DRM may block; no OTP/password collection |
| App UI navigation | Intent/API first; bounded accessibility fallback | Version-sensitive, re-check state each step, stop safely |
| Notifications | Opt-in listener, per-app allowlist | Redact sensitive content; no silent reply |
| Files | Storage Access Framework/share | Scoped URIs, MIME/size validation |
| Maps/weather | User city or while-in-use location + service | No background location by default |
| Payments/booking | Prepare information and open authorized app | User completes transaction, no PIN/OTP or unattended payment |
| GitHub, mail, calendar, knowledge | Scoped OAuth/official APIs | Installed app does not grant API access |
| Smart home | Approved service/local integration | Explicit scope; no arbitrary network scanning |

Action state: proposed, awaiting approval, executing, succeeded_verified, failed, cancelled, unknown. Record redacted target, adapter, approval, result, timestamp and verification evidence. Unknown is never success. Revalidate before side effects; never blindly retry uncertain sends. Stop button cancels pending tasks and active session approvals, not already completed actions.

WorkManager for deferrable best-effort sync with bounded retries, expiry and conditions. For reliable remote monitoring/research, build optional authenticated job queue, cancel/status, quota, push notification, retention and idempotency. Without service label foreground-only or best-effort. Never use mic foreground service as generic keepalive.

Platform references checked 2026-12-16: [background FGS restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start), [Android 17 audio hardening](https://developer.android.com/about/versions/17/changes/bg-audio). Validate exact target SDK and S24 behavior during Genesis/Pulse.
