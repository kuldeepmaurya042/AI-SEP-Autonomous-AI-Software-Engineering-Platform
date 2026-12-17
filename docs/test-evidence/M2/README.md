# M2 User administration, capabilities and access decision — test evidence

Run: `mvn -B clean verify` on 2026-10-31, JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6.

**Backend: 114 tests, 0 failures, 0 errors, 0 skipped.** Frontend (Vitest): 4 files, 16 tests, all passed. JaCoCo line coverage: 92.6% overall, 93.9% on domain/application packages; gate (80%) met.

| Test class | Tests | Failed | Time (s) |
| --- | --- | --- | --- |
| CodeRulesTest | 3 | 0 | 0.09 |
| ModularityTest | 3 | 0 | 7.56 |
| StartupConfigurationIT | 2 | 0 | 1.93 |
| access.AccessDecisionMatrixIT | 3 | 0 | 11.81 |
| access.CapabilityAdminIT | 6 | 0 | 6.57 |
| access.EndpointDeclarationIT | 2 | 0 | 1.15 |
| access.JobAuthorizationIT | 6 | 0 | 5.45 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0.28 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 1.20 |
| identity.AuthenticationIT | 16 | 0 | 5.45 |
| identity.BootstrapIT | 1 | 0 | 13.66 |
| identity.LastAdminIT | 1 | 0 | 1.89 |
| identity.PasswordResetIT | 3 | 0 | 1.81 |
| identity.SessionTimeoutIT | 1 | 0 | 8.90 |
| identity.UserAdminIT | 13 | 0 | 5.37 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0.01 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0.00 |
| identity.domain.TotpTest | 3 | 0 | 0.01 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0.42 |
| jobs.infrastructure.JobQueueIT | 10 | 0 | 3.29 |
| platform.api.SecretMaskerTest | 5 | 0 | 0.01 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0.04 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0.01 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 1.02 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0.06 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 6.22 |

## Key evidence

- **SEC-03 matrix (`AccessDecisionMatrixIT`)**: every operation in the catalogue × all 32 capability combinations × both roles × four project relations (owner, contributor, viewer, non-member) = 256 combinations per operation, each compared with the expected result derived independently from SRS 4.1–4.4. **Mutation check:** with the capability check disabled in `AccessDecisionService`, the matrix test failed (e.g. `CODE_WRITE role=ADMIN caps=[] rel=OWNER expected=false`); the code was restored before the recorded run.
- **SEC-01 (`EndpointDeclarationIT`)**: every application endpoint carries `@RequiresAccess`, every project operation names a server-side project source, and an undeclared endpoint is refused with 403 at run time.
- **BR-05 (`JobAuthorizationIT`)**: revoking a capability, deactivating the user or losing project membership stops a running job with `CANCELLED_PERMISSION` (revocation took effect in well under 5 s); a job whose requester lacks the capability never starts; a handler that ignores the check still cannot have its result accepted.
- **FR-USR-011 (`LastAdminIT`)**: the last usable administrator cannot be deactivated, locked or demoted; 10 rounds of two administrators deactivating each other concurrently always left exactly one.
- **SEC-04**: undeclared request fields (`status`, `passwordHash`, `mfaEnabled`, `id`, `role` on login) are rejected with 400.

## Browser smoke test (real JAR, real PostgreSQL, Chromium)

`source/e2e/admin-smoke.cjs` on an empty database (`e2e/run.log`): first admin with MFA → Users page → new user with the Tester capability and a 20-character temporary password → the user signs in, is forced to change the password, sees the Tester capability, has no admin menu and gets 403 from `/api/v1/admin/users` → the admin revokes Tester with a reason → the user's page no longer shows it → the admin deactivates the user → the user's `/auth/me` returns 401 and the page returns to sign-in → the admin's attempt to deactivate themselves is refused as the last administrator. The screenshot showing the temporary password is deliberately not kept.

Files: `surefire/`, `jacoco.csv`, `jacoco-html.zip`, `vitest.txt`, `e2e/`.
