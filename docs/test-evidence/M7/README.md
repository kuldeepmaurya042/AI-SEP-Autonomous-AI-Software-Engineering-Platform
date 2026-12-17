# M7 AI provider — test evidence

**Run:** `mvn -B clean verify` on 2026-11-02 with JDK 25.0.4, Spring Boot 4.1.2 and embedded PostgreSQL 18.6. Docker Engine 29.9.2 was reached over mutual TLS. The Anthropic API was simulated by WireMock 3.13.2 serving recorded streams.

**Results:**
- **Backend:** 185 tests, 0 failures, 0 errors, 1 skipped. The skipped test is the live smoke test `AnthropicLiveIT`: NOT_LIVE_VERIFIED, because no API key is configured.
- **Frontend (Vitest):** 9 files, 35 tests, all passed.
- **JaCoCo line coverage:** 91.4% overall and 90.9% on domain/application packages. AI classes: `AiGatewayService` 86.2%, `BudgetService` 94.2%, `AgentDefinitionService` 96.6%, `UsageMeter` 100%, `ClaudeAIProvider` 88.4%. The 80% coverage gate was met.

| Test class | Tests | Failed | Skipped | Time (s) |
| --- | --- | --- | --- | --- |
| CodeRulesTest | 5 | 0 | 0 | 0.19 |
| ModularityTest | 3 | 0 | 0 | 13.61 |
| StartupConfigurationIT | 2 | 0 | 0 | 2.54 |
| access.AccessDecisionMatrixIT | 3 | 0 | 0 | 16.13 |
| access.CapabilityAdminIT | 6 | 0 | 0 | 8.10 |
| access.EndpointDeclarationIT | 2 | 0 | 0 | 2.53 |
| access.JobAuthorizationIT | 6 | 0 | 0 | 6.80 |
| ai.AiGatewayIT | 6 | 0 | 0 | 5.63 |
| ai.AnthropicLiveIT | 1 | 0 | 1 | 0.03 |
| ai.api.UntrustedContentTest | 3 | 0 | 0 | 0.01 |
| ai.application.CostAndBackoffTest | 2 | 0 | 0 | 0.01 |
| ai.infrastructure.ClaudeAIProviderContractTest | 13 | 0 | 0 | 7.59 |
| approval.ApprovalIT | 5 | 0 | 0 | 4.61 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 0 | 2.04 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0 | 0.20 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0 | 1.32 |
| execution.ManualRunIT | 2 | 0 | 0 | 4.94 |
| execution.SandboxIT | 5 | 0 | 0 | 15.45 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0 | 0.02 |
| governance.OptInIT | 2 | 0 | 0 | 3.79 |
| identity.AuthenticationIT | 16 | 0 | 0 | 12.27 |
| identity.BootstrapIT | 1 | 0 | 0 | 19.74 |
| identity.LastAdminIT | 1 | 0 | 0 | 4.14 |
| identity.PasswordResetIT | 3 | 0 | 0 | 2.86 |
| identity.SessionTimeoutIT | 1 | 0 | 0 | 9.77 |
| identity.UserAdminIT | 13 | 0 | 0 | 11.26 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0 | 0.01 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0 | 0.03 |
| identity.domain.TotpTest | 3 | 0 | 0 | 0.01 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0 | 0.43 |
| intake.IntakeIT | 3 | 0 | 0 | 59.47 |
| intake.UnscannedUploadIT | 1 | 0 | 0 | 6.84 |
| intake.infrastructure.ContentTypeDetectorTest | 9 | 0 | 0 | 0.19 |
| jobs.infrastructure.JobQueueIT | 10 | 0 | 0 | 4.08 |
| platform.api.SecretMaskerTest | 5 | 0 | 0 | 0.01 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0 | 0.03 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0 | 0.01 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0 | 1.50 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0 | 0.09 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 0 | 7.00 |
| project.ProjectHardDeleteIT | 1 | 0 | 0 | 2.29 |
| project.ProjectIT | 10 | 0 | 0 | 9.20 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0 | 0.01 |

## Claude adapter contract (`ClaudeAIProviderContractTest`, FR-AI-019)

The recorded streams in `src/test/resources/ai/` follow the documented event format.

Request:
- `POST /v1/messages` with `Authorization: Bearer <key>` and `anthropic-version: 2026-10-21` (Java SDK 3.3.0).
- Body fields: `model`, `max_tokens`, `stream: true`, `system` blocks with `cache_control` on the stable prefix, and `messages` carrying `tool_use` / `tool_result` blocks.
- `tools` are sent with `strict` and a JSON-schema `input_schema`; the last tool is cached.
- No sampling parameters are sent.

Response handling:
- Text deltas are relayed as events.
- Tool inputs are assembled from `input_json_delta` fragments.
- Usage is read from `message_start`, plus the cumulative `message_delta` (input, output, cache write and cache read). The request ID is kept.
- Stop reasons `end_turn`, `tool_use` and `refusal` are mapped.

Errors:
- Retryable: 429 with `retry-after` (which also pauses the limiter for all callers), 529 overloaded, 500, a mid-stream `error` event (the usage seen so far is kept), a stream that ends without a stop reason, a timeout, and a dropped connection.
- Not retryable: 400 and 401. The key does not appear in the error message.

Also covered:
- A malformed stream is reported.
- Cancellation stops reading the stream.
- `GET /v1/models/{id}` confirms a model (context and output limits) or reports it unknown.
- The key is sent only to an HTTPS host, or to a loopback test server.

## Gateway and administration (`AiGatewayIT`)

- **Administration:**
  - USERs get 403.
  - Models are checked with the provider and approved; unknown models are refused, and duplicates and bad identifiers are rejected.
  - Prices: invalid values are refused.
  - The 7 seeded agent definitions have no model. A new version with the approved model is activated.
  - Versions are refused for unknown tools, unapproved models, and output above the model's limit.
  - Rollback and re-activation work; a deactivated model cannot be activated.
  - The application role cannot alter a version (permission denied).
- **Usage:**
  - A call costs exactly 0.000339 USD at the price in force; an older and a future price are ignored.
  - The usage row holds the tokens, project, agent, outcome and provider request ID, and the reservation is settled.
  - Totals are shown by model and by user, the CSV export works, and the user's activity shows the AI usage.
- **Scrubbing and system prompt:**
  - `password=…` reaches the provider as `password=****`.
  - The system prompt is the role prompt plus the platform rules about `untrusted_data`.
- **Opt-in:** without an approved REQ_DOCS opt-in nothing is sent and an audit record is written. After approval the call goes through. SOURCE_CODE content is still refused.
- **Retries:**
  - 529 → 429 → success uses 3 requests and emits 2 Retrying events.
  - Constant 500s use 1 + 2 retries.
  - A 400 is not retried.
  - The usage of a failed stream is recorded as FAILED.
- **Budgets:**
  - A $0.01 budget refuses a call whose worst case is $0.015, before anything is sent.
  - The warning threshold is recorded once per month.
  - Spend matches the usage records.
  - A project budget of 0 marks AI as exhausted.
  - Unknown subjects get 404; invalid scopes are refused.
- **Missing configuration:** with no model, or no price, the call is refused and nothing is sent or recorded.

`UntrustedContentTest`, `CostAndBackoffTest` and `CodeRulesTest` (no Anthropic imports outside the adapter; no model identifiers in code) also pass.

## Browser smoke test

`source/e2e/ai-smoke.cjs` was run against `target/ai-sep.jar`, with the provider endpoint pointed at a local WireMock simulator of the Models API. Output is in `e2e/run.log`; screenshots are `e2e/m7-0*.png`.

1. The AI page reports the provider configured.
2. An unknown model is reported. `vendor-model-9` is checked (300 000-token context, 32 000 output) and approved.
3. A price is added.
4. The Architect gets version 2 with the model (8 000 output tokens), and it becomes active; the other six agents show "No model".
5. A $25 monthly budget is set for the admin.
6. The usage tab is empty and the CSV export returns its header.
7. The simulated key does not appear in the application log.

**NOT LIVE-VERIFIED:** calls to the real Anthropic API, because no key is available (RSK-16). Run `AISEP_ANTHROPIC_API_KEY=… AISEP_ANTHROPIC_TEST_MODEL=… mvn -Dtest=AnthropicLiveIT test`.

**Defects found and fixed during verification:**
- Optional JSON booleans on admin requests were rejected when omitted.
- The egress proxy did not restart after an engine restart because of a stale Squid PID file. The image now clears it (D-101); `SandboxIT` passes again.
