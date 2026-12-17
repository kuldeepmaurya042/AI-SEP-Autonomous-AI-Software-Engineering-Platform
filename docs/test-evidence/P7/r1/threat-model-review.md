# Phase 7 R1 — Threat model review

Reviewed 2026-11-23 against SDD 15.2 (STRIDE) and 15.3–15.4, on the code at tag `phase6` plus the Phase 7 changes. For each threat: the controls the SDD promises, where they are in the code, and the automated test that proves them. All tests named here ran green in the Phase 6 final regression (375 backend, 94 frontend) unless marked *new in Phase 7*.

## Spoofing (credential stuffing, session theft)

| Control | Implementation | Proof |
| --- | --- | --- |
| Argon2id password hashes, password policy | Argon2id `Argon2PasswordEncoder` (`IdentityConfig`), `PasswordPolicy` | `PasswordPolicyTest`, `AuthenticationIT` |
| Lockout after failed sign-ins; rate limits per address and account | identity login flow, `RateLimiter` | `AuthenticationIT`, `RateLimiterTest`, `RateLimitIT` |
| TOTP second factor with replay protection; recovery codes | `Totp`, `MfaService` (last used step) | `TotpTest`, `AuthenticationIT`; S6 drill reproduced the replay refusal (D-245) |
| HttpOnly, Secure, SameSite cookies; session ID rotated at sign-in; idle and absolute timeouts | `SecurityConfig`, `AdminCookie`, Spring Session JDBC | `SessionTimeoutIT`, `AuthenticationIT`, `WebFoundationIT`; ZAP R2 (cookie flags) |
| CSRF double-submit token on every state change | `SecurityConfig` | `WebFoundationIT`; ZAP R2 |
| No self-registration; only administrators create accounts | `CapabilityService.requireAdministrator` | `EndpointDeclarationIT.onlyAnAdministratorCreatesAccounts`, `UserAdminIT` |

## Tampering (audit history, approved artifacts)

| Control | Implementation | Proof |
| --- | --- | --- |
| Append-only audit: the application role has INSERT/SELECT only; hash chain | `JdbcAuditLog`, Flyway grants | `AuditTamperIT`, `AuditLogIT`, `SchemaRulesIT` |
| Archiving removes records only as schema owner, with a chain anchor | `audit-archive.sh`, `audit_chain_anchor` | `AuditArchiveIT`, S6 drill |
| Approvals bound to the artifact's hash; approved baseline immutable | approval module | `ApprovalIT`, `RequirementsIT` |
| Write-once evidence, corrections as linked records | DB grants, `corrects` | `SchemaRulesIT`, `TestingIT` (D-231) |
| Optimistic locking against lost updates | `If-Match` / `expectedVersion` | `SettingsServiceIT`, `DefectsIT`, `TestingIT` (D-228) |

## Repudiation

| Control | Implementation | Proof |
| --- | --- | --- |
| Every security-relevant action audited with actor, time, correlation ID, outcome | `AuditLog`, `Correlation` | `SourceRulesTest.everyRequiredCategoryOfEventIsAudited`, `AuditLogIT` |
| Approval and destructive-authorization records with artifact hash | approval module | `ApprovalIT`, `DestructiveAuthorizationIT` |
| Release package downloads audited | `RELEASE_PACKAGE_DOWNLOADED` | `ReleaseIT` (D-233) |

## Information disclosure

| Control | Implementation | Proof |
| --- | --- | --- |
| Server-side project resolution on every request; 404 for non-members (no IDOR) | `AccessEnforcementInterceptor`, `ProjectResolver`s | `AccessDecisionMatrixIT`, `EndpointDeclarationIT`, `ProjectIT` |
| Deny by default: an endpoint without a declaration is refused | `AccessEnforcementInterceptor` | `EndpointDeclarationIT`; `OpenApiIT` (springdoc's own endpoint refused) |
| Secrets masked in logs, audit details, prompts and errors; never returned by the API | `SecretMasker`, `MaskingJsonLogFormatter` | `SecretMaskerTest`, `MaskingJsonLogFormatterTest`, `SecretsNeverLeakIT` |
| No content to the provider without approved opt-in | content gate in the AI gateway | `OptInIT`, `AiGatewayIT`, `AgentRuntimeIT.anExhaustedBudgetPausesTheSessionAndARevokedOptInBlocksIt` |
| Errors are Problem Details without internals | `ProblemDetailsAdvice`, `ProblemResponses` | `WebFoundationIT`, `DatabaseOutageIT`, `RequestFirewallIT` (*new in Phase 7*) |
| Credentials encrypted at rest (AES-256-GCM, versioned keys, rotation) | `AesGcmCredentialCipher`, `KeyRotationService` | `AesGcmCredentialCipherTest`, `KeyRotationIT` |
| Files served as attachments with `nosniff` | file endpoints | `SourceRulesTest.everyFileDownloadIsAnAttachment` (D-224) |
| TLS everywhere: HTTPS, database verify-full, mutual TLS to the execution host | configuration | `TransportTlsIT`, S6 drill |

## Denial of service

| Control | Implementation | Proof |
| --- | --- | --- |
| Streaming upload limits, project quota, archive limits (zip bombs, traversal) | intake, `SafeTarExtractor`, `ArchiveImporter` | `IntakeIT`, `SafeTarExtractorTest`, `ArchiveImporterTest` |
| Size limits on every request field | Bean Validation | `RequestValidationRulesTest` (D-221) |
| Sandbox CPU, memory, PIDs, timeouts, output limits | `DockerExecutionEnvironment` | `SandboxIT`, S4 `sandbox-inspect.txt` |
| AI budgets and provider rate limits; concurrency classes | AI gateway, job queue | `CostAndBackoffTest`, `JobConcurrencyIT`, `JobQueueIT` |
| Rate limits on uploads and job starts | `BucketRateLimits` | `RateLimitIT` (D-209) |
| Refused requests do not flood the log | `ProblemResponses` as firewall handler | `RequestFirewallIT` (*new in Phase 7*, D-250) |

## Elevation of privilege

| Control | Implementation | Proof |
| --- | --- | --- |
| Single decision point checked at every step of every job (role, membership, capability, state, opt-in, budget) | `AccessDecisionService`, `JobStepAuthorizer` | `AccessDecisionMatrixIT`, `JobAuthorizationIT` (revocation, deactivation, membership loss stop the job) |
| No indirect agent invocation: 32 capability combinations × direct API, Orchestrator request, crafted plan, job retry, tool call, background resume | orchestration, agent runtime | `CapabilityMatrixIT` (SEC-03) |
| Per-role tool lists; ToolGuard checks every tool call | agent runtime | `AgentRuntimeIT.aSessionRunsToolsThroughTheGuard…`, `BuiltInAgentsTest` |
| Sandboxes on a separate host: read-only root, no capabilities, `no-new-privileges`, user 10001, no network by default | `DockerExecutionEnvironment`, execution host setup | `SandboxIT`, `HostRefusalTest`, S4 inspection |
| Administrator actions need an active, unlocked administrator and the strict admin cookie | `CapabilityService`, `AdminCookie` | `CapabilityAdminIT`, `UserAdminIT` (D-232) |
| Application service confined by systemd | `ai-sep.service` | `systemd-analyze security`: 3.4 → 1.4 after R3 hardening (D-249) |

## LLM-specific (prompt injection, insecure output handling, excessive agency)

| Control | Implementation | Proof |
| --- | --- | --- |
| Untrusted content wrapped and marked as data in prompts | `UntrustedContent` | `UntrustedContentTest` |
| Injected instructions in tool output cannot trigger unauthorized tools | ToolGuard | `AgentRuntimeIT.injectedInstructionsInToolOutputCauseNoUnauthorizedToolCall` |
| Model output rendered as Markdown without raw HTML; no `innerHTML` anywhere | `react-markdown` with `skipHtml` | `SourceRulesTest` (forbids `dangerouslySetInnerHTML`, `.innerHTML`, `rehype-raw`) |
| Tools are the only actions; destructive operations need human authorization; checkpoints; step limits; budgets | agent runtime, approvals | `DestructiveAuthorizationIT`, `ApprovalIT`, `AgentRuntimeIT` |
| AI-reported findings unconfirmed until evidence | security testing | `SecurityIT` |

## Result

Every STRIDE and LLM control in SDD 15.2 has an implementation and at least one automated test. No control was found missing. Weaknesses outside the table came from R2–R4 and were fixed: firewall-refused requests answered 403 and logged an error each (D-250); malformed multipart, unparseable parameters and NUL characters answered 500 (D-252, D-254); the systemd unit could be confined further (D-249); sandbox base images lacked published security updates (D-251).
