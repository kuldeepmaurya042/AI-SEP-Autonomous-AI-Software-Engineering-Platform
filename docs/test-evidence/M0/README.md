# M0 Foundation — test evidence

Run: `./mvnw clean verify` equivalent (`mvn -B clean verify`) on 2026-10-31, JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6.

**Backend: 51 tests, 0 failures, 0 errors, 0 skipped.** Frontend (Vitest): 2 files, 4 tests, all passed. JaCoCo line coverage: 89.8% overall; coverage gate (80% on domain/application packages) met.

| Test class | Tests | Failed | Time (s) |
| --- | --- | --- | --- |
| CodeRulesTest | 3 | 0 | 0.06 |
| ModularityTest | 3 | 0 | 5.13 |
| StartupConfigurationIT | 2 | 0 | 1.93 |
| audit.infrastructure.AuditLogIT | 3 | 0 | 0.25 |
| audit.infrastructure.AuditTamperIT | 1 | 0 | 1.20 |
| jobs.infrastructure.JobQueueIT | 10 | 0 | 12.09 |
| platform.api.SecretMaskerTest | 5 | 0 | 0.02 |
| platform.infrastructure.crypto.AesGcmCredentialCipherTest | 7 | 0 | 0.04 |
| platform.infrastructure.logging.MaskingJsonLogFormatterTest | 1 | 0 | 0.00 |
| platform.infrastructure.settings.SettingsServiceIT | 1 | 0 | 0.85 |
| platform.infrastructure.storage.FileSystemArtifactStoreTest | 7 | 0 | 0.06 |
| platform.infrastructure.web.WebFoundationIT | 8 | 0 | 6.75 |

Files: `surefire/` (JUnit XML per class), `jacoco.csv`, `jacoco-html.zip`, `modules/` (Spring Modulith module diagrams).
