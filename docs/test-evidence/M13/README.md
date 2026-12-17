# M13 Defects — test evidence

**Run.** `mvn -B clean verify`, 2026-11-10, BUILD SUCCESS. JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6, Docker Engine 29.9.2 over mutual TLS.

**Results:**
- **Backend:** 254 tests, 0 failures or errors, 3 skipped. The skipped tests are the live checks for Anthropic, GitHub and GitLab (NOT_LIVE_VERIFIED, no credentials).
- **New tests:**
  - **`defects.DefectsIT`.** A defect raised from a failed manual execution is pre-filled and linked to the requirement, the test case and the execution. The test then walks the lifecycle:
    - only testers raise;
    - only DEVELOPER holders can be assigned;
    - the Developer agent takes ASSIGNED → IN_PROGRESS → FIXED with a real repository commit, and is refused everything else (BR-31);
    - RETEST is the platform's: a build on the old head, a failed build and a successful build containing the fix are fed to the run observer;
    - closure is refused with a failing execution, an execution from before the fix and an execution on an unlinked case, and is refused for the Developer and for an Owner without TESTER;
    - closure works with a newer passing re-execution;
    - reopening clears the fix, and FIXED again with an already-built commit goes straight to RETEST;
    - a failing re-execution reopens it.
  - **`DefectsIT`, Owner and export checks:** Owner requests for deferral and risk acceptance (pending, a single request, approve, reject with reason, the Owner deciding directly, agents never deciding); link validation (findings refused until M14); filters; CSV and XLSX export with formula cells neutralised; open defects in the delivery summary; and the `ck_defects_fixed` constraint.
  - **`defects.domain.IssueLifecycleTest`:** the SRS 6.4 table, and the groups per acting mode.
  - **`orchestration.OrchestrationIT.aDefectRaisedByTheTesterSendsAFixToDevelopment`:** in a running autonomous execution, the Tester agent's `create_defect` produces the fix task "Fix DEF-0001: …" in development. The task runs, counts one fix cycle and the execution completes; the delivery summary lists the open defect.
- **Frontend (Vitest):** 16 files, 58 tests, all passed (`vitest.txt`). New: `defects.test.tsx`, which covers listing, filtering and export links; transitions offered by the server, with an assignee; closure with a chosen passing re-execution; the Owner's decision on a request; and raising a defect from a failed execution under Testing.
- **Browser smoke:** `e2e/defects-smoke.cjs`, passed (`e2e/m13-run.log`, `m13-*.png`). The flow runs in the UI:
  1. A manual FAIL is recorded, and a defect is raised from that execution; it is pre-filled and linked.
  2. The defect is assigned, moved to In progress, then to Fixed with the repository's head commit.
  3. A **real Docker sandbox build** (`echo built`, exit 0) on that commit moves it to Ready for retest. The history shows "Platform" with the run ID.
  4. A passing manual re-execution is recorded, then chosen to close the defect.
  5. The CSV export is checked.
- **JaCoCo line coverage:** 89.7% overall, 88.7% on domain/application packages. Package figures: defects.application 85.9%, defects.domain 100%, defects.infrastructure 87.4%, defects.web 88.6%. The 80% gate is met.

| Test class | Tests | Failed | Skipped | Time (s) |
| --- | --- | --- | --- | --- |
| CodeRulesTest | 5 | 0 | 0 | 0.24 |
| ModularityTest | 3 | 0 | 0 | 15.03 |
| StartupConfigurationIT | 2 | 0 | 0 | 1.86 |
| access.AccessDecisionMatrixIT | 3 | 0 | 0 | 8.21 |
| access.CapabilityAdminIT | 6 | 0 | 0 | 7.10 |
| access.EndpointDeclarationIT | 2 | 0 | 0 | 1.54 |
| access.JobAuthorizationIT | 6 | 0 | 0 | 5.77 |
| agent.AgentRuntimeIT | 7 | 0 | 0 | 7.25 |
| agent.application.CapabilityMatrixIT | 1 | 0 | 0 | 51.98 |
| ai.AiGatewayIT | 6 | 0 | 0 | 3.85 |
| ai.AnthropicLiveIT | 1 | 0 | 1 | 0.02 |
| ai.api.UntrustedContentTest | 3 | 0 | 0 | 0.01 |
| ai.application.CostAndBackoffTest | 2 | 0 | 0 | 0.01 |
| ai.infrastructure.ClaudeAIProviderContractTest | 13 | 0 | 0 | 6.57 |
| approval.ApprovalIT | 5 | 0 | 0 | 2.52 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 0 | 2.03 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0 | 32.88 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0 | 3.21 |
| defects.DefectsIT | 1 | 0 | 0 | 34.91 |
| defects.domain.IssueLifecycleTest | 2 | 0 | 0 | 0.00 |
| execution.AgentBuildIT | 1 | 0 | 0 | 3.17 |
| execution.ManualRunIT | 2 | 0 | 0 | 4.46 |
| execution.SandboxIT | 5 | 0 | 0 | 18.86 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0 | 0.01 |
| governance.OptInIT | 2 | 0 | 0 | 6.98 |
| identity.AuthenticationIT | 16 | 0 | 0 | 6.68 |
| identity.BootstrapIT | 1 | 0 | 0 | 15.49 |
| identity.LastAdminIT | 1 | 0 | 0 | 2.68 |
| identity.PasswordResetIT | 3 | 0 | 0 | 2.10 |
| identity.SessionTimeoutIT | 1 | 0 | 0 | 9.02 |
| identity.UserAdminIT | 13 | 0 | 0 | 6.49 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0 | 0.01 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0 | 0.01 |
| identity.domain.TotpTest | 3 | 0 | 0 | 0.01 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0 | 0.42 |
| intake.IntakeIT | 3 | 0 | 0 | 44.03 |
| intake.UnscannedUploadIT | 1 | 0 | 0 | 3.11 |
| intake.infrastructure.ContentTypeDetectorTest | 9 | 0 | 0 | 0.12 |
| jobs.infrastructure.JobQueueIT | 12 | 0 | 0 | 4.58 |
| notification.application.EventStreamIT | 2 | 0 | 0 | 2.60 |
| orchestration.OrchestrationIT | 5 | 0 | 0 | 14.68 |
| orchestration.domain.PlanValidatorTest | 5 | 0 | 0 | 0.01 |
| platform.api.SecretMaskerTest | 5 | 0 | 0 | 0.00 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0 | 0.02 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0 | 0.00 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0 | 0.97 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0 | 0.04 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 0 | 1.84 |
| project.ProjectHardDeleteIT | 1 | 0 | 0 | 1.81 |
| project.ProjectIT | 10 | 0 | 0 | 5.05 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0 | 0.01 |
| requirements.AnalystIT | 1 | 0 | 0 | 8.10 |
| requirements.RequirementsIT | 4 | 0 | 0 | 9.10 |
| requirements.application.BaselineExporterTest | 1 | 0 | 0 | 0.00 |
| requirements.domain.RequirementDomainTest | 3 | 0 | 0 | 0.02 |
| scm.LocalRepositoryIT | 4 | 0 | 0 | 8.93 |
| scm.RemoteProvidersIT | 2 | 0 | 0 | 3.49 |
| scm.application.ScmWorkspaceSinkTest | 2 | 0 | 0 | 0.03 |
| scm.domain.ScmDomainTest | 3 | 0 | 0 | 0.01 |
| scm.infrastructure.ArchiveImporterTest | 3 | 0 | 0 | 0.10 |
| scm.infrastructure.GitHubAppJwtTest | 1 | 0 | 0 | 0.19 |
| scm.infrastructure.ScmLiveIT | 2 | 0 | 2 | 0.00 |
| scm.infrastructure.WorkspaceFileSystemTest | 2 | 0 | 0 | 0.04 |
| testing.TestRunsIT | 6 | 0 | 0 | 50.13 |
| testing.TestingIT | 1 | 0 | 0 | 2.29 |
| testing.domain.TestingDomainTest | 8 | 0 | 0 | 0.06 |
