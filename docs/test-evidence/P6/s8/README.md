# Phase 6 S8 — Final regression of the Phase 6 code

- `full-build-summary.txt`: `mvn clean verify` on the final code, BUILD SUCCESS: backend 375 tests, 0 failures, 0 errors, 3 skipped (live tests needing credentials); frontend 24 files, 94 tests; JaCoCo gate met, 90.4% line coverage.
- Release package built with the release profile (licence check passed, SBOM embedded); it now ships `docs/administrator-manual.md`, `user-manual.md`, `api-reference.md`, `installation-guide.md`, `backup-and-recovery.md` and `openapi.json`.
- `../advisory-scan-maven.md`: SBOM of the final JAR (200 Maven components) against 36,697 GitHub-reviewed advisories, and npm audit of production dependencies: no matches.
- `drill-final-package.out`: install-and-restore drill of the final package on clean hosts: DRILL PASSED (restore 54 s from packages to ready; files identical; audit chain intact).
- API Reference example (section 2) run against the restored drill host: sign-in returned `MFA_PENDING`, TOTP verification `FULL`, the project list answered, and `GET /api/v1/admin/openapi.json` returned 200 with 210 paths.
