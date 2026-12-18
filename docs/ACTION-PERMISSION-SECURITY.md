# ACTION PERMISSION & SECURITY DESIGN
## Inline EDGE Quick Approvals, Scoped Least-Privilege Persistence & Session Binding

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Preserving Existing `AutoApprovalPolicy` Guarantees

- Default `LLMConfig.autoMode` remains `null` (`AutoMode.OFF`), and `AutoMode.DEFAULT_GRANTS` remains unchanged (`OPEN_APP` / `OPEN_BROWSER` are **not** implicitly blanket-granted in `DEFAULT_GRANTS`).
- All sensitive actions (`SEND_SMS`, `MAKE_CALL`, `UPI`, `DELETE`, etc.) remain governed strictly by `ActionSchema.isNeverAutoApprove(...)` and `AutoApprovalPolicy.shouldAutoApprove(...)`.

## 2. Scoped App-Launch Remembering (`LLMConfig.rememberedLaunchActions`)

- Added `@Serializable val rememberedLaunchActions: Map<String, Long> = emptyMap()` to `LLMConfig`.
- When the owner taps **`Remember`** on an ordinary launch card in EDGE (e.g., `Open WhatsApp?`), ONLY that exact package-scoped key (`OPEN_APP:com.whatsapp`) is stored — never a wildcard granting other apps like `com.whatsapp.w4b` or unrelated actions.
- Revocation UI added under **Settings -> Privacy & Security -> Scoped Action Permissions (`Revoke` / `Clear all`)** via `SettingsViewModel.revokeRememberedLaunchAction` and `clearRememberedLaunchActions`.

## 3. Inline EDGE Action Card & Stale Session Rejection

- `PendingEdgeApproval` binds strictly to:
  - `planId: String`
  - `conversationSessionId: String`
  - `interactionSessionId: Long`
- `AoraExperienceController` (`allowPendingActionOnce()`, `rememberPendingAction()`, `denyPendingAction()`, `selectDisambiguatedApp(...)`) and `AgentLoop` (`approveProposedPlanScoped(...)`, `rejectProposedPlan(planId)`, `claimProposedPlan(...)`) validate the exact `planId` before executing or persisting grants. Stale cards from earlier turns are cleared harmlessly and never execute side effects.
- Explicit voice/text negations (`"WhatsApp open panna vendaam"`, `"don't open WhatsApp"`) abort cleanly inside `ReflexFastActionRouter` before reaching plan proposal or `OpenAppAction`.
