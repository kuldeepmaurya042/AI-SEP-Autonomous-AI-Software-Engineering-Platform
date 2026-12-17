# Phase 6 S6 — Execution engines and operations drill

## Podman execution host (FR-EXE-001)

See D-243. SandboxIT (6/6) and ManualRunIT (3/3) passed against rootful Podman 4.9 behind stunnel with mutual TLS, and again against Docker. `setup.sh --engine podman` was run on fresh Ubuntu 26.04 hosts in rootless and rootful mode. Rootless sandbox runs need a cgroup v2 host (OPEN-P6-04).

## Operations drill (`e2e/drill/ops-drill.sh`, output `ops-drill.out`)

Three clean Ubuntu 26.04 hosts: `db1` and `db2` (PostgreSQL 18), `app1` (application server). Run as the procedures in the Installation Guide and the Backup and Recovery Manual describe.

| Step | Requirement | Result |
|---|---|---|
| Install the m18 package with the database on another host, TLS `sslmode=verify-full` with the database CA | Installation Guide 3–4, SEC-60 | Pass |
| Seed over HTTPS with the m18 client (administrator with TOTP, two projects, files) | — | Pass |
| Upgrade to the current package with `install.sh --upgrade` | Installation Guide 8, NFR-MNT-03 | Pass: schema 202611131000 → 202611181000, 0 failed migrations |
| Verify the seeded data after the upgrade | DATA-07 | Pass: original password and TOTP secret sign in, files identical (SHA-256), audit chain intact (16 records), execution host available |
| Point-in-time recovery: marker before T, T, marker after T; base backup plus WAL archive restored on clean `db2` | NFR-REL-03, DATA-08 | Pass: only the "before" marker is present; 1 user, 2 projects, 17 audit records |
| `audit-archive.sh --before <tomorrow>` on the live system | DATA-09, FR-AUD-002 | Pass: 17 records exported, MANIFEST and SHA256SUMS verify, records removed, anchor at seq 17 |
| The remaining audit chain verifies after archiving, through the API | FR-AUD-003 | Pass |

## Defects and corrections

- **D-244 (product defect, fixed).** `backup.sh`, `restore.sh` and `audit-archive.sh` against a database on another host with `sslmode=verify-full` failed: `pg_dump`/`psql` did not get the CA certificate named by `sslrootcert` in the database URL. `deployment/lib.sh` `db_env` now exports `PGSSLROOTCERT` from the URL and refuses to continue if the file is unreadable.
- **D-245 (drill tooling, fixed).** One run failed at the final sign-in: the drill client's sign-in after archiving fell within the same 30-second TOTP step as its previous sign-in, and the server refused the reused step as designed (replay protection, MfaService). Reproduced on purpose by two back-to-back sign-ins (same symptom); the client now records the last step it used and waits for a fresh one. Three back-to-back sign-ins then passed. The drill script also gained a diagnostic dump (page text, screenshot, service journal) on a failed sign-in, and its audit-archive check now looks inside `audit-archives/`.

## Larger restore (`restore-3gb.out`, NFR-REC-02)

The standard install-and-restore drill (`run-drill.sh`) with `DRILL_BULK_MB=3000`: 72 uploaded files of 40 MB over 8 projects (the default project quota is 500 MB, so the drill client now spreads large volumes over projects of at most 400 MB).

| Step | Time |
|---|---|
| Backup while AI-SEP runs (daily timer's unit) | 11 s for 2.9 GB, 84 storage files |
| Restore on a clean host: packages | 45 s |
| `restore.sh --with-config` (database and storage) | data 15 s, script 31 s to ready |
| Restore total, packages to ready | 81 s |
| Verification over HTTPS | original password and TOTP; 72 files identical (SHA-256) in 8 projects; audit chain intact (238 records); execution host available |

At the measured rate of the data step (2.9 GB in 15 s), 50 GB is about 4.5 minutes of copying, well within the 2-hour target; this is still an extrapolation on a fast local disk, not a 50 GB measurement (RSK-27). The drill's negative checks (a damaged backup is refused) copy the whole backup and stopped here when the build workspace ran out of disk; they passed with the default volume in M18 and are unchanged.
