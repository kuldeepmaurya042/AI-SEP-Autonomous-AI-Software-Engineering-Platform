# AI-SEP Phase 6 — Integration and system test plan (AISEP-TP-006 v1.0)

Date: 2026-11-13. Basis: SRS v1.0, SDD v1.0 §18 (test architecture) and §17, plan v1.0, RTM after M18.

## 1. Objective and exit criteria

Phase 6 verifies the complete system, as packaged and installed, against every requirement of the SRS.

Exit criteria:
1. Every RTM row is **Verified** with named evidence, or it is explicitly marked **Blocked** with the external cause, or it is **Open** with an approved open issue. No row stays "not yet implemented".
2. Every implementation gap the audit finds (class C below) is implemented and tested. Simplification is not allowed.
3. The NFR measurements (performance, capacity, reliability, recoverability) were taken on the installed package, and the measured numbers are recorded.
4. The User Manual, Administrator Manual (with the configuration reference) and OpenAPI documentation describe the software as built.
5. A test summary report is written, with a defect list and a residual risk list. Phase 7 (security and release review) starts only after approval.

## 2. Requirement audit (start of Phase 6)

After M18, 273 of 361 RTM rows were Verified. Each of the other 88 rows was checked against the code and tests and given a class:

- **A** — implemented in a later increment; the RTM status is stale. Confirm the existing test evidence and update the row.
- **B** — needs a Phase 6 system-level test: cross-cutting checks, measurements, scans, drills.
- **C** — real implementation gap; implement and test. Gaps G1–G13 are listed in §3.
- **D** — blocked by an external dependency: credentials, or downloads this build environment cannot reach.

Counts: A 26, B 43, C 15, D 4.

| Requirement | Class | Note | Requirement text |
| --- | --- | --- | --- |
| FR-USR-010 | A |  | Admin views a user's activity: logins, projects, jobs, approvals, AI usage. |
| FR-PRJ-012 | A |  | The project workspace has the 13 sections of spec §17.3, each shown only if the user may see it. |
| FR-DOC-012 | A |  | Extracted content is stored and passed to agents as untrusted data, wrapped in delimiters that identify it as data (SEC-40). |
| FR-AIG-005 | A |  | An admin can revoke an opt-in at any time; it takes effect at the next job step. |
| FR-AI-017 | A |  | Model output that claims a build, test or scan result is never stored as a result; results come only from execution evidence (BR-30). |
| FR-AI-018 | A |  | The provider interface supports a future Managed Agents provider (sessions, events, environments) without business-module changes. |
| FR-AI-020 | D | Anthropic API key | A live smoke test runs only when an API key is configured; reports state NOT_LIVE_VERIFIED otherwise. |
| FR-ORC-007 | A |  | All long work runs as persisted jobs in a PostgreSQL-backed queue; HTTP threads never wait for AI or execution. |
| FR-ORC-008 | A |  | Job submission is idempotent through a client-supplied idempotency key. |
| FR-ORC-009 | A |  | Jobs are claimed with row locks (SKIP LOCKED) and leases; a job whose worker dies is reclaimed after lease expiry. |
| FR-ORC-010 | A |  | On restart, interrupted jobs resume from the last completed step; non-idempotent steps (push, PR creation) are reconciled against the remote |
| FR-ORC-011 | B |  | Concurrency limits are enforced: 10 agent sessions, 4 builds, configurable test and scan limits; excess jobs queue. |
| FR-ORC-012 | A |  | Every job step re-runs the section 4.4 check (BR-04). |
| FR-AGT-002 | A |  | Architect produces the 14 design artifacts of spec §13, diagrams in PlantUML or Mermaid source plus rendered PNG/SVG. |
| FR-AGT-009 | A |  | Security Tester produces a threat model (STRIDE) and runs scans only against sandbox targets in scope. |
| FR-AGT-010 | A |  | Documentation agent generates documents only from stored artifacts and evidence; missing inputs produce an explicit "Evidence not available" |
| FR-AGT-011 | A |  | Every agent output stores links to the inputs it used (requirement versions, evidence IDs, commits). |
| FR-SCM-016 | D | GitHub/GitLab test credentials | Live GitHub/GitLab verification runs only when test credentials are configured; otherwise state NOT_LIVE_VERIFIED. |
| FR-EXE-001 | B | Podman | All untrusted execution goes through an ExecutionEnvironment interface; v1 implements Docker and Podman on a remote execution host. |
| FR-EXE-010 | B |  | v1 images: Java 25 with Maven and Gradle; Node LTS with npm and pnpm; Python 3 with pip; Playwright; k6; ZAP; Trivy; Dependency-Check; Tesse |
| FR-TST-008 | D | Firefox/WebKit download blocked | Compatibility testing runs Playwright on Chromium, Firefox and WebKit. |
| FR-DEF-003 | A |  | Defects link to test cases, executions, requirements, commits, security findings and releases. |
| FR-AUD-001 | B |  | Audited events: authentication, user admin, capability changes, membership and ownership, opt-in, approvals and overrides, destructive autho |
| FR-AUD-005 | B |  | Audit records and logs never contain passwords, tokens, API keys, MFA secrets or file contents. |
| FR-CFG-002 | C | G1 | Runtime settings (limits, checkpoints, budgets, password/MFA policy, registry allowlist, integrations, disclosure text) are admin-editable i |
| FR-CFG-003 | C | G2 | Integrations (SMTP, ClamAV, SonarQube, GitHub App, GitLab instances, execution host) have a *Test connection* action. |
| FR-CFG-005 | C | G6 | Legal owner name for licence notices is a configurable value (D-39). |
| BR-01 | B |  | Only an ADMIN creates user accounts. There is no self-registration. |
| BR-02 | B |  | Agent capabilities are granted only by an ADMIN, per user, in any combination. Nothing else — project role, ownership, orchestration, admin  |
| BR-03 | B |  | The Orchestrator and Requirements Analyst are available to every active user and never extend the user's effective capability set. |
| BR-21 | B |  | Production deployment of generated applications is not available in v1. |
| BR-32 | B |  | Integrations without live verification are reported NOT_LIVE_VERIFIED, never as working. |
| BR-33 | A |  | Documents never contain invented implementation details, results or findings; gaps are marked. |
| BR-50 | A |  | No project content reaches an AI provider unless the matching opt-in scope is approved. |
| BR-51 | A |  | Hard limits: monthly budgets per user and per project stop AI work at 100%. |
| NFR-PERF-01 | B | k6 | Performance: Interactive API latency — p95 ≤ 300 ms, p99 ≤ 1 s for non-AI read/write endpoints at 100 concurrent users (k6 test) |
| NFR-PERF-02 | B | browser timing | Performance: Page load — First contentful load of the dashboard ≤ 2.5 s on a 20 Mbps connection; subsequent navigation ≤ 1 s |
| NFR-PERF-03 | B | k6/SSE | Performance: Event latency — SSE progress event delivered ≤ 2 s after the server event, p95 |
| NFR-PERF-04 | B | dispatch timing | Performance: Job dispatch — Queued job claimed ≤ 5 s after a concurrency slot frees, p95 |
| NFR-PERF-05 | B | k6 upload | Performance: Upload acceptance — 50 MB upload accepted and queued for parsing ≤ 10 s on LAN |
| NFR-CAP-01 | B | 1 h soak | Capacity: Baseline load — 100 users, 50 active projects, 10 concurrent agent sessions, 4 concurrent builds sustained for 1 h with no errors  |
| NFR-CAP-02 | C | G1 | Capacity: Configurable limits — Sessions, builds, tests, scans, upload size, session duration, token budgets all changeable without code cha |
| NFR-REL-01 | B | fault injection | Reliability: Restart recovery — After kill -9 of the JAR during 10 running jobs, all jobs resume or fail cleanly within 2 min of restart; no |
| NFR-REL-02 | B | fault injection | Reliability: Provider outage — With the AI provider returning 5xx for 10 min, no job is lost; jobs retry with backoff and then pause with a  |
| NFR-REL-04 | B |  | Reliability: Data integrity — No lost updates under concurrent edits; conflicting writes return HTTP 409 (optimistic locking) |
| NFR-REL-05 | C | G7 | Reliability: Availability — Health endpoint reports DB, storage and execution-host status; liveness and readiness probes provided |
| NFR-MNT-02 | B |  | Maintainability: Coverage — ≥ 80% line coverage on domain and service layers; 100% of authorization rules covered by positive and negative t |
| NFR-MNT-04 | B |  | Maintainability: Extensibility — Adding an agent type, tool, language image or Git provider requires no change to unrelated modules (shown b |
| NFR-OBS-02 | C | G10 | Observability: Metrics — Micrometer metrics exposed for HTTP, jobs, queue depth, AI calls/tokens/cost, sandbox runs, failures |
| NFR-OBS-03 | B |  | Observability: Tracing — Correlation ID propagated from HTTP request to jobs, AI calls and sandbox runs |
| NFR-SCL-01 | B |  | Scalability: Worker scaling — Worker concurrency and execution hosts are scaled by configuration, with no microservice split (D-49) |
| NFR-USE-01 | B |  | Usability: Accessibility — WCAG 2.1 AA: zero critical/serious axe-core violations on all main screens |
| NFR-USE-02 | B |  | Usability: Clarity — Every disabled action shows why (missing capability, role, opt-in, state, budget) |
| NFR-CMP-01 | D | Firefox/WebKit download blocked | Compatibility: Browsers — E2E suite passes on latest Chromium, Firefox, WebKit (Playwright) |
| SEC-11 | C | G3 | Web: CORS: same-origin only by default; allowed origins configurable. |
| SEC-13 | B |  | Web: Output encoding in React; Markdown rendered with a sanitizer; no dangerouslySetInnerHTML on untrusted content. |
| SEC-14 | B |  | Web: All DB access parameterized (JPA/JDBC binding); no string-built SQL. |
| SEC-15 | C | G4 | Web: Rate limits on login, reset, MFA, upload and job-submission endpoints. |
| SEC-16 | B |  | Web: Validation of all inputs (Bean Validation) with length and format limits. |
| SEC-20 | B |  | Secrets: API keys, DB password, encryption master key, GitHub App private key read only from environment or secrets provider. |
| SEC-22 | C | G5 | Secrets: Key rotation procedure re-encrypts stored credentials without downtime. |
| SEC-23 | A |  | Secrets: Log and prompt scrubbing removes values matching known secret patterns before writing or sending. |
| SEC-24 | B |  | Secrets: Secrets never sent to the frontend, never placed in generated project code, never in documents. |
| SEC-50 | B | scan of AI-SEP | Supply chain: Dependency scanning (OWASP Dependency-Check and Trivy) on AI-SEP itself in the build; no unresolved Critical/High at release. |
| SEC-51 | B | SBOM | Supply chain: SBOM (CycloneDX) generated for the JAR. |
| SEC-52 | B | image pinning and scan | Supply chain: Sandbox images pinned by digest and scanned before registration. |
| SEC-60 | B |  | Transport: TLS configurable on the JAR or via reverse proxy; DB, SMTP, execution host and provider calls over TLS. |
| SEC-61 | B |  | Data: Uploaded files stored outside the web root, served only through authorized download endpoints with Content-Disposition: attachment. |
| SEC-62 | A |  | Audit: Security events (denials, lockouts, overrides, destructive authorizations) visible on the admin dashboard. |
| ERR-02 | A |  | Authorization failures return 403 (or 404 where revealing existence would leak information) with no detail about which check failed. |
| ERR-04 | A |  | Concurrent-modification conflicts return 409 with the current version. |
| ERR-05 | A |  | Retryable provider errors (429, 529/overload, 5xx, timeouts) retry with exponential backoff and jitter (default 5 attempts, max 2 min); exha |
| ERR-06 | C | G12 | Non-retryable provider errors (400, 401, 403, content refusal) fail the step immediately with the cause; 401/403 also alert admins. |
| ERR-07 | A |  | Non-idempotent remote operations (push, PR/MR creation, branch deletion) are never retried blindly: the system first checks remote state, th |
| ERR-09 | C | G7 | Execution host unreachable: new jobs queue, running jobs fail with an infrastructure cause, health turns degraded, admins are notified. |
| ERR-10 | C | G8 | Database unavailable: readiness probe fails; in-flight requests return 503; jobs resume after reconnection. |
| ERR-11 | C | G9 | Storage full or unwritable: uploads and renders fail with a clear error; health turns degraded. |
| ERR-12 | B |  | Parsing failures are reported per file with the reason; other files in the same upload continue. |
| ERR-13 | B |  | Every failed job keeps its logs and partial evidence and can be retried as a new attempt. |
| DATA-01 | B |  | PostgreSQL is the only database. The 35 minimum entities of spec §18 are present, plus: project settings for opt-in scopes, capability regis |
| DATA-03 | B |  | UUID primary keys for externally referenced entities; foreign keys, unique, check constraints and indexes defined for every relationship and |
| DATA-04 | B |  | Optimistic locking (version column) on user-editable aggregates: projects, requirements, questions, test cases, defects, documents, settings |
| DATA-06 | B |  | Credentials and MFA secrets stored encrypted (SEC-21); passwords stored only as Argon2id hashes. |
| DATA-07 | B |  | Timestamps stored in UTC (timestamptz); displayed in the user's browser time zone. |
| DATA-08 | C | G11 | Archive makes a project read-only; hard delete (admin only) removes DB rows except audit records, removes files and workspaces, and requests |
| DATA-09 | C | G13 | Audit records are never deleted by the application; retention is configurable and defaults to indefinite. |
| DATA-10 | B |  | Evidence is immutable once written; corrections create a new evidence record linked to the old one. |
| DATA-12 | A |  | Backup covers DB and artifact storage together, with a consistency procedure (DB dump time ≤ storage snapshot time). |

## 3. Implementation gaps found (class C)

| Gap | Requirement | What is missing |
| --- | --- | --- |
| G1 | FR-CFG-002, NFR-CAP-02 | Limits (agent sessions, builds, tests, scans, upload sizes), password policy and SMTP are set only in `application.yml`. SDD §17.2 requires runtime-editable keys that the administrator changes in the UI, stored in `platform_settings` and audited. |
| G2 | FR-CFG-003, BR-32 | There is no *Test connection* action for SMTP, ClamAV, SonarQube, GitHub App, GitLab instances or the execution host. |
| G3 | SEC-11 | No CORS configuration. The browser default is same-origin, but allowed origins cannot be configured. |
| G4 | SEC-15 | Rate limits exist for sign-in, password reset, MFA and setup, but not for uploads and job submission. |
| G5 | SEC-22 | `CredentialCipher.reencrypt` exists, but no procedure re-encrypts all stored credentials to the current key version. |
| G6 | FR-CFG-005 | The legal owner name is only a packaging parameter. It must be a configurable value that the licence notices use. |
| G7 | NFR-REL-05, ERR-09 | Health does not report the execution host, and administrators are not notified when it becomes unreachable. |
| G8 | ERR-10 | While the database is unavailable, in-flight requests get 500 instead of 503. |
| G9 | ERR-11 | A full or unwritable storage volume is not reported as a clear upload or render error, and health does not turn degraded (to verify, then fix). |
| G10 | NFR-OBS-02 | Only HTTP and JVM metrics exist. Jobs, queue depth, AI calls, tokens and cost, sandbox runs and failures are missing, and there is no way for a Prometheus scraper to authenticate. |
| G11 | DATA-08 (OPEN-M10-01) | A hard delete leaves uploaded documents, run logs and reports in artifact storage. |
| G12 | ERR-06 | Provider 401/403 errors fail the step, but administrators are not alerted. |
| G13 | DATA-09 | Audit retention is not configurable, and there is no archival procedure. The application itself must never delete audit records. |

## 4. Test levels and environment

| Level | Tooling | Environment |
| --- | --- | --- |
| Requirement checks (class A/B) | JUnit integration tests on embedded PostgreSQL 18.6 and Docker over mTLS; schema and source scans | Build workspace |
| System E2E per role | Playwright on Chromium + axe-core 4.11 | Installed package on a clean Ubuntu 26.04 host (container), HTTPS |
| Performance and capacity | k6 (`aisep/k6` image) | Installed package; load generator on the same network |
| Reliability | Scripted fault injection: `kill -9`, provider simulator returning 5xx, PostgreSQL restart, execution host stopped, full storage volume | Installed package |
| Operations | Upgrade from a 0.1.0 package, WAL archiving and PITR, separate database host, Podman execution host, larger restore dataset | Drill hosts |
| Security scans of AI-SEP itself (SEC-50..52) | Trivy, Dependency-Check, CycloneDX SBOM | Build workspace (databases as far as reachable offline) |

**Known environment constraints.** These are recorded, not hidden:
- Firefox and WebKit builds for Playwright cannot be downloaded (`cdn.playwright.dev` is refused by the proxy), so NFR-CMP-01 and FR-TST-008 stay Blocked unless the domain is allowed.
- Live Anthropic, GitHub and GitLab tests need credentials (ASM-02).
- The drill hosts are containers (RSK-26).
- Free disk space (about 19 GB) rules out a 50 GB dataset, so the restore is measured on the largest dataset that fits and extrapolated.

## 5. Order of work

1. Close the gaps G1–G13, each with tests (Phase 6 stage S1).
2. Class A/B requirement checks and the RTM update (S2).
3. System E2E journeys per role, with axe on all main screens (S3).
4. Performance and capacity (S4).
5. Reliability fault injection (S5).
6. Operations items carried over from M18 (S6).
7. Manuals and OpenAPI (S7).
8. Test summary report, then commit, tag `phase6`, bundle and sync (S8).

Each stage is committed when its tests pass, so progress is kept in the project files.
