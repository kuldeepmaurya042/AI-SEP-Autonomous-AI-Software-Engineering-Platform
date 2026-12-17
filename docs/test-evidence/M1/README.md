# M1 Authentication — test evidence

Run: `mvn -B clean verify` on 2026-10-31, JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6.

**Backend: 81 tests, 0 failures, 0 errors, 0 skipped.** Frontend (Vitest): 3 files, 11 tests, all passed. JaCoCo line coverage: 92.3% overall, 94.4% on domain/application packages; coverage gate (80% on domain/application) met.

| Test class | Tests | Failed | Time (s) |
| --- | --- | --- | --- |
| CodeRulesTest | 3 | 0 | 0.15 |
| ModularityTest | 3 | 0 | 7.08 |
| StartupConfigurationIT | 2 | 0 | 1.71 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0.21 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 0.79 |
| identity.AuthenticationIT | 16 | 0 | 7.02 |
| identity.BootstrapIT | 1 | 0 | 13.02 |
| identity.PasswordResetIT | 3 | 0 | 1.91 |
| identity.SessionTimeoutIT | 1 | 0 | 9.04 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0.03 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0.00 |
| identity.domain.TotpTest | 3 | 0 | 0.02 |
| jobs.infrastructure.JobQueueIT | 10 | 0 | 3.31 |
| platform.api.SecretMaskerTest | 5 | 0 | 0.02 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0.03 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0.02 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 1.10 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0.08 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 6.17 |

## Browser smoke test (real JAR, real PostgreSQL 18.6, Chromium via Playwright)

`source/e2e/auth-smoke.cjs` was run against `target/ai-sep.jar` started with an external `application.yml`, the three required environment variables (random values, not recorded) and an empty database. Output: `e2e/run.log`. Flow verified: redirect to first-run setup; first admin created with the console/file token; a wrong password shows the generic error; sign-in forces MFA enrolment (QR + manual key); TOTP code accepted; 10 recovery codes shown once; home page; sign-out (`/auth/me` then returns 401); sign-in again requires MFA; a recovery code is accepted. Cookies observed: `AISEP_SESSION` HttpOnly SameSite=Lax, `AISEP_ADMIN` HttpOnly SameSite=Strict, `XSRF-TOKEN` readable by script (by design, for the CSRF header). Secure flag was off for this plain-HTTP local run (`aisep.security.secure-cookies=false`); it is on by default.

Screenshots of the enrolment and recovery-code screens are deliberately not kept, because they show a TOTP secret and recovery codes.

Defect found and fixed by this run: Spring Boot's default in-memory user (`UserDetailsServiceAutoConfiguration`) was being created with a generated password. It is now excluded; `AuthenticationIT.thereIsNoDefaultInMemoryUserAndNoHttpBasicSignIn` guards it, and the log of the final run has no generated-password line.

Files: `surefire/` (JUnit XML per class), `jacoco.csv`, `jacoco-html.zip`, `vitest.txt`, `e2e/`.
