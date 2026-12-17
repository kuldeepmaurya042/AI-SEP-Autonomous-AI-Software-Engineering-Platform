# M11 Orchestration — test evidence

**Run.** `mvn -B clean verify`, 2026-11-10, BUILD SUCCESS. JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6, Docker Engine 29.9.2 over mutual TLS. The Anthropic Messages API is simulated by WireMock 3.13.2 (`AnthropicSimulator`).

**Results:**
- **Backend:** 235 tests, 0 failures or errors, 3 skipped. The skipped tests are the live checks for Anthropic, GitHub and GitLab, NOT_LIVE_VERIFIED because no credentials are configured.
- **SEC-03 capability matrix** (`CapabilityMatrixIT`): 1,504 checks, 0 failed. It covers 32 capability combinations × 5 capability-bound agents × 6 entry paths: direct API, Orchestrator plan, crafted plan payload, job retry, tool call and background resume (`sec03-matrix.txt`).
- **Frontend (Vitest):** 14 files, 51 tests, all passed (`vitest.txt`). This run is from after the final verify. It includes two small UI changes made after the verify: the Approvals list refreshes every 10 s, and the pre-flight list is hidden while execution runs. The jar used by the smoke run was rebuilt with the first change.
- **Browser smoke:** `e2e/orchestration-smoke.cjs`, 1 run, passed (`e2e/orchestration-smoke-run.log`, screenshots `m11-*.png`). The flow: plan requested from the Overview → pre-flight → confirm and start → Architect → three checkpoints approved in Approvals → delivery summary. The project ends in DELIVERED_LIMITED_SCOPE.
- **Real Docker:** `AgentBuildIT` runs a Developer agent's `run_build` in the sandbox. The agent job is suspended in PAUSED_CHILD while the build runs. The changed source comes back into the working copy (snapshot out); ignored build output does not.
- **JaCoCo line coverage:** 89.8% overall, 88.6% on domain/application packages, 86.9% for the orchestration module.
  - **Classes:** `ExecutionEngine` 81.7%, `PlanService` 90.6%, `PlanValidator` 97.9%, `PreflightService` 77.6%, `OrchestrationTools` 88.3%, `ArchitectureService` 85.6%, `ArchitectureTools` 64.5%, `ExecutionTools` 82.0%, `ScmWorkspaceSink` 87.5%, `AgentRunner` 80.9%.
  - **Gate:** the 80% coverage gate is met. The first verify of this increment failed it (`orchestration.application` at 77%); the testing/fix-loop scenario was added to meet it.

| Test class | Tests | Failed | Skipped | Time (s) |
| --- | --- | --- | --- | --- |
| CodeRulesTest | 5 | 0 | 0 | 0.24 |
| ModularityTest | 3 | 0 | 0 | 13.45 |
| StartupConfigurationIT | 2 | 0 | 0 | 1.65 |
| access.AccessDecisionMatrixIT | 3 | 0 | 0 | 8.29 |
| access.CapabilityAdminIT | 6 | 0 | 0 | 6.58 |
| access.EndpointDeclarationIT | 2 | 0 | 0 | 1.25 |
| access.JobAuthorizationIT | 6 | 0 | 0 | 5.33 |
| agent.AgentRuntimeIT | 7 | 0 | 0 | 5.82 |
| agent.application.CapabilityMatrixIT | 1 | 0 | 0 | 50.60 |
| ai.AiGatewayIT | 6 | 0 | 0 | 3.46 |
| ai.AnthropicLiveIT | 1 | 0 | 1 | 0.01 |
| ai.api.UntrustedContentTest | 3 | 0 | 0 | 0.02 |
| ai.application.CostAndBackoffTest | 2 | 0 | 0 | 0.01 |
| ai.infrastructure.ClaudeAIProviderContractTest | 13 | 0 | 0 | 6.23 |
| approval.ApprovalIT | 5 | 0 | 0 | 1.97 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 0 | 1.90 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0 | 32.78 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0 | 3.25 |
| execution.AgentBuildIT | 1 | 0 | 0 | 3.15 |
| execution.ManualRunIT | 2 | 0 | 0 | 4.17 |
| execution.SandboxIT | 5 | 0 | 0 | 19.20 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0 | 0.01 |
| governance.OptInIT | 2 | 0 | 0 | 6.75 |
| identity.AuthenticationIT | 16 | 0 | 0 | 5.23 |
| identity.BootstrapIT | 1 | 0 | 0 | 15.26 |
| identity.LastAdminIT | 1 | 0 | 0 | 2.60 |
| identity.PasswordResetIT | 3 | 0 | 0 | 2.12 |
| identity.SessionTimeoutIT | 1 | 0 | 0 | 9.12 |
| identity.UserAdminIT | 13 | 0 | 0 | 5.42 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0 | 0.03 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0 | 0.03 |
| identity.domain.TotpTest | 3 | 0 | 0 | 0.03 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0 | 0.42 |
| intake.IntakeIT | 3 | 0 | 0 | 43.49 |
| intake.UnscannedUploadIT | 1 | 0 | 0 | 3.10 |
| intake.infrastructure.ContentTypeDetectorTest | 9 | 0 | 0 | 0.13 |
| jobs.infrastructure.JobQueueIT | 12 | 0 | 0 | 3.90 |
| notification.application.EventStreamIT | 2 | 0 | 0 | 2.48 |
| orchestration.OrchestrationIT | 4 | 0 | 0 | 13.99 |
| orchestration.domain.PlanValidatorTest | 5 | 0 | 0 | 0.01 |
| platform.api.SecretMaskerTest | 5 | 0 | 0 | 0.01 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0 | 0.01 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0 | 0.00 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0 | 1.23 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0 | 0.03 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 0 | 1.75 |
| project.ProjectHardDeleteIT | 1 | 0 | 0 | 1.64 |
| project.ProjectIT | 10 | 0 | 0 | 35.83 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0 | 0.02 |
| requirements.AnalystIT | 1 | 0 | 0 | 7.94 |
| requirements.RequirementsIT | 4 | 0 | 0 | 8.90 |
| requirements.application.BaselineExporterTest | 1 | 0 | 0 | 0.00 |
| requirements.domain.RequirementDomainTest | 3 | 0 | 0 | 0.02 |
| scm.LocalRepositoryIT | 4 | 0 | 0 | 8.38 |
| scm.RemoteProvidersIT | 2 | 0 | 0 | 3.35 |
| scm.application.ScmWorkspaceSinkTest | 2 | 0 | 0 | 0.03 |
| scm.domain.ScmDomainTest | 3 | 0 | 0 | 0.00 |
| scm.infrastructure.ArchiveImporterTest | 3 | 0 | 0 | 0.51 |
| scm.infrastructure.GitHubAppJwtTest | 1 | 0 | 0 | 0.36 |
| scm.infrastructure.ScmLiveIT | 2 | 0 | 2 | 0.01 |
| scm.infrastructure.WorkspaceFileSystemTest | 2 | 0 | 0 | 0.02 |
