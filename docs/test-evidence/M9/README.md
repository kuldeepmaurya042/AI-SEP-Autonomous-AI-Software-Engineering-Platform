# M9 Requirements and clarification — test evidence

**Run.** `mvn -B clean verify`, 2026-11-05. JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6. Docker Engine 29.9.2 over mutual TLS. The Anthropic API was simulated by WireMock 3.13.2.

**Results:**
- **Backend:** 203 tests, 0 failures, 0 errors, 1 skipped. The skipped test is the live API smoke test (NOT_LIVE_VERIFIED, no key).
- **Frontend (Vitest):** 12 files, 43 tests, all passed (`vitest.txt`).
- **Browser smoke:** `e2e/requirements-smoke.cjs`, 1 run, passed (`e2e/requirements-smoke-run.log`, screenshots `m9-*.png`).
- **JaCoCo line coverage:** 91.3% overall, 90.3% on domain/application packages, 91.2% for the requirements module. Classes: `RequirementService` 92.6%, `ClarificationService` 89.9%, `BaselineService` 90.8%, `AnalysisService` 92.9%, `BaselineExporter` 91.2%, `RequirementTools` 77.4%, `QuestionSimilarity` 100.0%, `DraftGuard` 100.0%. The 80% coverage gate is met.

| Test class | Tests | Failed | Skipped | Time (s) |
| --- | --- | --- | --- | --- |
| CodeRulesTest | 5 | 0 | 0 | 0.18 |
| ModularityTest | 3 | 0 | 0 | 12.23 |
| StartupConfigurationIT | 2 | 0 | 0 | 1.80 |
| access.AccessDecisionMatrixIT | 3 | 0 | 0 | 12.68 |
| access.CapabilityAdminIT | 6 | 0 | 0 | 7.26 |
| access.EndpointDeclarationIT | 2 | 0 | 0 | 33.48 |
| access.JobAuthorizationIT | 6 | 0 | 0 | 6.18 |
| agent.AgentRuntimeIT | 7 | 0 | 0 | 7.69 |
| ai.AiGatewayIT | 6 | 0 | 0 | 4.15 |
| ai.AnthropicLiveIT | 1 | 0 | 1 | 0.02 |
| ai.api.UntrustedContentTest | 3 | 0 | 0 | 0.02 |
| ai.application.CostAndBackoffTest | 2 | 0 | 0 | 0.01 |
| ai.infrastructure.ClaudeAIProviderContractTest | 13 | 0 | 0 | 6.79 |
| approval.ApprovalIT | 5 | 0 | 0 | 2.79 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 0 | 1.46 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0 | 0.15 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0 | 6.44 |
| execution.ManualRunIT | 2 | 0 | 0 | 3.93 |
| execution.SandboxIT | 5 | 0 | 0 | 14.85 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0 | 0.04 |
| governance.OptInIT | 2 | 0 | 0 | 6.58 |
| identity.AuthenticationIT | 16 | 0 | 0 | 6.01 |
| identity.BootstrapIT | 1 | 0 | 0 | 16.82 |
| identity.LastAdminIT | 1 | 0 | 0 | 2.88 |
| identity.PasswordResetIT | 3 | 0 | 0 | 2.08 |
| identity.SessionTimeoutIT | 1 | 0 | 0 | 9.15 |
| identity.UserAdminIT | 13 | 0 | 0 | 6.26 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0 | 0.01 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0 | 0.00 |
| identity.domain.TotpTest | 3 | 0 | 0 | 0.01 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0 | 0.42 |
| intake.IntakeIT | 3 | 0 | 0 | 49.33 |
| intake.UnscannedUploadIT | 1 | 0 | 0 | 2.84 |
| intake.infrastructure.ContentTypeDetectorTest | 9 | 0 | 0 | 0.12 |
| jobs.infrastructure.JobQueueIT | 10 | 0 | 0 | 3.20 |
| notification.application.EventStreamIT | 2 | 0 | 0 | 2.87 |
| platform.api.SecretMaskerTest | 5 | 0 | 0 | 0.00 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0 | 0.03 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0 | 0.01 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0 | 1.36 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0 | 0.04 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 0 | 1.69 |
| project.ProjectHardDeleteIT | 1 | 0 | 0 | 32.50 |
| project.ProjectIT | 10 | 0 | 0 | 5.35 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0 | 0.01 |
| requirements.AnalystIT | 1 | 0 | 0 | 8.64 |
| requirements.RequirementsIT | 4 | 0 | 0 | 9.60 |
| requirements.application.BaselineExporterTest | 1 | 0 | 0 | 0.00 |
| requirements.domain.RequirementDomainTest | 3 | 0 | 0 | 0.01 |

## What the tests showed

**`RequirementsIT` (4 tests, real HTTP and PostgreSQL):**
- **Requirements:** keys come from counters and are never reused. Edits need the expected version and return 409 VERSION_CONFLICT otherwise. Every edit adds an immutable version, and the application role cannot UPDATE or DELETE versions. Non-members get 404.
- **Questionnaire:** a submission without full coverage of the 12 categories and 4 lenses is refused. Duplicates are linked to the original. Draft and final answers both work. An optional question answered "as an assumption" creates an ASSUMPTION register entry. Follow-ups need an answered parent.
- **Baselines:** a draft is refused while mandatory questions are open (422). Editing a requirement while a draft is pending withdraws the draft, and the stale approval is then refused. Approval leads to BASELINED. Exports work in CSV, XLSX and MD with formula defusing. A change request produces baseline 3 and supersedes the previous one. Rejection returns the project to CLARIFICATION.

**`AnalystIT` (agent + simulated API):** the Requirements Analyst session runs as a job.
- **Extraction:** it read the typed document through `read_requirements`, wrapped as untrusted data. It submitted three requirements: two with sources were saved, and the one without a source was refused with a reason.
- **Questionnaire:** an incomplete submission (BACKUP_RECOVERY missing) came back as an error and saved nothing. The complete questionnaire and the registers were then saved, and the project moved to CLARIFICATION.
- **Follow-up run:** after an answer, the follow-up run linked its new question to Q-001 and detected a reworded repeat of Q-002 as a duplicate. `submit_baseline_draft` was refused while a mandatory question was open.
- **Access:** a non-member gets 404.

**Browser smoke (`requirements-smoke-run.log`):** first admin with MFA, then the model, price and Analyst definition, then the project with a typed document and an approved opt-in.
- **Analysis:** "Run requirements analysis" in the Requirements section completed the session in 5 steps, with the incomplete questionnaire refused as the model's error. The table showed FR-001..003 with their document sources.
- **Edit and baseline gate:** an edit created v2, and the history showed it with the changed words marked (FR-REQ-002). The baseline draft was blocked by the open mandatory question.
- **Clarification:** the mandatory question was answered and the optional one recorded as assumption A-001; registers showed A/C/R entries.
- **Baseline approval:** the draft moved the project to BASELINE_PENDING. The Owner approved it in Approvals, and the project became BASELINED.
- **Exports:** the Excel export downloaded as a valid XLSX (PK header). The Markdown export lists the requirements with sources.
- **Change request:** "Gift cards" (ADD) was approved and produced baseline 2 (4 requirements), with baseline 1 SUPERSEDED.

**Defects found by the smoke and fixed:**
- The project's allowed operations were not refreshed after a checkpoint decision, so "New change request" stayed hidden. Fixed by D-118, with a regression assertion in `governance.test.tsx`.
- A change switched from Modify to Add sent no type or priority. Fixed, and covered by a new Vitest case.

## Not verified live
- **Anthropic API:** NOT_LIVE_VERIFIED. There is no key, and all Analyst behaviour was exercised against recorded-format streams (RSK-16).
- **Model output quality:** the quality of real model extraction, questions and coverage judgements cannot be verified without the live API. The platform-side validation that constrains it is verified.
