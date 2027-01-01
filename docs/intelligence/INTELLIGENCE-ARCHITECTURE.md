# AME — Unified Text-First Intelligence Architecture (Phase 2)

**Branch:** `refactor/ame-intelligence-core`  
**Core principle:** Results over features. Intelligence over voice. No simulated progress.

## 1. Three Authoritative Modes

| Mode | Purpose | Tool Execution | Planning / Recovery |
|---|---|---|---|
| **`CHAT`** | Direct reasoning, Q&A, Tamil/Tanglish/English text intelligence | **None** (zero side effects) | Single-turn or conversational streaming reply |
| **`AGENT`** | Execute bounded user tasks via registered typed tools | **Allowed** (with explicit approval for consequential actions) | Bounded retries, duplicate-action guard, truthful `ExecutionReceipt` |
| **`SKYDIVE`** | Multi-step autonomous task execution | **Allowed** (step-by-step checkpointed) | Explicit **Plan → Execute → Verify** separation, persistent checkpointing, cancellation & recovery |

## 2. Clean Separation of Concerns

1. **Planner:** Produces typed `TaskPlan` steps with expected post-conditions and risk level (`LOW`, `MEDIUM`, `HIGH`).
2. **Policy & Approval Gate:** Enforces `approvalId` + `exactActionDigest` for `MEDIUM`/`HIGH` risk or external actions; rejects stale approvals if arguments change.
3. **Tool Executor:** Calls one registered typed tool at a time with monotonic `taskId`, `stepId`, cancellation token, timeout, and idempotency key (duplicate-action protection).
4. **Verifier:** Checks real post-conditions (e.g., package launched, file exists with matching checksum, HTTP 2xx) before marking a step `VERIFIED`. Never claims success from intent alone.

## 3. Model Stack (Evaluate Existing First)

- **Local default on S24:** `Gemma4-E2B` (`2.3G`, `gemma-4-E2B-it.litertlm`) for reasoning/planning/multilingual EN-TA-Tanglish; `Qwen2.5-0.5B` (`521M`) as lightweight fast-path candidate.
- **Explicit cloud escalation:** Only when owner supplies API keys and permits cloud transfer. Never silently upload private files, messages, or memory.

## 4. Prioritized Implementation Roadmap

1. **Phase 0 (Done on branch):** Complete voice/mic shutdown, manifest cleanup, text-only APK installed & verified on S24.
2. **Phase 1 (Done):** Repository intelligence audit ([INTELLIGENCE-AUDIT.md](INTELLIGENCE-AUDIT.md)).
3. **Phase 2 (Next):** Unified `IntelligenceMode` (`CHAT` / `AGENT` / `SKYDIVE`) dispatcher wrapping existing `AgentLoop` + `TaskCheckpointStore` + `ExecutionReceipt`.
4. **Phase 3:** S24 benchmark of `Gemma4-E2B` vs `Qwen2.5-0.5B` (reasoning, tool calling, EN/TA/Tanglish, latency, thermal).
5. **Phase 4:** Harden core tools (Android actions, workspace files, web research, document gen, multi-step recovery).
