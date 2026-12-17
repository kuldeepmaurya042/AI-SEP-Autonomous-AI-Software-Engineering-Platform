# M17 Dashboards and notifications — test evidence

**Run:** `mvn -B clean verify` on 2026-11-12, BUILD SUCCESS. Environment: JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6, Docker Engine over mutual TLS. The frontend was changed afterwards (theme contrast, notification list markup, two group roles). It was rebuilt and its 79 Vitest tests passed with the final code (`vitest.txt`); the browser smoke ran against that package.

## Results

**Backend:** 327 tests ran; 0 failed or errored; 3 were skipped. The skipped ones are the live Anthropic, GitHub and GitLab tests, recorded as NOT_LIVE_VERIFIED.

**`notification.domain.NotificationRulesTest`** (8 tests) checks who is notified of what:
- questions go to everyone who may answer, and to the actor when the Analyst asked on the actor's behalf;
- approvals go only to those who may decide;
- job outcomes go to the requester of top-level jobs. Child jobs, retries, `PAUSED_CHILD`, the person's own cancel and system jobs notify nobody; a permission stop is reported;
- capability, membership and MFA changes go to the affected user;
- opt-in requests go to administrators; opt-in decisions go to the Owners and the requester;
- infected uploads go to administrators and the uploader;
- budget thresholds go to administrators, plus the Owners (project budget) or the user (personal budget);
- the actor is never notified of their own action; denied and unrelated records notify nobody.

**`notification.NotificationsIT`** (real SMTP to a local test server):
- **Membership change.** The member is notified; the Owner who acted is not. The unread count and the unread-count endpoint agree. Another user marking the notification read gets 404; the recipient marks it read. The unread filter works, and an invalid cursor gives 400.
- **E-mail preferences.** E-mail is off by default and SMTP is reported available, with 9 notification types. An unknown type gives 400, a missing flag gives 400, a save is versioned, and a stale version gives 409.
- **Capability grant.** It is pushed live on the user's event stream (`event:notification`). It is e-mailed over SMTP: the recipient, sender and subject are checked, the link uses the public base URL, and the e-mail status is SENT.
- **Opt-in.** The request notifies administrators. Approval notifies the Owner, who is also the requester, exactly once. A viewer is not notified, and no e-mail goes to people who did not opt in. Read-all works.
- **Questions from the Analyst.** They reach the Owner and the Contributor, not the Viewer.
- **Baseline submitted by a Contributor.** Only the Owner is notified.
- **Jobs.** A finished and a failed top-level job notify their requester. The child job notifies nobody. The link goes to the project's activity, and no e-mail is requested without opt-in.

**Other integration tests:**
- `intake.IntakeIT`: an infected upload notifies the uploader and the administrators (OPEN-M6-01 closed).
- `ai.AiGatewayIT`: crossing the warning threshold notifies the budget holder and the administrators once.
- `notification.application.EventStreamIT`: the user stream carries the user's own job events and notifications.
- `execution.ManualRunIT`: build output is streamed on the project event stream before the run finishes (FR-EXE-011).

**`dashboard.DashboardIT`:**
- Each user gets 10 panels in the documented order, covering only their own memberships:
  - an Owner sees the pending baseline approval of their project, not of another project;
  - a Viewer sees the project but no decisions;
  - another user sees only their own project;
  - an administrator sees no projects on the user dashboard (own memberships only);
  - an unauthenticated request gets 401.
- The administrator dashboard has 12 indicators in the documented order, each with a valid status and headline, none failing. Users, projects, approvals, failed sign-ins, storage, execution host, AI key, SMTP and malware scanning are checked. A user gets 403.

**Frontend (Vitest):** 21 files, 79 tests, all passed (`vitest.txt`). The new file `dashboard.test.tsx` covers:
- the notification centre (unread badge, latest notifications, open and read, mark all read);
- live refresh from the stream;
- the notifications page (filters, e-mail status, versioned preference save, SMTP-off note);
- the user dashboard (10 panels, links, statuses, empty texts);
- the administrator dashboard (12 indicators; not shown to users).

Each dashboard and notification screen is checked with axe-core for WCAG 2.1 A/AA with no violations; colour contrast is checked in the browser. `runs.test.tsx` adds the live output dialog.

**Browser smoke:** `e2e/dashboard-smoke.cjs` passed (`e2e/m17-run.log`, `m17-*.png`) against the packaged JAR:
- the administrator dashboard showed 12 indicators;
- the administrator created a user, who changed the password and saw 10 panels;
- an administrator's capability grant reached the user's notification centre live, 86 ms after the grant, without a reload;
- the user opened and read the notification, and saw the notification settings with the SMTP note;
- the user was refused the admin API (403);
- axe-core in real Chromium, colour contrast included, found 0 violations on the administrator dashboard, the user dashboard, the notification centre and the notifications page.

**Found and fixed by the accessibility checks (D-193):**
- default information and warning chips failed AA contrast; the theme colours were darkened (contrast 7.4:1 and 5.6:1);
- the notification list put buttons directly in a list;
- two `aria-label`s sat on elements without a role;
- an indicator link had an accessible name with a missing space.

**JaCoCo line coverage:** 90.0% overall, 89.2% on domain/application packages. By new package:

| Package | Line coverage |
| --- | --- |
| notification.application | 91.2% |
| notification.domain | 97.7% |
| notification.infrastructure | 98.2% |
| notification.web | 83.3% |
| dashboard.application | 84.0% |
| dashboard.spi | 100% |
| dashboard.web | 100% |

The 80% per-package gate is met.

**Open:** the indicator and panel lists are a working list (D-189) until the sponsor confirms §17.1/§17.2 (OPEN-M17-01).

| Test class | Tests | Failed | Skipped | Time (s) |
| --- | --- | --- | --- | --- |
| CodeRulesTest | 5 | 0 | 0 | 0.266 |
| ModularityTest | 3 | 0 | 0 | 16.91 |
| StartupConfigurationIT | 2 | 0 | 0 | 1.847 |
| access.AccessDecisionMatrixIT | 3 | 0 | 0 | 10.62 |
| access.CapabilityAdminIT | 6 | 0 | 0 | 36.99 |
| access.EndpointDeclarationIT | 2 | 0 | 0 | 1.560 |
| access.JobAuthorizationIT | 6 | 0 | 0 | 5.686 |
| agent.AgentRuntimeIT | 7 | 0 | 0 | 6.642 |
| agent.application.CapabilityMatrixIT | 1 | 0 | 0 | 52.72 |
| ai.AiGatewayIT | 6 | 0 | 0 | 3.799 |
| ai.AnthropicLiveIT | 1 | 0 | 1 | 0.030 |
| ai.api.UntrustedContentTest | 3 | 0 | 0 | 0.010 |
| ai.application.CostAndBackoffTest | 2 | 0 | 0 | 0.008 |
| ai.infrastructure.ClaudeAIProviderContractTest | 13 | 0 | 0 | 6.316 |
| approval.ApprovalIT | 5 | 0 | 0 | 2.612 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 0 | 4.734 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0 | 32.98 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0 | 33.43 |
| dashboard.DashboardIT | 2 | 0 | 0 | 6.468 |
| defects.DefectsIT | 1 | 0 | 0 | 7.664 |
| defects.domain.IssueLifecycleTest | 2 | 0 | 0 | 0.005 |
| documents.DocumentsIT | 1 | 0 | 0 | 55.60 |
| documents.domain.DocumentAssemblerTest | 5 | 0 | 0 | 0.019 |
| documents.infrastructure.DocumentRenderingTest | 26 | 0 | 0 | 7.002 |
| execution.AgentBuildIT | 1 | 0 | 0 | 3.640 |
| execution.ManualRunIT | 2 | 0 | 0 | 3.710 |
| execution.SandboxIT | 5 | 0 | 0 | 19.25 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0 | 0.023 |
| governance.OptInIT | 2 | 0 | 0 | 7.108 |
| identity.AuthenticationIT | 16 | 0 | 0 | 5.986 |
| identity.BootstrapIT | 1 | 0 | 0 | 16.24 |
| identity.LastAdminIT | 1 | 0 | 0 | 2.739 |
| identity.PasswordResetIT | 3 | 0 | 0 | 2.415 |
| identity.SessionTimeoutIT | 1 | 0 | 0 | 9.672 |
| identity.UserAdminIT | 13 | 0 | 0 | 5.504 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0 | 0.021 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0 | 0.005 |
| identity.domain.TotpTest | 3 | 0 | 0 | 0.020 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0 | 0.423 |
| intake.IntakeIT | 3 | 0 | 0 | 39.95 |
| intake.UnscannedUploadIT | 1 | 0 | 0 | 3.736 |
| intake.infrastructure.ContentTypeDetectorTest | 9 | 0 | 0 | 0.134 |
| jobs.infrastructure.JobQueueIT | 12 | 0 | 0 | 4.698 |
| notification.NotificationsIT | 2 | 0 | 0 | 3.652 |
| notification.application.EventStreamIT | 2 | 0 | 0 | 6.602 |
| notification.domain.NotificationRulesTest | 8 | 0 | 0 | 0.022 |
| orchestration.OrchestrationIT | 5 | 0 | 0 | 16.80 |
| orchestration.domain.PlanValidatorTest | 5 | 0 | 0 | 0.009 |
| platform.api.SecretMaskerTest | 5 | 0 | 0 | 0.014 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0 | 0.018 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0 | 0.007 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0 | 1.138 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0 | 0.075 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 0 | 2.150 |
| project.ProjectHardDeleteIT | 1 | 0 | 0 | 1.987 |
| project.ProjectIT | 10 | 0 | 0 | 4.332 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0 | 0.003 |
| release.ReleaseIT | 2 | 0 | 0 | 33.77 |
| release.domain.ReleaseEvaluatorTest | 17 | 0 | 0 | 0.056 |
| requirements.AnalystIT | 1 | 0 | 0 | 8.002 |
| requirements.RequirementsIT | 4 | 0 | 0 | 8.892 |
| requirements.application.BaselineExporterTest | 1 | 0 | 0 | 0.001 |
| requirements.domain.RequirementDomainTest | 3 | 0 | 0 | 0.013 |
| scm.LocalRepositoryIT | 4 | 0 | 0 | 8.763 |
| scm.RemoteProvidersIT | 2 | 0 | 0 | 4.412 |
| scm.application.ScmWorkspaceSinkTest | 2 | 0 | 0 | 0.047 |
| scm.domain.ScmDomainTest | 3 | 0 | 0 | 0.008 |
| scm.infrastructure.ArchiveImporterTest | 3 | 0 | 0 | 0.115 |
| scm.infrastructure.GitHubAppJwtTest | 1 | 0 | 0 | 0.190 |
| scm.infrastructure.ScmLiveIT | 2 | 0 | 2 | 0.005 |
| scm.infrastructure.WorkspaceFileSystemTest | 2 | 0 | 0 | 0.030 |
| securitytesting.SecurityIT | 1 | 0 | 0 | 66.69 |
| securitytesting.SecurityRulesIT | 1 | 0 | 0 | 3.370 |
| securitytesting.domain.FindingNormalizersTest | 6 | 0 | 0 | 0.019 |
| testing.TestRunsIT | 6 | 0 | 0 | 23.39 |
| testing.TestingIT | 1 | 0 | 0 | 2.703 |
| testing.domain.TestingDomainTest | 8 | 0 | 0 | 0.046 |
| traceability.domain.TraceGraphTest | 2 | 0 | 0 | 0.006 |
