# M5 Execution environment — test evidence

Run: `mvn -B clean verify` on 2026-10-31, JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6, Docker Engine 29.9.2 (API 1.56) reached at `tcp://127.0.0.1:2376` with mutual TLS (certificates from `deployment/execution-host/generate-tls.sh`).

**Backend: 145 tests, 0 failures, 0 errors, 0 skipped.** Frontend (Vitest): 7 files, 28 tests, all passed. JaCoCo line coverage: 91.9% overall, 91.7% on domain/application packages; coverage gate (80%) met.

| Test class | Tests | Failed | Time (s) |
| --- | --- | --- | --- |
| CodeRulesTest | 3 | 0 | 0.24 |
| ModularityTest | 3 | 0 | 7.25 |
| StartupConfigurationIT | 2 | 0 | 1.64 |
| access.AccessDecisionMatrixIT | 3 | 0 | 10.89 |
| access.CapabilityAdminIT | 6 | 0 | 7.32 |
| access.EndpointDeclarationIT | 2 | 0 | 1.45 |
| access.JobAuthorizationIT | 6 | 0 | 6.63 |
| approval.ApprovalIT | 5 | 0 | 3.19 |
| approval.DestructiveAuthorizationIT | 1 | 0 | 2.13 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0.16 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 1.12 |
| execution.ManualRunIT | 2 | 0 | 5.00 |
| execution.SandboxIT | 5 | 0 | 16.03 |
| execution.infrastructure.SafeTarExtractorTest | 2 | 0 | 0.05 |
| governance.OptInIT | 2 | 0 | 2.56 |
| identity.AuthenticationIT | 16 | 0 | 8.06 |
| identity.BootstrapIT | 1 | 0 | 16.68 |
| identity.LastAdminIT | 1 | 0 | 2.60 |
| identity.PasswordResetIT | 3 | 0 | 2.04 |
| identity.SessionTimeoutIT | 1 | 0 | 8.99 |
| identity.UserAdminIT | 13 | 0 | 7.71 |
| identity.domain.PasswordPolicyTest | 4 | 0 | 0.02 |
| identity.domain.SessionStateRulesTest | 2 | 0 | 0.01 |
| identity.domain.TotpTest | 3 | 0 | 0.02 |
| identity.infrastructure.RateLimiterTest | 2 | 0 | 0.42 |
| jobs.infrastructure.JobQueueIT | 10 | 0 | 2.98 |
| platform.api.SecretMaskerTest | 5 | 0 | 0.01 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0.04 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0.01 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0.98 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0.08 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 6.34 |
| project.ProjectHardDeleteIT | 1 | 0 | 1.62 |
| project.ProjectIT | 10 | 0 | 7.16 |
| project.domain.ProjectStateRulesTest | 3 | 0 | 0.01 |

## Sandbox images

Built locally without any container registry (Docker Hub is unreachable from the build workspace): `deployment/images/build-base.sh` creates `aisep/base:noble` from Ubuntu 24.04 with debootstrap (user `runner`, UID 10001); `build-images.sh` builds `aisep/java:1` (OpenJDK 25, Maven 3.8.7), `aisep/node:1` (Node.js 18 from Ubuntu; Phase 6 moved it to Node.js 22 LTS with pnpm, D-225), `aisep/python:1` (Python 3.12) and `aisep/egress-proxy:1` (Squid 6.14, deny-all except the allowlist). Image IDs: `images.txt`.

## What the in-container probes showed (`SandboxIT`)

UID 10001; effective and bounding capability sets empty; NoNewPrivs 1; seccomp mode 2 (filter); root filesystem read-only; source read-only for read-only runs and writable for Developer runs; no Docker socket; cloud metadata address and the internet unreachable; PID limit 64 and memory limit 256 MiB visible in the cgroup; reports copied out. Outcomes: exit 3 reported as EXITED(3) with later commands skipped; `sleep 60` with a 2 s limit → TIMED_OUT; a 512 MiB allocation under 64 MiB → LIMIT_EXCEEDED; cancellation → CANCELLED. Egress: through the proxy an allowlisted host answered 200 and a non-allowlisted host 403; a direct connection bypassing the proxy failed. Expired sandboxes and networks were reaped while a fresh one stayed. A client without a certificate could not reach the engine. No `aisep-run-*` containers remained after runs.

`ManualRunIT`: a build started through the API ran as a job in a sandbox, finished EXITED(0), stored its log and a report as evidence whose SHA-256 values match the stored files; Viewers read runs and logs, non-members get 404, Viewers and members without the capability cannot start runs; a repeated request with the same Idempotency-Key returns the same job; revoking the Tester capability during a 120 s test run stopped it with CANCELLED_PERMISSION.

## Browser smoke test

`source/e2e/execution-smoke.cjs` against `target/ai-sep.jar` connected to the engine over mutual TLS: the Execution page reports the host reachable; the base and proxy images register by digest; an unknown image is refused; an invalid allowlist entry is refused and a valid list saved. Output: `e2e/run.log`. Manual builds are not run from the browser here because projects reach the states that allow builds only once requirements baselines exist (M9); `ManualRunIT` covers the full API path.

Defects found and fixed during verification: Docker rejected an explicit list of every capability on this kernel (now `CapDrop: ALL`); the admin page showed an older image error instead of the allowlist error (errors are now shown per section); test contexts exhausted database connections (test context cache capped at 8).

Files: `surefire/`, `jacoco.csv`, `jacoco-html.zip`, `vitest.txt`, `images.txt`, `e2e/`.
