# AI-SEP — Implementation status

Last updated: 2026-11-20

## Where things stand

- **Current phase:** 7 — security and release review (authorized 2026-11-23, D-248): **review complete 2026-11-23, release candidate tagged `phase7-rc1`**. Awaiting the sponsor's release decision (version 1.0.0).
- **Done in Phase 6:** S1 gaps G1–G13 (D-204..D-219), S2 requirement checks (D-220..D-236), S3 system journeys and accessibility (75 screens, 0 violations; D-237), S4 performance and capacity (PERF-01..05 met, CAP-01 one hour 1,160 jobs 0 failed; D-238, D-239, D-241), S5 reliability (kill -9 recovery 10/10 within 96 s, provider outage pauses and resumes; D-240, D-242), S6 Podman execution host (D-243) and operations drill: remote verify-full database, upgrade from m18, PITR to a clean server, audit archive, 2.9 GB restore (D-244, D-245); S7 OpenAPI from code with a frontend contract test (D-246), Resume and Retry job controls (D-247), User Manual, Administrator Manual with configuration reference, API Reference; S8 test summary report `docs/test-evidence/P6/PHASE6_TEST_SUMMARY_REPORT.md`. RTM: 353 of 361 rows Verified, 3 partly verified (SEC-50, SEC-52: scanner databases unreachable, OPEN-P6-03; FR-EXE-001: rootless Podman needs a cgroup v2 host, OPEN-P6-04), 4 Blocked (live credentials, Firefox/WebKit), 1 Open (NFR-SCL-01, OPEN-P6-01).
- **Done in Phase 7:** R1 threat model review (every SDD 15.2 control mapped to code and tests); R2 OWASP ZAP baseline and authenticated scans of the installed package, authorization probe, two retests; R3 secret scan of the whole history, TLS and headers, systemd confinement 3.4 → 1.4; R4 dependency advisory scan and npm audit clean, sandbox base image updates; R5 release notes, release review record, release candidate. Defects fixed: D-249, D-250, D-251, D-252, D-254; accepted: D-253 (CSP inline styles). No Critical/High open.
- **Last full build:** 2026-11-23, `mvn clean verify` BUILD SUCCESS: 378 backend tests (3 live tests skipped), 94 frontend tests, 90.4% line coverage. Release candidate drill passed; ZAP retest with 0 errors in the application log; dependency advisory scan clean.
- **Next:** sponsor release decision (release review record `docs/test-evidence/P7/r5/release-review.md`). Open for the sponsor: OPEN-P6-01, OPEN-P6-05, OPEN-M18-01; needing access: OPEN-P6-02..04, live credentials (ASM-02).
- **Install from the folder:** `release/AI-SEP-0.1.0-SNAPSHOT.tar.gz` with `docs/manuals/installation-guide.md`.
- **Resume from the folder:** clone `release/ai-sep-source.bundle` (`git clone ai-sep-source.bundle ai-sep`), then `cd source && ./mvnw clean verify` with JDK 25 and Node.js 22.

## Phase status

| Phase | Status | Evidence |
| --- | --- | --- |
| 1. Specification analysis | Complete | `docs/phase1/` |
| 2. Requirements baseline | Complete — SRS v1.0 baselined 2026-10-31 | `docs/srs/` |
| 3. Architecture | Complete — SDD v1.0 baselined 2026-10-31, ADR-01..18 accepted | `docs/sdd/` |
| 4. Implementation planning | Complete — plan v1.0 | `docs/plan/README.md` (full plan online) |
| 5. Incremental implementation | Complete — M0–M18 done (2026-11-13) | `docs/test-evidence/` |
| 6. Integration and system testing | Complete — 2026-11-20, tag `phase6` | `docs/test-plan/`, `docs/test-evidence/P6/` (test summary report) |
| 7. Security and release review | Review complete 2026-11-23, RC `phase7-rc1`; release decision pending | `docs/test-plan/PHASE7_REVIEW_PLAN.md`, `docs/test-evidence/P7/` |

## Increments

| # | Increment | Status | Tests (from reports) | Notes |
| --- | --- | --- | --- | --- |
| M0 | Foundation | **Done** | 51 backend, 4 frontend; 0 failures; 89.8% line coverage | Embedded PostgreSQL 18.6; JAR builds with UI inside and no `application.yml` |
| M1 | Authentication | **Done** | 81 backend, 11 frontend, 1 browser smoke run; 0 failures; 92.3% line coverage (94.4% domain/application) | First-run setup, login, sessions, lockout, rate limits, MFA, password change/reset, CSRF, headers, sign-in screens |
| M2 | User administration and access | **Done** | 114 backend, 16 frontend, 1 browser smoke run; 0 failures; 92.6% line coverage (93.9% domain/application) | Users admin, capabilities, Operation catalogue, AccessDecisionService, @RequiresAccess, job-step re-checks |
| M3 | Projects | **Done** | 128 backend, 22 frontend, 1 browser smoke run; 0 failures; 93.4% line coverage (93.7% domain/application) | Projects, members, ownership transfer/reassign, FROZEN, settings/target scope, archive/restore/hard delete, project-level access checks, workspace shell |
| M4 | Approvals and governance | **Done** | 136 backend, 26 frontend, 1 browser smoke run; 0 failures; 93.5% line coverage (93.0% domain/application) | Checkpoints and policies, hash-bound decisions, admin override, destructive authorizations, opt-in with versioned disclosures, ContentGate |
| M5 | Execution environment | **Done** | 145 backend (incl. real Docker over mTLS), 28 frontend, 1 browser smoke run; 0 failures | Hardened sandboxes, internal networks, egress proxy allowlist, evidence, reaper, manual runs, image registry |
| M6 | Document intake | **Done** | 158 backend (incl. real parse sandbox over mTLS), 32 frontend, 1 browser smoke run; 0 failures; 91.5% line coverage (91.1% domain/application) | Uploads with signature checks, size and quota limits, ClamAV INSTREAM scanning (protocol stand-in; real clamd not live-verified), versions with SHA-256, Tika/Tesseract parsing in the sandbox with source references, typed Markdown, Documents section |
| M7 | AI provider | **Done** | 185 backend (1 skipped: live API NOT_LIVE_VERIFIED), 35 frontend, 1 browser smoke run; 0 failures; 91.4% line coverage (90.9% domain/application) | AIProvider + Claude adapter (SDK 3.3.0, API 2026-10-21), gateway with opt-in, budget reservation, limiter, retries, scrubbing, usage; models, prices, agent definitions, budgets and usage admin |
| M8 | Agent runtime | **Done** | 194 backend (1 skipped: live API NOT_LIVE_VERIFIED), 38 frontend, 1 browser smoke run; 0 failures; 91.4% line coverage (90.6% domain/application) | Sessions as jobs, persisted conversation and tool calls, ToolProvider registry, ToolGuard, untrusted wrapping, cancellation, budget/opt-in pauses, SSE streams, Activity section |
| M9 | Requirements and clarification | **Done** | 203 backend (1 skipped: live API NOT_LIVE_VERIFIED), 43 frontend, 1 browser smoke run; 0 failures; 91.3% line coverage (90.3% domain/application) | Versioned requirements with sources and diff, Analyst tools, consolidated questionnaire with coverage and duplicate detection, answers and assumptions, registers, hash-bound baselines with approval, CSV/XLSX/MD exports, change requests, Requirements and Clarifications sections |
| M10 | Source control | **Done** | 220 backend (3 skipped: live Anthropic, GitHub, GitLab — NOT_LIVE_VERIFIED), 46 frontend, 1 browser smoke run; 0 failures; coverage gate met | Local, GitHub (App/PAT) and GitLab (token) adapters with JGit; archive import/export with safety checks; working copy and file/Git tools for agents; feature-branch convention; destructive authorizations for protected/force pushes and branch deletion; pull requests with traceability; audited operations; sandbox snapshot; Development section |
| M11 | Orchestration | **Done** | 235 backend (3 skipped: live Anthropic, GitHub, GitLab — NOT_LIVE_VERIFIED; incl. SEC-03 matrix with 1,504 checks and a real Docker agent build), 51 frontend, 1 browser smoke run; 0 failures; 89.8% line coverage (88.6% domain/application) | Orchestrator plans validated by a deterministic engine; pre-flight and confirm; stage-ordered execution with checkpoints by mode; limited scope → NOT_PERFORMED / DELIVERED_LIMITED_SCOPE; missing in-scope capability pauses; fix-loop limit; Architect artifacts with classified basis, diagrams (source), ADRs, change requests; implementation plan; agent build/test tools with PAUSED_CHILD suspension and snapshot out; delivery summary; Overview execution panel and Architecture section. Open: OPEN-M11-01 (artifact type list) |
| M12 | Test management | **Done** | 250 backend (3 skipped: live Anthropic, GitHub, GitLab — NOT_LIVE_VERIFIED; incl. real Docker runs of pytest, project commands, Playwright/Chromium against a static-web environment, k6 against a python-app environment), 54 frontend, 1 browser smoke run; 0 failures; 89.8% line coverage (88.8% domain/application) | Plans linked to the baseline, versioned cases validated as a batch, NFR targets only from baselined NFRs, tagged suites, test-assets area, platform-generated runners, report ingestion (JUnit XML, Playwright JSON, k6), isolated test environments, manual HUMAN-EXECUTED and AI-HEURISTIC results kept apart, coverage and report, Tester tools, Testing section. Open: RSK-18 (Firefox/WebKit not obtainable here) |
| M13 | Defects | **Done** | 254 backend (3 skipped: live Anthropic, GitHub, GitLab — NOT_LIVE_VERIFIED; incl. the Tester agent's defect driving a fix task in a running execution), 58 frontend, 1 browser smoke run with a real Docker build moving a defect to RETEST; 0 failures; 89.7% line coverage (88.7% domain/application) | Defects with the SRS 6.4 lifecycle enforced per role and acting mode (Developer agent only to FIXED; Owner decisions never by agents); defects pre-filled and linked from failed executions; validated links; FIXED needs a repository commit; RETEST taken by the platform on a successful build containing the fix; closure only with a newer passing re-execution of a linked case by a Tester; Owner requests for deferral and risk acceptance; append-only history; filters and CSV/XLSX export; defect tools for agents; fix tasks from defects during execution; open defects in the delivery summary; Defects section and "Raise defect" from Testing |
| M14 | Security testing | **Done** | 262 backend (3 skipped: live Anthropic, GitHub, GitLab — NOT_LIVE_VERIFIED; incl. live Docker scans with ZAP baseline/active, Trivy config/secret/image, Dependency-Check test-fixture data), 62 frontend, 1 browser smoke with real Trivy and ZAP scans; 0 failures; 89.4% line coverage (88.2% domain/application) | Confirmed scopes (agents propose, people confirm), scans limited to the project's own sandbox targets, scanner images from checksum-verified downloads, findings only from tool reports with fingerprints, AI review findings kept apart until confirmed, shared lifecycle with verification by re-running the originating check, threat models, SonarQube import, defects for findings, Security Assessment Report, Security section and SonarQube settings. Not live: Trivy/NVD vulnerability data (RSK-19), real SonarQube (RSK-20) |
| M15 | Documents and traceability | **Done** | 296 backend (3 skipped: live Anthropic, GitHub, GitLab — NOT_LIVE_VERIFIED; incl. all 24 types rendered live in the render sandbox), 69 frontend, 1 browser smoke with real PDF rendering; 0 failures; 89.8% line coverage (88.7% domain/application) | 24 user-approved document types with capability mapping, datasets from each module's records only, gaps marked and blocking COMPLETE, narrative only from named records, DOCX/PDF/Markdown/HTML/text/XLSX/CSV/PPTX/diagram formats (PDF and diagrams in a network-less render sandbox), versioned templates with preview and activation, per-document deliverable approval, REVIEW_REQUIRED on changed inputs (commit, baseline, evidence), trace links derived plus manual, RTM with CSV/XLSX export, Generated documents and Traceability sections, template administration |
| M16 | Release management | **Done** | 315 backend (3 skipped: live Anthropic, GitHub, GitLab — NOT_LIVE_VERIFIED; incl. a full-scope project released end to end in the real sandbox), 72 frontend, 1 browser smoke from orchestration to RELEASED with package checksum; 0 failures; 90.0% line coverage (89.1% domain/application) | REL-01..15 evaluated with evidence (D-183), separate stage statuses, READY_FOR_RELEASE only from the evaluation (no state endpoint), automatic candidate and package (manifest, source, build, documents, reports) with SHA-256, final release approval always required, rejection supersedes, limited scope never released, Owner deviations for REL-12, DEPLOY sandbox verification from the generated guide, Release section |
| M17 | Dashboards and notifications | **Done** | 327 backend (3 skipped: live Anthropic, GitHub, GitLab — NOT_LIVE_VERIFIED; incl. real SMTP delivery to a local test server), 79 frontend with axe-core WCAG 2.1 AA checks, 1 browser smoke with axe-core in Chromium (0 violations on 4 screens); 0 failures; 90.0% line coverage (89.2% domain/application) | Admin dashboard (12 indicators) and user dashboard (10 panels, own permitted projects only) per the working lists of D-189 (OPEN-M17-01); in-app notifications from audit records in the same transaction for questions, approvals, jobs, permission and opt-in changes, infected uploads and budget thresholds; live push over SSE; e-mail copies by preference; live sandbox output in the UI |
| M18 | Packaging and operations | **Done** | 330 backend (3 skipped: live Anthropic, GitHub, GitLab — NOT_LIVE_VERIFIED; incl. licence report and audit administration), 81 frontend; 0 failures; 90.1% line coverage (89.2% domain/application); clean-host install and restore drill PASSED on Ubuntu 26.04 container hosts (restore 62 s for ~400 MB, files byte-identical, audit chain intact) | Delivery package with checksum; install/upgrade/start/stop scripts; hardened systemd unit; daily backup timer; backup and restore scripts; PostgreSQL role script; execution-host setup with TLS and firewall; third-party licence report (NFR-LIC-01); audit search/export/verify (FR-AUD-003/004); Installation Guide and Backup and Recovery Manual |

## M0 verification summary

| Area | What was verified |
| --- | --- |
| Configuration | Starts from one external `application.yml`; refuses to start without `AISEP_MASTER_KEYS` and names it without printing values |
| Errors | Problem Details with stable code and correlation ID; validation field errors; no internal details on 500 |
| Storage | Path traversal, absolute paths and symlink escapes refused; size limit with no leftovers; write-once areas protected |
| Encryption | AES-256-GCM round trip; context binding; tamper detection; key rotation |
| Audit | Append-only (application role denied UPDATE/DELETE/TRUNCATE; trigger); hash chain intact under 50 concurrent writers; tampering detected at the exact record |
| Jobs | 100 concurrent duplicate submissions → 1 job; retry with backoff; non-retryable failure; cancel of running job within seconds; expired lease reclaimed; step journal survives a simulated crash; pause/resume; linked retry |
| Logging | JSON lines with MDC; secrets masked |
| Modules | Spring Modulith verification passes for shared, platform, audit, jobs |

## M1 verification summary

| Area | What was verified |
| --- | --- |
| First-run setup | Token only when no admin exists; logged and written to `<storage>/bootstrap/token`; one use, 60-minute expiry; `/setup` closes afterwards; first admin must enrol MFA |
| Login | Username or e-mail; Argon2id hashes, re-hashed when parameters change; identical response for unknown, locked, disabled or wrong password; lockout after 5 failures for 15 minutes; per-IP and per-account rate limits with `Retry-After` |
| Sessions | HttpOnly SameSite=Lax cookie (Secure by default), session ID changes on login and MFA completion; idle and absolute timeouts; logout invalidates the session; password change ends other sessions |
| MFA | RFC 6238 vectors; enrolment with QR code; 10 single-use recovery codes; replay of a used code refused; enforcement for admins or all users |
| Password reset | Offered only when SMTP is configured; single-use hashed 30-minute token; no account enumeration |
| Web security | CSRF required on state-changing requests; CSP, frame-ancestors none, nosniff, Referrer-Policy, Permissions-Policy; admin paths need the Strict admin cookie; Problem Details on 401/403 without check details |
| No default credentials | No in-memory user, no HTTP Basic; code scan for hard-coded credentials |
| Browser | Real JAR + PostgreSQL + Chromium: setup → sign-in → MFA enrolment → home → sign-out → sign-in with recovery code |

## M2 verification summary

| Area | What was verified |
| --- | --- |
| Access decision | All operations × 32 capability combinations × 2 roles × 4 project relations against an independent statement of SRS 4.1–4.4; inactive and locked accounts denied everything but public operations; state, opt-in, budget and destructive checks each enforced; missing policies fail closed; denials audited, never explained to the client |
| Deny by default | Build test: every endpoint declares `@RequiresAccess`; undeclared endpoint refused at run time |
| Jobs | Start check and re-check on revocation, deactivation, lock and membership loss → `CANCELLED_PERMISSION` |
| Users | Create (temporary password / e-mail link), list with search, filters, sort, paging; edit with ETag/If-Match; activate/deactivate (sessions end at once); lock/unlock (clears failed-login lock); password reset; MFA reset; activity; never deleted (privilege + trigger); last administrator protected under concurrency |
| Capabilities | Grant/revoke audited with actor, old/new value and mandatory revocation reason; all 32 combinations; own capabilities visible to the user only; registry and enum agree |
| Mass assignment | Unknown request fields rejected |
| Browser | Admin creates a Tester, the user signs in, revocation and deactivation take effect immediately in the user's browser |

## M3 verification summary

| Area | What was verified |
| --- | --- |
| Visibility | Users list only member projects; administrators see all, read-only, and each read is audited |
| IDOR | Every project endpoint answers 404 to non-members and for unknown IDs (API tests and browser run) |
| Roles | Owner/Contributor/Viewer rights per SRS 4.2 through the decision matrix; Viewer cannot edit (403) |
| Ownership | Exactly one Owner; transfer completes only on acceptance; admin reassignment needs a justification |
| Freeze | Deactivating the Owner freezes the project and blocks agent operations until reassignment |
| Settings | Target scope, commands, cycle limit; autonomy mode fixed after baseline; optimistic locking |
| Lifecycle | Archive is read-only; only administrators restore or hard-delete (archived only); audit stays |

## M4 verification summary

| Area | What was verified |
| --- | --- |
| Checkpoints | Six checkpoints; all apply in approval-based mode, baseline plus admin-mandated ones in autonomous mode; baseline cannot be switched off |
| Decisions | Owner approves, rejects or requests changes (comment required for the last two); decider, role, type, time and artifact hash recorded and audited |
| Version binding | Approval holds only for the exact hash; a decision on a changed artifact is refused and the request superseded |
| Authority | Contributor with every capability, Viewer: 403; non-member: 404; administrator override needs a justification; Owner needs no capability |
| Destructive operations | Denied without authorization; scoped to operation, target and requester; Owner/admin approves; 24 h validity; single use; expiry enforced |
| Opt-in | Disabled by default; Owner requests after reading the disclosure; admin approves the same version; ContentGate allows only approved scopes; revocation applies at the next check; disclosures versioned and append-only |

## M5 verification summary

| Area | What was verified |
| --- | --- |
| Engine connection | Mutual TLS to the Docker Engine; a client without a certificate is refused |
| Hardening | UID 10001, no capabilities, no-new-privileges, seccomp filter, read-only root, no engine socket, CPU/memory/PID/tmpfs limits |
| Network | No route out by default; metadata address unreachable; only allowlisted hosts through the proxy (200 vs 403); direct access refused |
| Outcomes | Exit code, timeout, memory limit and cancellation each classified; only infrastructure errors retried |
| Evidence | Log and reports stored write-once with SHA-256 hashes that match the files; unsafe archives refused |
| Lifecycle | Containers and networks removed after each run; expired orphans reaped |
| Manual runs | API → job → sandbox; capability and project-role checks; idempotent start; revocation stops a running sandbox |

## M6 verification summary

| Area | What was verified |
| --- | --- |
| Formats | PDF (text and scanned page), DOCX with table, XLSX sheets, PPTX slides, PNG, Markdown and text parsed in the sandbox with page/sheet/slide/table references |
| OCR | Tesseract confidence stored per fragment; below the threshold flagged |
| Failure reporting | Encrypted and corrupt files reported with reasons; parse failures, timeouts and memory limits reported as FAILED with the cause |
| Upload checks | Content signature vs extension; accepted types only; 413 over the file limit or project quota; EICAR refused, quarantined and audited (scanner protocol stand-in) |
| Unscanned mode | Uploads refused until an administrator accepts unscanned files; then marked UNSCANNED |
| Versions | Same logical name or explicit document adds a version; originals unchanged with matching SHA-256; download as attachment with nosniff |
| Access | Viewers read, Contributors upload, non-members 404, cross-project versioning refused |

## M7 verification summary

| Area | What was verified |
| --- | --- |
| Provider contract | Request shape, streaming events, tool-call assembly, usage, stop reasons, every documented error class, timeouts, cancellation, model check (recorded responses) |
| Gateway | Approved model, price in force, opt-in before any call, secret scrubbing, platform rules in the system prompt |
| Resilience | Backoff with jitter honouring retry-after; non-retryable errors fail at once; limiter pauses on 429 |
| Cost and budgets | Exact cost from the price in force; worst-case reservation refused over budget; threshold recorded once per month; usage export |
| Administration | Model approval with provider check, prices, immutable agent definition versions with activate and roll back, budgets, usage by user, project, agent and model |
| Live API | NOT_LIVE_VERIFIED: no API key available |

## M8 verification summary

| Area | What was verified |
| --- | --- |
| Loop and persistence | Turns and tool calls persisted; an interrupted session resumes without repeating finished turns |
| ToolGuard | Tools not offered refused; offered tools refused by the access decision; refusals audited and returned to the model |
| Prompt injection | Corpus of injected instructions: no unauthorized tool call; wrapper cannot be broken out of (simulated model) |
| Rights changes | Capability revoked mid-session stops it before the next tool; opt-in revoked blocks the next turn; budget exhaustion pauses and resumes |
| Cancellation | Session and child job cancelled within 10 s |
| Live events | SSE per user and project, within 2 s, replay with Last-Event-ID, streams closed when access ends |

## M9 verification summary

| Area | What was verified |
| --- | --- |
| Requirements | Keys never reused; immutable versions with optimistic locking (409); sources required for extracted items; history with word diff; IDOR 404 |
| Analyst | Session reads documents as untrusted data and saves only through validating tools; refused submissions save nothing and return the reason (simulated model) |
| Questionnaire | One round per session covering 12 categories and 4 lenses; duplicates linked; follow-ups linked to answered parents; drafts, final answers, assumptions for optional questions |
| Baselines | Blocked by open mandatory questions; SHA-256 over content; withdrawn when content changes while pending; approval → BASELINED, rejection → CLARIFICATION |
| Exports and change requests | CSV/XLSX/MD with RTM skeleton, labelled assumptions and formula defusing; change request approval creates the next baseline and supersedes the previous one |
| Browser | Full flow from Analyst run to baseline 2 via change request (`requirements-smoke`); two UI defects found and fixed (D-118, change-request defaults) |

## M10 verification summary

| Area | What was verified |
| --- | --- |
| Local mode | ZIP and repository-archive (bundle, zipped .git) import, browsing by working copy and branch, history with trailers, ZIP export, sync, hard-delete clean-up |
| Archive safety | Traversal, absolute and drive paths, escaping or absolute links, too many files, too large, duplicates, file/folder clashes, `.git` content and links in zipped repositories refused |
| Agent tools | list/read/search return untrusted SOURCE_CODE data; write/edit/delete need CODE_WRITE; commits only on feature branches; non-developers refused server-side |
| Pushes | Feature branches push freely; default, protected and non-convention branches need GIT_PUSH_PROTECTED; force pushes GIT_FORCE_PUSH; deletion GIT_BRANCH_DELETE; each authorization single-use; rejected pushes reported |
| GitHub / GitLab | App JWT → installation token, PAT and project token against recorded-format REST (WireMock) and a real smart-HTTP Git server: repository listing, linking, clone, push with the right Git user, pull/merge request with traceability; foreign clone hosts refused; secrets absent from responses, database plaintext and logs |
| Sandbox | The Docker sandbox builds from the imported working copy (ManualRunIT) |

## M18 verification summary

| Area | Verified |
| --- | --- |
| Package | `AI-SEP-0.1.0-SNAPSHOT.tar.gz` (142 MB) with SHA-256; checksum checked before unpacking in the drill |
| Install | `install.sh` on a clean Ubuntu 26.04 host: system user, directories and modes, random database passwords and master key (never printed), units installed, daily backup timer enabled; a second install refused |
| Start/stop | `start.sh` checks secrets permissions, keys, storage and TLS, then waits for readiness over HTTPS; hardened unit (`ProtectSystem=strict`, no capabilities) |
| Execution host | `setup.sh`: Docker on TLS 2376, nftables admits only the application server; re-run moves the allowed address; old server refused |
| Backup | Scheduled unit while running: dump, then storage, then config; MANIFEST and SHA256SUMS; 401 MB in 2 s |
| Restore | Clean host, `restore.sh --with-config`: checksums verified, single-transaction pg_restore, storage, ready in 62 s from packages; TOTP sign-in, 10 files byte-identical, audit chain intact; damaged backup refused |
| Licences | 392 components with licences; no GPL/AGPL-only; report in `LICENSES/` |
| Audit admin | Search, CSV export without formula cells, chain verification; administrators only; export and verify audited |
| Not exercised | VM or physical hosts, sandbox run on the drill execution host, 50 GB restore time, WAL/PITR, Ubuntu 24.04, separate DB server, `--upgrade` (RSK-26, RSK-27; Phase 6) |

## M17 verification summary

| Area | Verified |
| --- | --- |
| Notifications | Written before commit under a savepoint from audit records; recipients by rule and current permission; actor excluded; recipient-only read; unread counts; 180-day purge |
| Delivery | Live push on the user's SSE stream; e-mail over real SMTP when configured and opted in, outcome recorded; preferences versioned |
| Dashboards | 12 admin indicators, 10 user panels; panels see only the user's memberships where the panel's read operation is allowed; admin endpoint 403 for users |
| Accessibility | axe-core WCAG 2.1 A/AA in Vitest and in Chromium (colour contrast included); five issues found and fixed |
| Live output | Build/test output on the project stream before the run finishes; live output dialog |

## M16 verification summary

| Area | Verified |
| --- | --- |
| Criteria | REL-01..REL-15 met / not met with detail and evidence, unit-tested per criterion and end to end; stored per project with audit of changes |
| States | READY_FOR_RELEASE entered only by the evaluation when all criteria hold, left when one fails; no API sets a state (BR-40); DELIVERED_LIMITED_SCOPE never ready, prepare refused (BR-42) |
| Candidate and package | Auto-prepared at a completed execution; manual prepare with a validated label; ZIP with manifest, source archive, build evidence, documents and reports; artifact and manifest SHA-256; immutable in the database |
| Approval | FINAL_RELEASE always required; APPROVED → RELEASED; changes requested → superseded, back to IN_PROGRESS, no automatic re-preparation at the same commit |
| REL-12 / REL-13 | Owner deviations with reason, one active per requirement, withdrawable; DEPLOY run of the guide's commands on a fresh source copy, tied to the guide version and commit |
| Found and fixed | Project state removed from the document overview dataset so recording a release does not flag its own documents (D-184) |

## M15 verification summary

| Area | Verified |
| --- | --- |
| Types and access | 24 types (D-174); generation only with a capability the type names, generic 403 otherwise; documentation all types |
| Content | Datasets from each module's records only (D-176); "Evidence not available — reason" blocks; DB refuses COMPLETE/PENDING_APPROVAL/APPROVED with gaps; narrative only in prose sections, from listed record sets that hold records, append-only, shown with sources and author |
| Formats (live) | Every type in every defined format; PDF via LibreOffice and diagrams via PlantUML/Mermaid in RENDER runs without network or source; DOCX embeds rendered diagrams; Draw.io wraps the SVG |
| Templates | Shipped defaults; upload validated by rendering a sample, inactive version, preview, activation per type, deactivation; Thymeleaf code-execution payloads refused |
| Versions | Baseline, commit, evidence IDs, ADRs and dataset versions recorded; regeneration creates a new version with revision history; REVIEW_REQUIRED when inputs change (a commit flags exactly the source-control-based documents) |
| Approval | A COMPLETE deliverable submitted per document and decided by the Owner; stale versions cannot be approved |
| Traceability | Derived links from requirements, testing, defects, security, scm, orchestration and documents; tasks↔commits via jobs; manual links; RTM JSON/CSV/XLSX; RTM document |

## M14 verification summary

| Area | Verified |
| --- | --- |
| Scope | No scan without a confirmed scope; agents propose, only a person holding Security Tester confirms; window, tools and targets enforced on every scan; targets limited to the project's own sandbox targets (D-167); authentication header stored encrypted, never in commands, logs or responses |
| Scans (live, Docker) | ZAP baseline and authenticated active scan against the project's static-web test environment; Trivy configuration, secret and image (secrets) scans; Trivy filesystem vulnerability scan reported NOT_RUN for lack of a database; Dependency-Check with the labelled test-fixture data image; all scan runs without network beyond their environment |
| Findings | Normalized only from tool reports (ZAP, Trivy, Dependency-Check, SonarQube); deduplicated by fingerprint; secret values never copied; shared lifecycle with Owner requests; FIXED → RETEST on a successful build containing the fix; closed by re-running the originating check |
| AI review | AI_REVIEW until confirmed with evidence; cannot be fixed before; listed apart and not counted as confirmed |
| Links and report | Defects raised for confirmed findings and linked both ways; Security Assessment Report (JSON, Markdown) listing tools not run with reasons and the findings that block release; open findings in the delivery summary; fix tasks for new confirmed Critical/High findings during execution |

## M13 verification summary

| Area | Verified |
| --- | --- |
| Lifecycle | SRS 6.4 table in one place; groups from DEFECT_RAISE / FIX / VERIFY / OWNER_DECIDE and the acting mode; the Developer agent is limited to IN_PROGRESS and FIXED; agents never take Owner decisions (BR-31) |
| From failed tests | Defects pre-filled from FAIL or BLOCKED executions and linked to the case, execution, run, commit and requirements (FR-TST-009); "Raise defect" under Testing |
| Fix and retest | FIXED needs a repository commit; RETEST is taken by the platform when a successful build contains the fix (run observer, plus recent builds), shown live with a real Docker build in the browser smoke; CLOSED and REOPENED need a passing or failing re-execution of a linked case, recorded after the fix, that is not AI-HEURISTIC and not a developer run |
| Owner decisions | A Tester's deferral or risk acceptance becomes one pending request; the Owner approves or rejects with a reason, or decides directly |
| Records | Append-only transition history with actor kind, agent role, job, session, comment and evidence; validated links; filters; CSV/XLSX export with formula cells neutralised |
| Orchestration | A defect raised during a running execution creates a fix task in development (cycle counted); open defects are in the delivery summary |

## M12 verification summary

| Area | What was verified |
| --- | --- |
| Design | Plans linked to the baseline; batch validation with all reasons; versions kept; targets only from non-functional requirements whose text states the value |
| Results | Pass/Fail only from reports (JUnit XML, Playwright JSON, k6 summary) or a person holding TESTER; Developer and agents cannot set a status; label/executor constraint in the database; AI heuristic reviews never pass or fail |
| Sandbox runs | pytest, project commands (reports collected even when the command fails), Playwright on Chromium against a static-web environment, k6 with an NFR-derived threshold replacing the script's own, an environment that never became ready (Blocked), commit recorded, evidence with hashes |
| Agent | The Tester submits cases, writes an asset and runs a suite; its "I certify it" is not a result; environment check |
| UI | Testing section: cases, manual results, suites and runs, coverage, report, assets (Vitest and browser smoke) |

## M11 verification summary

| Area | What was verified |
| --- | --- |
| Plans | Orchestrator proposals validated deterministically: stage/capability, scope, completion, held capability, baseline keys, dependencies, cycles, coverage; rejected plans save nothing and return reasons; no planning before the baseline |
| Execution | Pre-flight and confirm; stage-ordered execution; checkpoints in approval-based mode (architecture, development plan, development and testing completion); approve, changes requested (rework, fix + retest) and reject (pause); pause/resume rules |
| Scope and blocking | Stages outside the scope NOT_PERFORMED → DELIVERED_LIMITED_SCOPE with delivery summary; in-scope stage without the capability → PAUSED_BLOCKED, resolved by narrowing the scope; fix-loop limit pauses until raised |
| Architecture | Artifacts with classified basis and inputs, diagram sources, ADRs; Developer change request → Architect assessment before development finishes |
| SEC-03 | 32 capability combinations × 5 agents × 6 entry paths, 1,504 checks; only the original requester retries or resumes a job |
| Agent builds | `run_build` as a child job in the real Docker sandbox, agent job suspended in PAUSED_CHILD and resumed, log tail as untrusted data, developer evidence purpose, changed source returned uncommitted, ignored output not |
| UI | Overview execution panel and Architecture section (Vitest, browser smoke through three approvals to limited-scope delivery) |

## Known limitations at this point

- Sandboxes receive the working copy (M10); Developer snapshot-out is in place (M11, D-142); live sandbox output is streamed to the UI (M17, D-194); Node.js image is not the current LTS (RSK-14); Podman not yet verified.
- User activity shows sign-ins, jobs, projects, approvals and AI usage (FR-USR-010).
- The requirement baseline checkpoint is exercised end to end (M9); architecture, development plan, development completion and testing completion are exercised by the orchestration engine (M11); final release is exercised end to end (M16).
- Workspace section names await sponsor confirmation against spec §17.3 (OPEN-M3-01); the dashboard indicators and panels against §17.1/§17.2 (OPEN-M17-01).
- Installation and restore are verified on container hosts with ~400 MB of data; a VM drill, the 50 GB restore time, WAL/PITR and the upgrade path are left for Phase 6 (RSK-26, RSK-27). AI-SEP's own licence text awaits the owner's legal review (OPEN-M18-01).
- Breached-password list is small (186 entries; D-63, RSK-13).
- ClamAV scanning is verified against a protocol stand-in only; a real clamd has not been reached (RSK-15). Administrators and the uploader are notified of infected uploads (M17; OPEN-M6-01 closed).
- Extracted fragments are stored and shown as untrusted data; the delimiters that mark them as data in prompts are applied by the agent runtime (M8).
- The Claude adapter is verified against recorded responses only; live calls are NOT_LIVE_VERIFIED until an API key is provided (RSK-16). Budget threshold notifications are delivered (M17). Requirements tools are in place (M9); source tools are in place (M10); test tools are in place (M12); defect tools are in place (M13); security tools are in place (M14); document tools are in place (M15); a session waiting for a child job is suspended in PAUSED_CHILD and frees its worker (M11, D-140).
- Compatibility testing is verified on Chromium only; Firefox and WebKit cannot be obtained in this build environment and are recorded Blocked (RSK-18). Defects from failed tests and the defect-driven fix loop are in place (M13, D-163); a defect raised while the execution waits at a checkpoint is decided by the Owner at that checkpoint. Defect links to security findings (M14) and releases (M16) are in place (D-158, D-188).
- Orchestrator, Architect and Developer output quality cannot be judged until the live Claude API is available; the platform-side validation is verified (M11). Architecture artifact types are a working list (OPEN-M11-01); diagrams are rendered to PNG/SVG in generated documents (M15); the Architecture view still shows their source.
- Analyst output quality (real extraction and question quality) cannot be judged until the live Claude API is available; the platform-side validation that constrains it is verified (M9).
- GitHub and GitLab are verified against recorded-format REST responses and a local Git server only; live runs need test credentials (ScmLiveIT, FR-SCM-016). The test-assets area (FR-SCM-020) is in place (M12, D-153). Hard delete does not yet purge other modules' stored files (OPEN-M10-01).

- Execution-host features (M5+) will be verified on the local Docker engine in the build workspace, which cannot pull from public registries; images are built from a local Ubuntu base.
- Live Anthropic/GitHub/GitLab verification needs sponsor credentials (ASM-02).
