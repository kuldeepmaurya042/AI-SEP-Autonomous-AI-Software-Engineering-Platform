# AI-SEP Phase 6 — Test Summary Report (AISEP-TSR-006 v1.0)

Date: 2026-11-20. Plan: `docs/test-plan/PHASE6_TEST_PLAN.md` (AISEP-TP-006). Software: AI-SEP 0.1.0-SNAPSHOT, commit tagged `phase6`. Every result below comes from tests that were run; nothing is reported as passed that was not executed.

## 1. Summary

Phase 6 verified the complete system, as packaged and installed on clean Ubuntu 26.04 hosts, against the SRS. 13 implementation gaps were closed, 17 defects were found and fixed, and all NFR measurements were taken on the installed package. The exit criteria of the plan are met, with the exceptions listed in section 7, which need external access or a sponsor decision.

| Exit criterion (plan §1) | Status |
| --- | --- |
| 1. Every RTM row Verified, or Blocked with an external cause, or Open with an approved open issue | 353 of 361 Verified; 3 partly verified and 4 Blocked, each with its external cause; 1 Open (OPEN-P6-01, sponsor) |
| 2. Every gap implemented and tested, no simplification | G1–G13 done (D-204..D-219) |
| 3. NFR measurements on the installed package, numbers recorded | Done (S4, S5, S6) |
| 4. User Manual, Administrator Manual with configuration reference, OpenAPI | Done (S7); OpenAPI generated from code and checked against the code in every build |
| 5. Test summary report with defect list and residual risks | This document |

## 2. Final regression (2026-11-20)

`mvn clean verify` on the final code: **BUILD SUCCESS** in 16 min.

| Suite | Result |
| --- | --- |
| Backend (JUnit: unit, integration on embedded PostgreSQL 18.6, Docker over mutual TLS, architecture and source rules) | 375 run, 0 failures, 0 errors, 3 skipped (the live Anthropic, GitHub and GitLab tests, which need credentials, ASM-02) |
| Frontend (Vitest + axe) | 24 files, 94 tests passed |
| Line coverage (JaCoCo, gate 80%) | 90.4% |
| Licence check (release profile) | Passed |
| Supplementary dependency scan (SBOM, 200 Maven components, against 36,697 GitHub-reviewed advisories; npm audit of production dependencies) | No matches (`advisory-scan-maven.md`) |
| Install-and-restore drill of the final package (`run-drill.sh`) | See `s8/` |

## 3. Results by stage

| Stage | What was tested | Result | Evidence |
| --- | --- | --- | --- |
| S1 | Gaps G1–G13: runtime settings, test connection, CORS, rate limits on uploads and jobs, key rotation, licence owner, execution-host monitoring, database outage 503, full storage, metrics, hard-delete file purge, provider credential alerts, audit retention and archiving | Implemented with tests | D-204..D-219 |
| S2 | Requirement checks of every RTM row: schema rules, input validation, unavailable-action reasons, secrets never leak, TLS, optimistic locking, write-once evidence, audit categories, extensibility, supply chain | 344 rows verified at the end of S2; 3 defects fixed | D-220..D-236, `supply-chain.md` |
| S3 | System journeys of administrator, owner, tester and viewer over HTTPS on the installed package; axe-core WCAG 2.1 A/AA with colour contrast on every main screen | 75 screens, 0 violations after 2 fixes | `s3/`, D-237 |
| S4 | Performance and capacity (k6, CDP throttling, 1-hour capacity run) | All targets met after 2 fixes | `s4/`, D-238, D-239, D-241 |
| S5 | Reliability: `kill -9` with 10 jobs running; provider returning 529 for 10 minutes | 10/10 jobs resumed within 96 s; sessions paused and completed after resume; 2 fixes | `s5/`, D-240, D-242 |
| S6 | Podman execution host; operations drill (database on another host with verify-full, upgrade from m18, PITR on a clean server, audit archive); 2.9 GB restore | Pass after 1 product fix | `s6/`, D-243..D-245 |
| S7 | Manuals and OpenAPI; usability walk-through while writing the User Manual | Done; 1 usability defect fixed | `docs/manuals/`, D-246, D-247 |

### 3.1 NFR measurements

| Requirement | Target | Measured |
| --- | --- | --- |
| NFR-PERF-01 API latency, 100 users | p95 ≤ 300 ms, p99 ≤ 1 s | reads p95 66 ms / p99 135 ms; writes p95 69 ms / p99 111 ms |
| NFR-PERF-02 page load at 20 Mbps | ≤ 2.5 s first, ≤ 1 s navigation | 596–692 ms first contentful paint; 168–200 ms navigation |
| NFR-PERF-03 live event delay | p95 ≤ 2 s | p95 107 ms |
| NFR-PERF-04 job claim after a slot frees | p95 ≤ 5 s | p95 114 ms |
| NFR-PERF-05 50 MB upload accepted | ≤ 10 s | 648–783 ms |
| NFR-CAP-01 one hour at capacity | no errors attributable to AI-SEP | 1,160 jobs, 0 failed; 1.57 M requests, all checks passed |
| NFR-REL-01 restart recovery | every job resumes or ends cleanly within 2 min | 10/10 within 96 s |
| NFR-REL-02 provider outage 10 min | no job lost; retry, then pause with a visible cause | 5/5 paused with cause, all completed after resume |
| NFR-REC-01 recovery point | 24 h default, 15 min with WAL | daily timer verified; PITR recovered exactly to the target |
| NFR-REC-02 restore 50 GB ≤ 2 h | — | 2.9 GB in 81 s (data 15 s); 50 GB extrapolated, not measured (RSK-27) |
| NFR-USE-01 accessibility | WCAG 2.1 AA | 75 screens, 0 violations |

## 4. Defects found and fixed in Phase 6

| # | Decision | Found by | Defect | Severity |
| --- | --- | --- | --- | --- |
| 1 | D-205 | S1 | Documented upload limit keys were not the keys the code read | Major |
| 2 | D-218 | S1 | Deployment scripts ignored a custom storage root | Major |
| 3 | D-221 | S2 | 180 request fields without size limits in 20 controllers | Major (security) |
| 4 | D-224 | S2 | Two file endpoints rendered content inline | Minor (security) |
| 5 | D-230 | S2 | Retrying a failed sandbox job did not run it again | Major |
| 6 | D-233 | S2 | Release package downloads were not audited | Major |
| 7 | D-236 | S2 | Three vulnerable dependencies (Guava High; OpenTelemetry, OGNL Moderate) | Major (security) |
| 8 | D-237 | S3 | aria-label on generic elements (12 places); disabled helper text below contrast | Minor |
| 9 | D-238 | S4 | API p95 506 ms under 100 users (access checks repeated) | Major |
| 10 | D-239 | S4 | Deadlocks under load caused 500s, a failed job and lost notifications | Major |
| 11 | D-241 | S4 | Execution host refusals unexplained | Minor |
| 12 | D-240 | S4/S5 | A provider outage failed agent sessions instead of pausing them | Major |
| 13 | D-242 | S5 | Restarted sandbox runs refused because of the earlier attempt's leftovers | Major |
| 14 | D-243 | S6 | Podman: exec without attached streams refused; OOM kill reported wrongly | Major |
| 15 | D-244 | S6 | Backup, restore and audit archive failed with a remote database over verify-full | Major |
| 16 | D-246 | S7 | OpenAPI document from code was missing (SRS 7.4) | Major |
| 17 | D-247 | S7 | Resume and Retry of jobs only reachable through the API | Major (usability) |

Test tooling defects (not product): drill TOTP step reuse (D-245); drill client project quota with large volumes (S6). No known product defect is open.

## 5. Traceability

RTM (`docs/traceability/RTM.csv`), 361 rows: **353 Verified**, 3 partly verified, 4 Blocked, 1 Open.

| Row | Status | Cause |
| --- | --- | --- |
| SEC-50, SEC-52 | Partly verified | Dependency-Check and Trivy need databases the build workspace cannot reach; supplementary scan clean (OPEN-P6-03) |
| FR-EXE-001 | Partly verified | Docker and rootful Podman verified; rootless Podman sandboxes need a cgroup v2 host (OPEN-P6-04) |
| FR-AI-020, FR-SCM-016 | Blocked | Live Anthropic, GitHub and GitLab tests need credentials (ASM-02); simulator and contract tests pass |
| FR-TST-008, NFR-CMP-01 | Blocked for Firefox and WebKit | Browser downloads refused by the proxy; Chromium verified |
| NFR-SCL-01 | Open | One execution host per installation in v1; sponsor to confirm (OPEN-P6-01) |

## 6. Environment and limits of the evidence

- Drill hosts are systemd containers on the build host, not VMs (RSK-26). They run on a cgroup v1 kernel, so the drill's own execution host cannot enforce CPU limits; sandbox limits were verified on the build host's engine (D-241).
- The AI provider was a WireMock simulator of the Anthropic Messages API (no key, ASM-02).
- Load generator and application shared 2 CPUs; the measured latencies are therefore conservative.
- Disk space limited the restore to 2.9 GB.

## 7. Open items and residual risks

| Item | Needs |
| --- | --- |
| OPEN-P6-01 NFR-SCL-01 reading | Sponsor decision |
| OPEN-P6-02 Gradle install not exercised | Access to services.gradle.org |
| OPEN-P6-03 Dependency-Check and Trivy | NVD API key or mirror, offline Trivy database |
| OPEN-P6-04 rootless Podman sandboxes | A cgroup v2 host |
| OPEN-P6-05 ADR-17 generated client | Sponsor decision (keep hand-written modules with contract test, or migrate) |
| OPEN-M18-01 AI-SEP licence text | Owner's legal review |
| RSK-26 container drill hosts | A VM or physical drill before production |
| RSK-27 50 GB restore not measured | A host with enough disk |
| Audit chain global lock (D-239) | Redesign considered for Phase 7 |

## 8. Recommendation

AI-SEP 0.1.0 is ready for Phase 7 (security and release review), subject to approval. Phase 7 should start with the items that need external access (OPEN-P6-02..04) if that access can be given, and with the sponsor decisions OPEN-P6-01 and OPEN-P6-05.
