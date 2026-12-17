# M4 Approvals and governance — test evidence

Run: `mvn -B clean verify` on 2026-10-31, JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6.

**Backend: 136 tests, 0 failures, 0 errors, 0 skipped.** Frontend (Vitest): 6 files, 26 tests, all passed. JaCoCo line coverage: 93.5% overall, 93.0% on domain/application packages; coverage gate (80%) met.

| Test class | Tests | Failed | Time (s) |
| --- | --- | --- | --- |
| CodeRulesTest | 3 | 0 | 0.14 |
| ModularityTest | 3 | 0 | 8.27 |
| StartupConfigurationIT | 2 | 0 | 2.05 |
| access.AccessDecisionMatrixIT | 3 | 0 | 10.81 |
| access.CapabilityAdminIT | 6 | 0 | 7.11 |
| access.EndpointDeclarationIT | 2 | 0 | 1.13 |
| access.JobAuthorizationIT | 6 | 0 | 5.61 |
| approval.ApprovalIT | 5 | 0 | 2.72 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 1.55 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0.18 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 1.08 |
| governance.OptInIT | 2 | 0 | 2.33 |
| identity.AuthenticationIT | 16 | 0 | 6.60 |
| identity.BootstrapIT | 1 | 0 | 14.10 |
| identity.LastAdminIT | 1 | 0 | 2.39 |
| identity.PasswordResetIT | 3 | 0 | 1.57 |
| identity.SessionTimeoutIT | 1 | 0 | 8.81 |
| identity.UserAdminIT | 13 | 0 | 5.71 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0.01 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0.00 |
| identity.domain.TotpTest | 3 | 0 | 0.02 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0.42 |
| jobs.infrastructure.JobQueueIT | 10 | 0 | 2.83 |
| platform.api.SecretMaskerTest | 5 | 0 | 0.00 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0.03 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0.00 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0.81 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0.06 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 6.10 |
| project.ProjectHardDeleteIT | 1 | 0 | 1.50 |
| project.ProjectIT | 10 | 0 | 5.48 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0.01 |

## Browser smoke test (real JAR, real PostgreSQL 18.6, Chromium via Playwright)

`source/e2e/governance-smoke.cjs` against `target/ai-sep.jar` on an empty database. Output: `e2e/run.log`. Verified: a new project shows AI actions unavailable with the reason; the Owner opens the Cloud AI page, the disclosure states what is sent, to whom (Anthropic), the provider's retention terms (30 days, with the published exceptions), risks and revocation; the request needs the "I have read" confirmation; the administrator reviews the same disclosure version and approves; the Owner sees the scope approved and the unavailability notice disappears; the administrator revokes with a reason and the notice returns; after archiving, the administrator's DELETE without an authorization is refused (403); the delete dialog then requests and approves a destructive-operation authorization and deletes; the project is gone (404).

Checkpoint decisions are not part of the browser run because no module produces approvable artifacts until M9 (requirements baseline); `ApprovalIT` covers them against a stand-in artifact source.

Defects found and fixed during this increment's verification: (1) the administrator-override button in the decision dialog could never be enabled (frontend test); (2) a refused decision on a changed artifact rolled back the "superseded" mark (integration test); (3) the hard-delete button was hidden because the UI hint required the authorization that the delete flow itself obtains (browser run); the UI hint now ignores only that last check, and the server still enforces it.

Files: `surefire/`, `jacoco.csv`, `jacoco-html.zip`, `vitest.txt`, `e2e/`.
