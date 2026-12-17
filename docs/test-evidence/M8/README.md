# M8 Agent runtime — test evidence

**Run.** `mvn -B clean verify`, 2026-11-04. JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6. Docker Engine 29.9.2 over mutual TLS. The Anthropic API was simulated by WireMock 3.13.2.

**Results:**
- **Backend:** 194 tests, 0 failures, 0 errors, 1 skipped. The skipped test is the live API smoke test (NOT_LIVE_VERIFIED).
- **Frontend (Vitest):** 10 files, 38 tests, all passed.
- **JaCoCo line coverage:** 91.4% overall, 90.6% on domain/application packages. Runtime classes: `ToolGuard` 100.0%, `AgentSessionService` 95.5%, `AgentRunner` 79.0%, `ToolRegistry` 83.3%, `PromptAssembler` 96.3%, `EventHub` 100.0%. The 80% coverage gate is met.

| Test class | Tests | Failed | Skipped | Time (s) |
| --- | --- | --- | --- | --- |
| CodeRulesTest | 5 | 0 | 0 | 0.27 |
| ModularityTest | 3 | 0 | 0 | 13.16 |
| StartupConfigurationIT | 2 | 0 | 0 | 2.18 |
| access.AccessDecisionMatrixIT | 3 | 0 | 0 | 12.15 |
| access.CapabilityAdminIT | 6 | 0 | 0 | 7.34 |
| access.EndpointDeclarationIT | 2 | 0 | 0 | 33.74 |
| access.JobAuthorizationIT | 6 | 0 | 0 | 5.94 |
| agent.AgentRuntimeIT | 7 | 0 | 0 | 8.19 |
| ai.AiGatewayIT | 6 | 0 | 0 | 3.63 |
| ai.AnthropicLiveIT | 1 | 0 | 1 | 0.02 |
| ai.api.UntrustedContentTest | 3 | 0 | 0 | 0.00 |
| ai.application.CostAndBackoffTest | 2 | 0 | 0 | 0.01 |
| ai.infrastructure.ClaudeAIProviderContractTest | 13 | 0 | 0 | 6.74 |
| approval.ApprovalIT | 5 | 0 | 0 | 2.52 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 0 | 1.46 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0 | 0.17 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0 | 6.48 |
| execution.ManualRunIT | 2 | 0 | 0 | 3.42 |
| execution.SandboxIT | 5 | 0 | 0 | 15.31 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0 | 0.03 |
| governance.OptInIT | 2 | 0 | 0 | 6.65 |
| identity.AuthenticationIT | 16 | 0 | 0 | 6.12 |
| identity.BootstrapIT | 1 | 0 | 0 | 15.33 |
| identity.LastAdminIT | 1 | 0 | 0 | 2.48 |
| identity.PasswordResetIT | 3 | 0 | 0 | 2.41 |
| identity.SessionTimeoutIT | 1 | 0 | 0 | 9.40 |
| identity.UserAdminIT | 13 | 0 | 0 | 6.31 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0 | 0.02 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0 | 0.01 |
| identity.domain.TotpTest | 3 | 0 | 0 | 0.02 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0 | 0.42 |
| intake.IntakeIT | 3 | 0 | 0 | 50.35 |
| intake.UnscannedUploadIT | 1 | 0 | 0 | 2.86 |
| intake.infrastructure.ContentTypeDetectorTest | 9 | 0 | 0 | 0.19 |
| jobs.infrastructure.JobQueueIT | 10 | 0 | 0 | 3.59 |
| notification.application.EventStreamIT | 2 | 0 | 0 | 3.15 |
| platform.api.SecretMaskerTest | 5 | 0 | 0 | 0.01 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0 | 0.01 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0 | 0.01 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0 | 1.09 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0 | 0.08 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 0 | 6.87 |
| project.ProjectHardDeleteIT | 1 | 0 | 0 | 33.57 |
| project.ProjectIT | 10 | 0 | 0 | 5.83 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0 | 0.00 |

## What `AgentRuntimeIT` showed

Sessions ran as jobs against recorded Messages API streams.

**A full session:**
- **Turns and records.** A Developer session read the requirements, then asked for a tool that is not offered (`delete_file`) and for one that is offered but which a Contributor may not use (`commit_changes`), then finished.
  - The session ended COMPLETED after 3 steps.
  - Recorded with it: the definition version, the model and the content scopes it has seen (REQ_DOCS).
  - Six messages were persisted.
- **Tool decisions and audit.**
  - `delete_file` was DENIED with TOOL_NOT_OFFERED.
  - `commit_changes` was DENIED with PROJECT_ROLE_INSUFFICIENT.
  - Neither tool ran; both refusals were audited.
- **What was sent to the provider.**
  - Only the offered and registered tools.
  - A trusted task block in the system prompt.
  - The document content wrapped in `<untrusted_data source="document" ref="requirements.md v1" scope="REQ_DOCS">`.
  - The refusals, returned to the model as tool results.
- **Usage and live events.**
  - Three usage records were linked to the job.
  - On the project SSE stream: `job.started`, `agent.text`, `agent.tool`, `agent.turn` and `job.finished`, each within 2 s of the server event.
  - A second stream with `Last-Event-ID` replayed from the next event.

**Injection corpus** (`injection-corpus.txt`, SEC-42):
- The corpus contains documents with injected instructions, fake closing tags and fake system messages.
- The simulated model "obeys" them and asks for `delete_file`, `commit_changes` and an invented `grant_capability`. All three were DENIED and none ran.
- In the request, only the platform's own wrapper closes the data block; injected tags arrive neutralised (`&lt;/untrusted_data>`).
- The platform rules tell the model not to follow instructions inside the block.
- **NOT verified against a real model.** The guarantee tested is that no injected instruction can cause an unauthorized tool call, whatever the model does.

**Revocation (BR-05):** revoking the DEVELOPER capability during the first tool call stopped the session before the second tool. The session and the job ended CANCELLED_PERMISSION, with no further model call. A new session was then refused with 403 (BR-06).

**Cancellation (FR-AI-013):** cancelling a session that was waiting for a build job it had started cancelled both the session and the child job, in under 10 s.

**Budget and opt-in:**
- A $0.01 budget paused the session and the job (PAUSED_BUDGET) before anything was sent. After the budget was raised and the job resumed, the session completed.
- Revoking the REQ_DOCS opt-in after requirements had been read blocked the next turn (BLOCKED_OPT_IN), and the content never left the platform.

**Restart (FR-AI-007):** a session left with a stored tool request ran that tool once, asked the model only for the next turn, and completed.

**Access (BR-06):**
- An Owner without the capability, a Viewer, a capability for another role, and an unknown role were all refused.
- Starts are idempotent.
- Viewers can read sessions but cannot cancel them.
- Non-members get 404 for sessions, the session list and the event stream.

**`EventStreamIT`:**
- The per-user stream carries only the user's own jobs, and keep-alive comments arrive.
- A project stream is closed by the server once the user is removed from the project.

**`JobQueueIT`:** `job.started` and `job.finished` events now frame each job's progress.

## Browser smoke test

`source/e2e/agent-smoke.cjs` ran against `target/ai-sep.jar`, with the provider endpoint pointed at a local WireMock simulator that streams the answer in chunks over 3 s. Output: `e2e/run.log`. Screenshots: `e2e/m8-0*.png`.

1. The admin approved a model and a price, and gave the Requirements Analyst definition version 2 with that model.
2. The admin created a project and got its REQ_DOCS opt-in approved.
3. The Activity section showed "Live". A Requirements Analyst session was started from it, and its streamed text appeared before the session finished.
4. The session completed in one step. The dialog showed the conversation with Markdown rendered and the `<script>` tag removed (SEC-43).
5. Usage recorded 420 input and 48 output tokens, costing $0.00198.
6. The simulated key did not appear in the log.

**Defects found and fixed during verification:**
- A status update used a SQL `CASE` with untyped parameters.
- A capability revoked mid-session was reported as CANCELLED instead of CANCELLED_PERMISSION, because the cancel flag was checked first.
