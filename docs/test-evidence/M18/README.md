# M18 Packaging and operations — test evidence

**Run:** `mvn -o clean verify` on 2026-11-13, BUILD SUCCESS. Environment: JDK 25.0.4, Spring Boot 4.1.2, embedded PostgreSQL 18.6, Docker Engine over mutual TLS. Then `deployment/package.sh` built `AI-SEP-0.1.0-SNAPSHOT.tar.gz` (142 MB; checksum in `package.sha256`). The restore drill ran with that package.

## Results

**Backend:** 330 tests ran; 0 failed or errored; 3 were skipped. The skipped ones are the live Anthropic, GitHub and GitLab tests, recorded as NOT_LIVE_VERIFIED. Reports are in `surefire/`.

**Frontend:** 81 Vitest tests in 22 files passed (`vitest.txt`).

**Coverage:** 90.1% of lines overall and 89.2% in domain and application packages; the 80% gate passed (`jacoco.csv`).

**New tests:**
- **`licensing.LicenceReportTest`** (2 tests, NFR-LIC-01). It lists every runtime JAR in the delivered application and every npm production package, with the licence declared by each, in `THIRD-PARTY-LICENSES.md` and `.csv` (392 components). No component lacks a licence, and none is under GPL or AGPL only.
  - Two components are dual-licensed with LGPL as one option: logback, under EPL-2.0 OR LGPL-2.1, is used under EPL-2.0. A GPL licence with the Classpath Exception would also be accepted.
  - The test fails the build if a component without a licence, or under GPL or AGPL only, is added.
- **`dashboard.AuditAdminIT`** (FR-AUD-003/004):
  - A non-administrator gets 403 on search, export and verify.
  - Search filters by actor, project, event type and period, newest first, with the page size clamped to 200. A malformed date or event type gives 400.
  - The CSV export carries the header row, the filtered records, a download file name and quoted cells. A project named `=HYPERLINK(...)` does not come out as a formula cell.
  - Chain verification reports the chain intact.
  - Export and verification are themselves audited.
- **`frontend: features/admin/audit.test.tsx`** (2 tests): the Audit screen searches with filters and pages, links the export with the same filter and shows an intact chain; axe-core reports no WCAG 2.1 A/AA violations. A broken chain is reported with the first broken record.

## Clean-host install and restore drill (NFR-PRT-01, NFR-REC-01, NFR-REC-02)

`e2e/drill/run-drill.sh` drove three clean Ubuntu 26.04 LTS hosts (systemd in containers, built from the official Ubuntu archive) through the documented steps only. The full transcript, with every command, its output and times, is in `restore-drill-transcript.log`. The seeded credentials (`state.json`) were deleted and are not part of the evidence; the transcript contains no secret values.

| Step (document section) | Result | Time |
| --- | --- | --- |
| Execution host `exec1`: `execution-host/setup.sh` with the sandbox image archive (Installation Guide 5) | Docker on TLS port 2376, nftables table admits only `app1`, client bundle written | 16 s |
| `app1`: packages from the Ubuntu archive (OpenJDK 25, PostgreSQL 18) (§3) | installed | 43 s |
| `app1`: checksum, unpack, `install.sh` (§3) | user, directories, secrets, units, daily backup timer enabled | 2 s |
| `app1`: `create-roles.sh`, TLS, configuration, `start.sh` (§4, 6, 7) | ready over HTTPS | 12 s |
| Seeding over HTTPS through the real UI and API | administrator with TOTP; image registered; 2 projects, 10 files, about 400 MB; 40 audit records | 30 s |
| Backup while running: `systemctl start ai-sep-backup.service` (Backup Manual 2) | 401 MB, MANIFEST and SHA256SUMS, mode 0700 | 2 s |
| `app1` discarded; backup copied to the clean host `app2` | — | — |
| `app2`: packages, `install.sh`, `create-roles.sh`, `restore.sh --with-config --yes` (Backup Manual 4.2) | checksums verified, database restored in one transaction, storage restored, service ready | 43 s + 2 s + 15 s |
| Execution host moved: `setup.sh --app-server 172.30.0.11` re-run | certificates kept, firewall now admits `app2` | — |
| **Restore total**, from packages to ready | | **62 s** |
| Verification over HTTPS | see below | 7 s |

Verified on `app2`:
- Sign-in with the original password and TOTP secret.
- Both projects present, and all 10 downloaded files byte-identical to the originals by SHA-256.
- The image registration is present.
- The audit count matches, and the hash chain is intact (40 records).
- The execution host is available from `app2`.

Negative checks:
- Running `install.sh` again on an installed host is refused.
- A backup with a changed byte is refused by `restore.sh`, and the running service is untouched.
- `app1` is refused by the execution host's firewall after the move.

## Limitations (recorded, not hidden)

- **Hosts were containers, not VMs (RSK-26).** The execution host had no cgroup controllers inside the drill container. A sandbox run with resource limits was therefore not done there. Sandbox runs over mutual TLS were verified in M5 onwards against the build host's Docker.
- **Small dataset (RSK-27).** The 50 GB / 2 h target of NFR-REC-02 is extrapolated, not measured. The drill restored 401 MB in 15 s with `restore.sh` and in 62 s overall; pg_restore and rsync scale linearly with size.
- **Not exercised:**
  - the WAL archiving / point-in-time procedure (RPO ≤ 15 min);
  - Ubuntu 24.04 with Temurin and PGDG packages;
  - PostgreSQL on a separate server;
  - the `--upgrade` path, since no earlier package exists.

  Phase 6 covers these.
- **Own licence text is a draft (OPEN-M18-01).** `AI-SEP-LICENSE.txt` is a template for the owner's legal review.
