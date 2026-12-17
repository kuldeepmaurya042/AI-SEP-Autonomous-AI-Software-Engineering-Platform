# M16 Release management — test evidence

**Run:** `mvn -B clean verify` on 2026-11-12, BUILD SUCCESS. Environment: JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6, Docker Engine over mutual TLS.

## Results

**Backend:** 315 tests ran; 0 failed or errored; 3 were skipped. The skipped ones are the live Anthropic, GitHub and GitLab tests, recorded as NOT_LIVE_VERIFIED.

**`release.domain.ReleaseEvaluatorTest`** (17 tests):
- Each of REL-01..REL-15 is checked with a case where it is met and at least one where it is not, each with its reason.
- All criteria met gives READY.
- REL-14 alone missing gives "preparable".
- Nothing is preparable while the execution runs.
- A limited scope is never ready (BR-42).
- The four stage statuses are evaluated separately, including the testing-completion approval.
- The required document set depends on the target scope.

**`release.ReleaseIT`** (real Docker sandbox, simulated Anthropic API), scenario 1 — a full-scope autonomous project:
- **Execution:** the orchestration engine runs all five stages. The Architect submits every artifact type and an ADR; the Developer commits; the Security agent submits a threat model. The execution completes and the project stays IN_PROGRESS.
- **Readiness before evidence:** 15 criteria, each with detail and evidence. Preparing is refused with 422 CRITERIA_NOT_MET, naming the unmet criteria other than REL-14. No state endpoint exists: PUT /state and POST /transitions both give 404/405. A viewer gets 403. Deployment verification without a guide gives NO_GUIDE.
- **Evidence through the API:**
  - A build at the head.
  - An automated case run by the project's own test commands, with the PASS recorded at the head commit.
  - A confirmed scope and an INGESTED Trivy secret scan.
  - The Owner's deviation for the untested FR-002:
    - a contributor gets 403; a short reason gets 400; an unknown requirement is refused; a duplicate gets 409;
    - withdrawing it makes REL-12 unmet again, and recording it again makes REL-12 met.
  - The 10 required documents, all COMPLETE at the head.
  - A DEPLOY run from the guide's commands on a fresh copy of the source, with exit 0.
- **Automatic candidate:** the candidate is prepared and packaged without a request, and the project reaches READY_FOR_RELEASE, with all 15 criteria met and all four stage statuses reached. A second prepare is refused while one is open.
- **Package:** it contains the manifest, the source archive, build evidence, document PDFs and the five reports. Its SHA-256 matches the header and the record, and the manifest hash matches.
- **Final release approval:**
  - A contributor gets 403.
  - CHANGES_REQUESTED supersedes R1 and returns the project to IN_PROGRESS. R1 is not prepared again automatically.
  - An invalid label gives 400. A contributor prepares R2 "1.0.0", the project is READY again, and the Owner approves: RELEASED, with the release time.
  - The admin can read it.
- **After the release:**
  - A post-release defect links to the release (DATA-11).
  - The audit events are present, with two READY_FOR_RELEASE and two preparations.
  - RELEASE trace links point to the commit, the baseline and the document versions.
  - DELETE on releases and UPDATE on release artifacts are refused by the database with "permission denied".

**`release.ReleaseIT`**, scenario 2: an ARCHITECTURE-only project ends DELIVERED_LIMITED_SCOPE. It is not ready and not preparable. REL-15 names the stages that were not performed. Preparing is refused, and no release exists.

**`defects.DefectsIT`:** an unknown release link now gives 400 UNKNOWN_RELEASE (the release module resolves release keys).

**Found by ReleaseIT and fixed (D-184):** the project's lifecycle state was part of the `project.overview` document dataset. Entering READY_FOR_RELEASE therefore flagged every required document for review, and that superseded the candidate at once.

**Frontend (Vitest):** 20 files, 72 tests, all passed (`vitest.txt`). The new file `release.test.tsx` covers:
- criteria with evidence links;
- stage statuses;
- recording and withdrawing a deviation;
- verifying the deployment;
- preparing with a label, with package links;
- read-only for a viewer.

**Browser smoke:** `e2e/release-smoke.cjs` passed (`e2e/m16-run.log`, `m16-*.png`). It ran against the packaged JAR, with WireMock simulating the agents:
- a full-scope autonomous run;
- the Release section showing 7 of 15 met, then the evidence;
- a deviation recorded and a deployment verified in the UI (DEPLOY, exit 0);
- automatic candidate and READY_FOR_RELEASE, with every criterion shown met with evidence;
- final release approved under Approvals;
- the Release section showing RELEASED;
- the package downloaded in the browser, its SHA-256 equal to the recorded value and the header.

**JaCoCo line coverage:** 90.0% overall, 89.1% on domain/application packages. By release package:

| Package | Line coverage |
| --- | --- |
| release.application | 85.6% |
| release.domain | 99.7% |
| release.infrastructure | 98.0% |
| release.web | 91.7% |

The 80% per-package gate is met.

**Not live-verified:** REL-13 verifies the guide's build and test commands in the sandbox, not a deployment to a real target system; production deployment is out of v1 scope (RSK-24).

| Test class | Tests | Failed | Skipped | Time (s) |
| --- | --- | --- | --- | --- |
| CodeRulesTest | 5 | 0 | 0 | 0.242 |
| ModularityTest | 3 | 0 | 0 | 15.20 |
| StartupConfigurationIT | 2 | 0 | 0 | 1.880 |
| access.AccessDecisionMatrixIT | 3 | 0 | 0 | 9.551 |
| access.CapabilityAdminIT | 6 | 0 | 0 | 36.79 |
| access.EndpointDeclarationIT | 2 | 0 | 0 | 1.377 |
| access.JobAuthorizationIT | 6 | 0 | 0 | 5.502 |
| agent.AgentRuntimeIT | 7 | 0 | 0 | 6.424 |
| agent.application.CapabilityMatrixIT | 1 | 0 | 0 | 52.14 |
| ai.AiGatewayIT | 6 | 0 | 0 | 3.749 |
| ai.AnthropicLiveIT | 1 | 0 | 1 | 0.019 |
| ai.api.UntrustedContentTest | 3 | 0 | 0 | 0.005 |
| ai.application.CostAndBackoffTest | 2 | 0 | 0 | 0.006 |
| ai.infrastructure.ClaudeAIProviderContractTest | 13 | 0 | 0 | 6.125 |
| approval.ApprovalIT | 5 | 0 | 0 | 2.271 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 0 | 5.195 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0 | 32.99 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0 | 3.423 |
| defects.DefectsIT | 1 | 0 | 0 | 7.439 |
| defects.domain.IssueLifecycleTest | 2 | 0 | 0 | 0.004 |
| documents.DocumentsIT | 1 | 0 | 0 | 56.36 |
| documents.domain.DocumentAssemblerTest | 5 | 0 | 0 | 0.013 |
| documents.infrastructure.DocumentRenderingTest | 26 | 0 | 0 | 6.801 |
| execution.AgentBuildIT | 1 | 0 | 0 | 4.746 |
| execution.ManualRunIT | 2 | 0 | 0 | 4.530 |
| execution.SandboxIT | 5 | 0 | 0 | 18.16 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0 | 0.017 |
| governance.OptInIT | 2 | 0 | 0 | 6.855 |
| identity.AuthenticationIT | 16 | 0 | 0 | 6.202 |
| identity.BootstrapIT | 1 | 0 | 0 | 16.31 |
| identity.LastAdminIT | 1 | 0 | 0 | 3.225 |
| identity.PasswordResetIT | 3 | 0 | 0 | 2.297 |
| identity.SessionTimeoutIT | 1 | 0 | 0 | 9.204 |
| identity.UserAdminIT | 13 | 0 | 0 | 5.450 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0 | 0.022 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0 | 0.006 |
| identity.domain.TotpTest | 3 | 0 | 0 | 0.016 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0 | 0.434 |
| intake.IntakeIT | 3 | 0 | 0 | 39.69 |
| intake.UnscannedUploadIT | 1 | 0 | 0 | 3.500 |
| intake.infrastructure.ContentTypeDetectorTest | 9 | 0 | 0 | 0.131 |
| jobs.infrastructure.JobQueueIT | 12 | 0 | 0 | 4.555 |
| notification.application.EventStreamIT | 2 | 0 | 0 | 2.760 |
| orchestration.OrchestrationIT | 5 | 0 | 0 | 16.37 |
| orchestration.domain.PlanValidatorTest | 5 | 0 | 0 | 0.017 |
| platform.api.SecretMaskerTest | 5 | 0 | 0 | 0.004 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0 | 0.029 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0 | 0.003 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0 | 1.353 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0 | 0.050 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 0 | 1.966 |
| project.ProjectHardDeleteIT | 1 | 0 | 0 | 1.958 |
| project.ProjectIT | 10 | 0 | 0 | 3.651 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0 | 0.004 |
| release.ReleaseIT | 2 | 0 | 0 | 32.29 |
| release.domain.ReleaseEvaluatorTest | 17 | 0 | 0 | 0.063 |
| requirements.AnalystIT | 1 | 0 | 0 | 8.213 |
| requirements.RequirementsIT | 4 | 0 | 0 | 8.973 |
| requirements.application.BaselineExporterTest | 1 | 0 | 0 | 0.003 |
| requirements.domain.RequirementDomainTest | 3 | 0 | 0 | 0.009 |
| scm.LocalRepositoryIT | 4 | 0 | 0 | 9.217 |
| scm.RemoteProvidersIT | 2 | 0 | 0 | 3.727 |
| scm.application.ScmWorkspaceSinkTest | 2 | 0 | 0 | 0.030 |
| scm.domain.ScmDomainTest | 3 | 0 | 0 | 0.007 |
| scm.infrastructure.ArchiveImporterTest | 3 | 0 | 0 | 0.084 |
| scm.infrastructure.GitHubAppJwtTest | 1 | 0 | 0 | 0.314 |
| scm.infrastructure.ScmLiveIT | 2 | 0 | 2 | 0.003 |
| scm.infrastructure.WorkspaceFileSystemTest | 2 | 0 | 0 | 0.023 |
| securitytesting.SecurityIT | 1 | 0 | 0 | 59.19 |
| securitytesting.SecurityRulesIT | 1 | 0 | 0 | 2.777 |
| securitytesting.domain.FindingNormalizersTest | 6 | 0 | 0 | 0.018 |
| testing.TestRunsIT | 6 | 0 | 0 | 22.39 |
| testing.TestingIT | 1 | 0 | 0 | 2.129 |
| testing.domain.TestingDomainTest | 8 | 0 | 0 | 0.049 |
| traceability.domain.TraceGraphTest | 2 | 0 | 0 | 0.012 |
