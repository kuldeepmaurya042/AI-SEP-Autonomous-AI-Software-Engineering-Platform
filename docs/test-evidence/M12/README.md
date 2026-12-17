# M12 Test management — test evidence

**Run.** `mvn -B clean verify`, 2026-11-10, BUILD SUCCESS. JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6, Docker Engine 29.9.2 over mutual TLS.

**Runner images used by the tests:** `aisep/python:1` (pytest 7.4.4), `aisep/playwright:1` (Node.js 22, Playwright 1.63.0, Chromium) and `aisep/k6:1` (k6 v1.3.0, checksum verified).

**Results:**
- **Backend:** 250 tests, 0 failures or errors, 3 skipped. The skipped tests are the live checks for Anthropic, GitHub and GitLab (NOT_LIVE_VERIFIED, no credentials).
- **Sandbox runs (`TestRunsIT`, real Docker):**
  - pytest and the project's own test commands, read through JUnit XML;
  - Playwright on Chromium against an isolated static-web environment; Firefox and WebKit are recorded Blocked because they are not obtainable here (RSK-18);
  - k6 against a python-app environment, with the threshold generated from NFR-001 replacing the script's own;
  - an environment that never becomes ready (ENVIRONMENT_FAILED, tests Blocked);
  - the Tester agent designing, writing and running a suite through its tools;
  - an environment check.
- **k6 summary format:** `k6-v1.3.0-summary-export-check.json` is the real export of a run with two thresholds that held and one that was crossed. It shows that `true` means crossed (D-152).
- **Frontend (Vitest):** 15 files, 54 tests, all passed (`vitest.txt`). The run is from after the final verify and includes one UI change made after it: the case, coverage and report lists are read again when shown. The smoke jar was rebuilt with that change.
- **Browser smoke:** `e2e/testing-smoke.cjs`, passed (`e2e/testing-smoke-run.log`, `m12-*.png`). The flow: Testing section → manual result recorded as human-executed → suite created and run in the Docker sandbox (1 pass, 1 fail read from the pytest report) → coverage → report → cases with labelled latest results.
- **JaCoCo line coverage:** 89.8% overall, 88.8% on domain/application packages; testing.application 89.2%, testing.domain 91.1%. The 80% gate is met.

| Test class | Tests | Failed | Skipped | Time (s) |
| --- | --- | --- | --- | --- |
| CodeRulesTest | 5 | 0 | 0 | 0.38 |
| ModularityTest | 3 | 0 | 0 | 13.47 |
| StartupConfigurationIT | 2 | 0 | 0 | 1.61 |
| access.AccessDecisionMatrixIT | 3 | 0 | 0 | 8.65 |
| access.CapabilityAdminIT | 6 | 0 | 0 | 7.07 |
| access.EndpointDeclarationIT | 2 | 0 | 0 | 1.24 |
| access.JobAuthorizationIT | 6 | 0 | 0 | 5.63 |
| agent.AgentRuntimeIT | 7 | 0 | 0 | 6.95 |
| agent.application.CapabilityMatrixIT | 1 | 0 | 0 | 51.79 |
| ai.AiGatewayIT | 6 | 0 | 0 | 3.55 |
| ai.AnthropicLiveIT | 1 | 0 | 1 | 0.02 |
| ai.api.UntrustedContentTest | 3 | 0 | 0 | 0.01 |
| ai.application.CostAndBackoffTest | 2 | 0 | 0 | 0.00 |
| ai.infrastructure.ClaudeAIProviderContractTest | 13 | 0 | 0 | 6.25 |
| approval.ApprovalIT | 5 | 0 | 0 | 2.73 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 0 | 1.69 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0 | 32.99 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0 | 3.52 |
| execution.AgentBuildIT | 1 | 0 | 0 | 3.40 |
| execution.ManualRunIT | 2 | 0 | 0 | 3.34 |
| execution.SandboxIT | 5 | 0 | 0 | 18.73 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0 | 0.02 |
| governance.OptInIT | 2 | 0 | 0 | 6.62 |
| identity.AuthenticationIT | 16 | 0 | 0 | 6.25 |
| identity.BootstrapIT | 1 | 0 | 0 | 15.25 |
| identity.LastAdminIT | 1 | 0 | 0 | 2.27 |
| identity.PasswordResetIT | 3 | 0 | 0 | 2.11 |
| identity.SessionTimeoutIT | 1 | 0 | 0 | 9.07 |
| identity.UserAdminIT | 13 | 0 | 0 | 6.06 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0 | 0.01 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0 | 0.01 |
| identity.domain.TotpTest | 3 | 0 | 0 | 0.01 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0 | 0.42 |
| intake.IntakeIT | 3 | 0 | 0 | 53.67 |
| intake.UnscannedUploadIT | 1 | 0 | 0 | 3.24 |
| intake.infrastructure.ContentTypeDetectorTest | 9 | 0 | 0 | 0.13 |
| jobs.infrastructure.JobQueueIT | 12 | 0 | 0 | 4.05 |
| notification.application.EventStreamIT | 2 | 0 | 0 | 2.38 |
| orchestration.OrchestrationIT | 4 | 0 | 0 | 14.47 |
| orchestration.domain.PlanValidatorTest | 5 | 0 | 0 | 0.01 |
| platform.api.SecretMaskerTest | 5 | 0 | 0 | 0.00 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0 | 0.03 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0 | 0.00 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0 | 0.98 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0 | 0.04 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 0 | 1.81 |
| project.ProjectHardDeleteIT | 1 | 0 | 0 | 1.79 |
| project.ProjectIT | 10 | 0 | 0 | 37.02 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0 | 0.00 |
| requirements.AnalystIT | 1 | 0 | 0 | 8.04 |
| requirements.RequirementsIT | 4 | 0 | 0 | 9.26 |
| requirements.application.BaselineExporterTest | 1 | 0 | 0 | 0.00 |
| requirements.domain.RequirementDomainTest | 3 | 0 | 0 | 0.01 |
| scm.LocalRepositoryIT | 4 | 0 | 0 | 8.95 |
| scm.RemoteProvidersIT | 2 | 0 | 0 | 3.80 |
| scm.application.ScmWorkspaceSinkTest | 2 | 0 | 0 | 0.03 |
| scm.domain.ScmDomainTest | 3 | 0 | 0 | 0.01 |
| scm.infrastructure.ArchiveImporterTest | 3 | 0 | 0 | 0.08 |
| scm.infrastructure.GitHubAppJwtTest | 1 | 0 | 0 | 0.23 |
| scm.infrastructure.ScmLiveIT | 2 | 0 | 2 | 0.00 |
| scm.infrastructure.WorkspaceFileSystemTest | 2 | 0 | 0 | 0.02 |
| testing.TestRunsIT | 6 | 0 | 0 | 24.58 |
| testing.TestingIT | 1 | 0 | 0 | 1.96 |
| testing.domain.TestingDomainTest | 8 | 0 | 0 | 0.04 |
