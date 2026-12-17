# M3 Projects — test evidence

Run: `mvn -B clean verify` on 2026-10-31, JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6.

**Backend: 128 tests, 0 failures, 0 errors, 0 skipped.** Frontend (Vitest): 5 files, 22 tests, all passed. JaCoCo line coverage: 93.4% overall, 93.7% on domain/application packages; coverage gate (80%) met.

| Test class | Tests | Failed | Time (s) |
| --- | --- | --- | --- |
| CodeRulesTest | 3 | 0 | 0.20 |
| ModularityTest | 3 | 0 | 8.31 |
| StartupConfigurationIT | 2 | 0 | 1.60 |
| access.AccessDecisionMatrixIT | 3 | 0 | 10.73 |
| access.CapabilityAdminIT | 6 | 0 | 6.87 |
| access.EndpointDeclarationIT | 2 | 0 | 1.20 |
| access.JobAuthorizationIT | 6 | 0 | 5.58 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0.20 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0.99 |
| identity.AuthenticationIT | 16 | 0 | 7.19 |
| identity.BootstrapIT | 1 | 0 | 13.65 |
| identity.LastAdminIT | 1 | 0 | 2.24 |
| identity.PasswordResetIT | 3 | 0 | 1.68 |
| identity.SessionTimeoutIT | 1 | 0 | 8.71 |
| identity.UserAdminIT | 13 | 0 | 5.88 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0.01 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0.01 |
| identity.domain.TotpTest | 3 | 0 | 0.01 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0.42 |
| jobs.infrastructure.JobQueueIT | 10 | 0 | 2.72 |
| platform.api.SecretMaskerTest | 5 | 0 | 0.01 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0.03 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0.00 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0.82 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0.04 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 6.21 |
| project.ProjectHardDeleteIT | 1 | 0 | 1.56 |
| project.ProjectIT | 10 | 0 | 4.86 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0.01 |

## Browser smoke test (real JAR, real PostgreSQL 18.6, Chromium via Playwright)

`source/e2e/project-smoke.cjs` against `target/ai-sep.jar` on an empty database. Output: `e2e/run.log`. Verified: the administrator creates user Vera and two projects (becoming their Owner), adds Vera to "Web shop" as Viewer; Vera's project list shows only "Web shop" with role Viewer; her workspace lists the sections a Viewer may read, fields are read-only and lifecycle buttons are absent; her direct API reads of the project she is not in return 404 (project and members); her PATCH as Viewer returns 403; the Owner archives the project and the administrator restores it. The "AI actions are unavailable" notice shows the reason (no cloud AI opt-in yet).

Fixes made during this increment's verification: test contexts exhausted PostgreSQL connections once the suite grew (smaller per-context pools and a higher `max_connections` for the embedded test server); a test still expecting the pre-M3 fail-closed answer for unknown projects now expects `PROJECT_NOT_FOUND`, and fail-closed behaviour for the not-yet-installed opt-in and budget policies is asserted on a real project instead.

Files: `surefire/`, `jacoco.csv`, `jacoco-html.zip`, `vitest.txt`, `e2e/`.
