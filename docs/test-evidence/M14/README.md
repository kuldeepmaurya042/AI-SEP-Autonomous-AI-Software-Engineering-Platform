# M14 Security testing — test evidence

**Run.** `mvn -B clean verify`, 2026-11-11, BUILD SUCCESS. JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6, Docker Engine 29.9.2 over mutual TLS.

**Scanner images**, built from checksum-verified downloads (D-168):
- `aisep/zap:1`: ZAP 2.17.0.
- `aisep/trivy:1`: Trivy 0.76.2, with no vulnerability database.
- `aisep/depcheck:1`: Dependency-Check 13.0.0, with no NVD data.
- `aisep/depcheck:test-fixture`: the same tool with a one-record test feed. `CVE-2099-0001` is labelled as not a real vulnerability (D-173).

**Results:**
- **Backend:** 262 tests, 0 failures or errors, 3 skipped. The skipped tests are the live Anthropic, GitHub and GitLab checks (NOT_LIVE_VERIFIED).
- **`securitytesting.SecurityIT`** runs against the real Docker sandbox. Each scan's recorded summary is in `security-it-scans.log`.
  - **Scope rules:** no scan without a confirmed scope; external targets refused (D-167); viewers and Owners without the capability cannot propose; agents propose and only a person confirms; tools and targets outside the scope are refused.
  - **ZAP:** baseline and authenticated active scans against the project's static-web test environment. The header value never appears in commands or responses.
  - **Trivy:** configuration and secret scans of the source. The secret's value is never copied. An image scan of a registered runtime image runs the secret checks and says that vulnerabilities were not scanned. The filesystem vulnerability scan is NOT_RUN, with the reason "no Trivy vulnerability database".
  - **Dependency-Check:** run with the test-fixture image; it finds the fixture CVE in `commons-io`.
  - **Fix and verification:** a Developer fixes the secret and commits. A real sandbox build containing the fix moves the finding to RETEST. Re-running the originating Trivy secret scan closes it.
  - **AI review findings** stay unconfirmed until evidence is given, then are confirmed.
  - **Links and decisions:** a defect is raised for the CVE and linked both ways. A deferral is approved by the Owner.
  - **SonarQube:** imported from a simulated server using the documented Web API format; the CWE comes from the rule.
  - **Report:** the Security Assessment Report (JSON and Markdown) lists the tools not run, keeps unconfirmed review findings apart, and lists the findings that block release.
- **`securitytesting.SecurityRulesIT`** covers rules that need no sandbox:
  - scope validation reporting every problem at once, a future window, a duplicate confirmation, and scans outside the window;
  - versioned threat models through the agent tool and REST;
  - the Security Tester tools;
  - confirmation evidence rules;
  - lifecycle checks, Owner rejection and approval, and filters;
  - the report and the SonarQube settings validation.
- **`securitytesting.domain.FindingNormalizersTest`** reads real reports produced on the build host (ZAP 2.17.0, Trivy 0.76.2, Dependency-Check 13.0.0 with test-fixture data) plus a SonarQube page written from the documented format. It also covers threat-model validation.
- **Frontend (Vitest):** 17 files, 62 tests, all passed (`vitest.txt`). New: `security.test.tsx`.
- **Browser smoke:** `e2e/security-smoke.cjs`, passed (`e2e/m14-run.log`, `m14-*.png`). In the UI, a scope with an authenticated test-environment target is proposed and confirmed. A Trivy secret scan and a ZAP baseline scan then run in the real sandbox, the findings from their reports appear, and the finding detail, the assessment with tools not run and the Markdown report are checked.
- **JaCoCo line coverage:** 89.4% overall, 88.2% on domain/application packages. Package figures: securitytesting.application 86.6%, domain 82.5%, infrastructure 90.1%, web 94.9%. The 80% gate is met.

**Not live-verified:** Trivy vulnerability scans and Dependency-Check with real NVD data (no database reachable here, RSK-19); SonarQube against a real server (RSK-20).

| Test class | Tests | Failed | Skipped | Time (s) |
| --- | --- | --- | --- | --- |
| CodeRulesTest | 5 | 0 | 0 | 0.22 |
| ModularityTest | 3 | 0 | 0 | 14.33 |
| StartupConfigurationIT | 2 | 0 | 0 | 1.97 |
| access.AccessDecisionMatrixIT | 3 | 0 | 0 | 8.76 |
| access.CapabilityAdminIT | 6 | 0 | 0 | 37.07 |
| access.EndpointDeclarationIT | 2 | 0 | 0 | 1.62 |
| access.JobAuthorizationIT | 6 | 0 | 0 | 5.95 |
| agent.AgentRuntimeIT | 7 | 0 | 0 | 6.93 |
| agent.application.CapabilityMatrixIT | 1 | 0 | 0 | 53.76 |
| ai.AiGatewayIT | 6 | 0 | 0 | 3.80 |
| ai.AnthropicLiveIT | 1 | 0 | 1 | 0.01 |
| ai.api.UntrustedContentTest | 3 | 0 | 0 | 0.01 |
| ai.application.CostAndBackoffTest | 2 | 0 | 0 | 0.01 |
| ai.infrastructure.ClaudeAIProviderContractTest | 13 | 0 | 0 | 6.13 |
| approval.ApprovalIT | 5 | 0 | 0 | 2.55 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 0 | 1.99 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0 | 32.97 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0 | 3.18 |
| defects.DefectsIT | 1 | 0 | 0 | 3.56 |
| defects.domain.IssueLifecycleTest | 2 | 0 | 0 | 0.00 |
| execution.AgentBuildIT | 1 | 0 | 0 | 3.41 |
| execution.ManualRunIT | 2 | 0 | 0 | 4.42 |
| execution.SandboxIT | 5 | 0 | 0 | 18.70 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0 | 0.02 |
| governance.OptInIT | 2 | 0 | 0 | 6.85 |
| identity.AuthenticationIT | 16 | 0 | 0 | 6.52 |
| identity.BootstrapIT | 1 | 0 | 0 | 15.96 |
| identity.LastAdminIT | 1 | 0 | 0 | 2.64 |
| identity.PasswordResetIT | 3 | 0 | 0 | 2.23 |
| identity.SessionTimeoutIT | 1 | 0 | 0 | 9.40 |
| identity.UserAdminIT | 13 | 0 | 0 | 6.21 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0 | 0.02 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0 | 0.01 |
| identity.domain.TotpTest | 3 | 0 | 0 | 0.02 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0 | 0.47 |
| intake.IntakeIT | 3 | 0 | 0 | 41.52 |
| intake.UnscannedUploadIT | 1 | 0 | 0 | 3.35 |
| intake.infrastructure.ContentTypeDetectorTest | 9 | 0 | 0 | 0.12 |
| jobs.infrastructure.JobQueueIT | 12 | 0 | 0 | 4.44 |
| notification.application.EventStreamIT | 2 | 0 | 0 | 2.56 |
| orchestration.OrchestrationIT | 5 | 0 | 0 | 16.09 |
| orchestration.domain.PlanValidatorTest | 5 | 0 | 0 | 0.01 |
| platform.api.SecretMaskerTest | 5 | 0 | 0 | 0.00 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0 | 0.01 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0 | 0.00 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0 | 1.01 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0 | 0.05 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 0 | 1.59 |
| project.ProjectHardDeleteIT | 1 | 0 | 0 | 1.90 |
| project.ProjectIT | 10 | 0 | 0 | 4.58 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0 | 0.03 |
| requirements.AnalystIT | 1 | 0 | 0 | 8.17 |
| requirements.RequirementsIT | 4 | 0 | 0 | 9.60 |
| requirements.application.BaselineExporterTest | 1 | 0 | 0 | 0.01 |
| requirements.domain.RequirementDomainTest | 3 | 0 | 0 | 0.01 |
| scm.LocalRepositoryIT | 4 | 0 | 0 | 9.21 |
| scm.RemoteProvidersIT | 2 | 0 | 0 | 3.43 |
| scm.application.ScmWorkspaceSinkTest | 2 | 0 | 0 | 0.03 |
| scm.domain.ScmDomainTest | 3 | 0 | 0 | 0.01 |
| scm.infrastructure.ArchiveImporterTest | 3 | 0 | 0 | 0.07 |
| scm.infrastructure.GitHubAppJwtTest | 1 | 0 | 0 | 0.18 |
| scm.infrastructure.ScmLiveIT | 2 | 0 | 2 | 0.01 |
| scm.infrastructure.WorkspaceFileSystemTest | 2 | 0 | 0 | 0.02 |
| securitytesting.SecurityIT | 1 | 0 | 0 | 59.61 |
| securitytesting.SecurityRulesIT | 1 | 0 | 0 | 2.93 |
| securitytesting.domain.FindingNormalizersTest | 6 | 0 | 0 | 0.02 |
| testing.TestRunsIT | 6 | 0 | 0 | 25.10 |
| testing.TestingIT | 1 | 0 | 0 | 2.47 |
| testing.domain.TestingDomainTest | 8 | 0 | 0 | 0.06 |
