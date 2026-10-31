# ZETRO gateway client contract

**Status: Android client transport implemented; server adapter still pending.**

AME now contains a minimal outbound WebSocket client for the AME protocol v0.1.

## Connection

- Endpoint must be a secure `wss://` URL.
- Authentication uses an HTTP `Authorization: Bearer ...` handshake header.
- The token is held in memory for the active connection and is not written to preferences or included in event JSON.
- The client sends `X-AME-Protocol-Version: 0.1`.
- AME opens the session with `session.open` and waits for `session.accepted` before sending user turns.
- User turns use `source=typed` or `source=transcribed` and include the locale.
- Assistant output is rendered from `assistant.delta` and finalized by `assistant.complete`.

## Event envelope

Every event contains:

- `protocolVersion`
- `eventId`
- `sessionId`
- `turnId` (nullable)
- `sequence`
- `timestamp`
- `type`
- `payload`

The Android client validates the protocol version, event type, identifiers, timestamp, session match and strictly increasing inbound sequence before forwarding server events to the UI.

## Server adapter still required

The ZETRO repository currently contains the shared protocol contract, not a deployed mobile gateway. A server component must still implement:

1. TLS WebSocket endpoint and bearer-token authentication.
2. Device/session identity, revocation and sequence/replay handling.
3. `session.open` / `session.accepted` lifecycle.
4. `user.turn` dispatch to a real ZETRO conversation/agent port.
5. `assistant.delta`, `assistant.complete` and `session.error` events.

Until that exists, the Android app can build and run locally, but connecting it to a real ZETRO assistant is not yet possible. The app must not claim otherwise.

## Safety boundary

Capability events are not executed by this client. The first ZETRO-connected milestone is conversation only. Device capabilities require a separate local registry, permission mapping, grant expiry checks, approval binding and result reporting.
