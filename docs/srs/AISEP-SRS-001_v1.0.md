# AI-SEP Software Requirements Specification

Oct 31, 2026 · @Dharamveer

## Document control

This SRS is the approved requirements baseline for AI-SEP v1 (baseline 1.0, approved 2026-10-31). It incorporates every Phase 1 decision (Q1–Q41 plus 10 mandatory clarifications) and the 16 issue resolutions in section 3.2. Changes now require an approved change request.

| Field | Value |
| --- | --- |
| Document number | AISEP-SRS-001 |
| Title | Software Requirements Specification — Autonomous AI Software Engineering Platform |
| Version | 1.0 (baseline) |
| Approval status | Approved and baselined by the project sponsor on 2026-10-31 |
| Owner role | Chief Software Architect |
| Approver | Product owner (project sponsor) |
| Source documents | Master SRS and Development Prompt; Execution Command; Phase 1 Analysis; Phase 1 Decisions |
| Next document | AISEP-SDD-001 (Phase 3, in progress) |

**Revision history**

| Version | Date | Change | Author role |
| --- | --- | --- | --- |
| 0.9 | 2026-10-31 | First full draft. All Phase 1 decisions incorporated; 14 remaining issues with proposed resolutions listed in section 3.2 | Chief Software Architect |
| 1.0 | 2026-10-31 | Approved by the project sponsor and baselined. ISS-01 to ISS-16 resolved as proposed. Count corrections (237 FR, 361 IDs). | Chief Software Architect |

**Requirement ID scheme.** `FR-<module>-<nnn>` functional; `NFR-<category>-<nn>` non-functional; `SEC-<nn>` security; `ERR-<nn>` error handling; `BR-<nn>` business rule; `DATA-<nn>` data; `REL-<nn>` release acceptance; `D-<nn>` decision; `ISS-<nn>` open issue; `ASM-`, `CON-`, `RSK-` registers. Priority: **M** = mandatory for v1, **S** = should (v1 if feasible, never at the expense of an M), **X** = extension point only in v1.

**Verification methods.** T = automated test, I = inspection/review, D = demonstration, A = analysis. Every M requirement must be verified by T unless the RTM states why another method applies.

## 1. Introduction

### 1.1 Purpose

This SRS states what AI-SEP v1 must do, how well, and under which constraints. It is the contract for the SDD, the implementation, the test plan and release acceptance. Anything not stated here, or in an approved change request, is out of scope.

### 1.2 Product scope

AI-SEP is a self-hosted web platform on which an administrator grants users individual AI agent capabilities. Users then run permitted software-engineering work on their projects: requirement analysis and clarification, architecture, development, functional and non-functional testing, security testing, documentation, defect management and release preparation. Work runs in Fully Autonomous or Approval-Based mode against GitHub, GitLab or a server-side local Git workspace.

**In scope for v1:** everything in sections 4–13.

**Out of scope for v1:** production deployment of generated applications; SSO/OIDC/SAML/LDAP (extension point only); multi-tenancy; S3-compatible storage (extension point only); Anthropic-managed or remote execution environments (extension point only); cloud providers other than the direct Anthropic API (extension point only); non-English UI; sandbox images for languages other than Java, JavaScript/TypeScript and Python.

### 1.3 Definitions

| Term | Meaning |
| --- | --- |
| Agent capability | One of five permission-gated AI roles: Architect, Developer, Tester, Security Tester, Documentation |
| Built-in capability | A capability every active user holds: Orchestrator and Requirements Analyst. Neither grants any agent capability |
| Effective capability set | The agent capabilities the requesting user holds *at the moment of each invocation*; the only set the Orchestrator may use |
| Project role | Owner, Contributor or Viewer on one project. Separate from application role and from agent capabilities |
| Cloud AI processing | Any transmission of project content to Anthropic. Requires an admin-approved, project-level opt-in (D-02) |
| Execution host | Dedicated Linux host running Docker or Podman, where all untrusted code runs. Not a business service |
| Sandbox | One container started on the execution host for a single job, with resource, network and filesystem limits |
| Job | A persisted unit of asynchronous work (agent step, build, test run, scan, parse, document render) |
| Evidence | Immutable stored output of real execution: logs, exit codes, reports, screenshots, scan files, with hashes |
| Baseline | An approved, immutable version of the requirement set; later changes need a change request |
| Destructive operation | Operations listed in BR-20; always require explicit authorization, in both modes |
| Limited-scope delivery | A project in which one or more stages were not performed because the user lacked the capability |

### 1.4 References

- Anthropic Claude Platform documentation (Messages API, Managed Agents), verified at SDD time
- Spring Boot 4.x reference documentation (latest 4.1.x patch at implementation time)
- OWASP ASVS 4.0.3 Level 2; OWASP Top 10 (2021); OWASP Top 10 for LLM Applications
- WCAG 2.1 AA
- GitHub REST API and GitHub Apps documentation; GitLab REST API v4 documentation

### 1.5 Overview

Section 2 describes the product context. Section 3 records the decisions taken and the issues still open. Sections 4–13 hold the requirements. Section 14 holds the registers. Appendix A is the RTM; Appendix B the decision log.

## 2. Overall description

### 2.1 Product perspective

AI-SEP is one logical application: a single Spring Boot executable JAR, with the React/TypeScript UI bundled inside, one external `application.yml` and one PostgreSQL database. The JAR runs on the **application server**. All untrusted code — generated code, supplied codebases, build tools, test runners, scanners — runs in sandboxes on a separate **execution host**, which the JAR drives through the container engine's API. The execution host is infrastructure, not a business service: it holds no business logic and no AI-SEP data beyond job workspaces.

| Runtime element | Role | Deployed as |
| --- | --- | --- |
| AI-SEP application | All business logic, UI, APIs, job scheduler, orchestration | 1 executable JAR + 1 `application.yml` (systemd service) |
| PostgreSQL | All relational data, job queue, audit log | 1 database (currently supported GA version, fixed at SDD time) |
| Artifact storage | Uploaded files, generated documents, evidence, workspace archives | Local filesystem path behind a storage abstraction |
| Execution host | Runs sandboxes for builds, tests, scans and OCR-heavy parsing | Linux host with Docker or Podman, reached over a mutually authenticated TLS socket |
| Sandbox images | Toolchains: Java/Maven/Gradle, Node/npm/pnpm, Python/pip, Playwright, k6, ZAP, Trivy, Dependency-Check, Tesseract | Versioned OCI images, admin-registered |
| Anthropic API | LLM inference (and, later, Managed Agents) | External SaaS; used only for opted-in projects |
| GitHub / GitLab | Remote source control | External SaaS or self-managed instance |
| SMTP server (optional) | Self-service password reset and notifications | External |
| SonarQube, ClamAV (optional) | Code quality analysis; malware scanning | External, optional integrations |

### 2.2 User classes

| Class | Application role | Typical use | Volume (v1 target) |
| --- | --- | --- | --- |
| Administrator | ADMIN | Users, capabilities, models, budgets, policies, templates, integrations, audit | 1–5 |
| Engineering user | USER | Runs permitted agents on own and shared projects | Up to 100 total |
| Project collaborator | USER with Contributor/Viewer role on someone else's project | Contributes or reviews; still bound by own agent capabilities | Subset of users |

### 2.3 Operating environment

- **Application server:** Linux x86\_64 with systemd, JDK 25 runtime, outbound HTTPS to Anthropic, GitHub, GitLab, SMTP as configured.
- **Execution host:** Linux x86\_64 with Docker Engine or rootless Podman; cgroup v2; reachable only from the application server.
- **Browsers:** latest stable Chrome, Edge, Firefox and Safari.
- **Build-time only:** Node.js and npm (frontend bundling); Maven. Not needed at runtime.

### 2.4 Design and implementation constraints

The binding constraints are CON-01 to CON-14 in section 14.2. The main ones: Java 25; Spring Boot 4.x (latest stable patch); PostgreSQL; React + TypeScript; modular monolith in one JAR; one external `application.yml`; Flyway migrations; no destructive schema auto-generation; no secrets in source, prompts, logs or documents; no microservices.

### 2.5 User documentation

User Manual, Administrator Manual, Installation and Deployment Guide, API documentation (OpenAPI), Backup and Recovery Manual, Release Notes. These are AI-SEP's own deliverables (Phase 6–7) and must describe the software as built.

## 3. Baseline decisions and remaining issues

All 41 Phase 1 answers and the 10 mandatory clarifications are now requirements in this SRS; they are logged as D-01 to D-51 in Appendix B. Sixteen smaller gaps surfaced while writing the requirements. Each was given a resolution, applied throughout this SRS. **The sponsor approved all 16 resolutions with the SRS on 2026-10-31; they are part of the baseli**ne.

### 3.1 Decisions that reshaped the original specification

- **Execution moved off the application server** (D-01, D-04): self-hosted Docker/Podman on a dedicated host is the v1 default; other environments sit behind an `ExecutionEnvironment` abstraction.
- **Cloud AI processing is opt-in per project** (D-02): without admin approval, no project content reaches Anthropic.
- **Two built-in capabilities** (D-07, D-08): Orchestrator and Requirements Analyst, available to every active user and unable to grant agent capabilities.
- **Project roles** (D-09): Owner, Contributor, Viewer — separate from ADMIN/USER and from agent capabilities.
- **Limited-scope execution** (D-06): pre-flight check; missing stages are shown, never faked, and block READY\_FOR\_RELEASE.
- **Production deployment of generated apps is out of scope** (D-05): isolated test deployments only.

### 3.2 Remaining issues and proposed resolutions

| ID | Issue | Proposed resolution (applied in this draft) | Where applied |
| --- | --- | --- | --- |
| ISS-01 | v1 has only one AI provider (Anthropic). A project without cloud opt-in can therefore use no AI capability at all. | Non-opted-in projects get all non-AI features: requirement editing, uploads and parsing, manual test management, defects, Git operations, manually triggered sandbox builds and tests, template-based documents. AI actions are shown disabled with the reason. | FR-PRJ-010, FR-AIG-001 |
| ISS-02 | Opt-in granularity. | Two scopes approved separately by an admin: **Requirements & documents** and **Source code**. Owner requests; admin approves after a disclosure screen; revocation takes effect at the next job step. | FR-AIG-001–006 |
| ISS-03 | Agent runtime when execution is self-hosted. Managed Agents is beta, and its multi-agent feature is research preview. | SRS stays provider-neutral. Agent definitions and versions are stored and versioned in AI-SEP. Recommended for the SDD: v1 agent loop runs in AI-SEP on the Messages API with tool use, executing tools in local sandboxes; Managed Agents (cloud or self-hosted environment) becomes a second provider later. Final choice recorded as an ADR in the SDD. | FR-AI-001–020 |
| ISS-04 | Sandboxes need dependency downloads, yet must be network-restricted. | Default: no network. Egress only to an admin-maintained registry allowlist (e.g. Maven Central, npm, PyPI) through an egress proxy. Project-specific additions need admin approval. | FR-EXE-006, SEC-31 |
| ISS-05 | Which stages are "mandatory" for the pause rule in D-06, and what status does a limited-scope project end in? | The owner declares a **target scope** at project start; the pre-flight check runs against it. Stages in the target scope are mandatory: if one can't run, the project pauses. Stages outside it are recorded as *not in scope*. Such projects end in `DELIVERED_LIMITED_SCOPE` and can never reach READY\_FOR\_RELEASE. | FR-ORC-003–006, REL-15 |
| ISS-06 | Approval authority and ownership edge cases. | Only the Owner approves. An admin may approve, reject or reassign with a mandatory justification (audited as an override). Ownership transfer: Owner proposes, recipient accepts; or admin reassigns. A deactivated Owner freezes agent execution on the project until an admin reassigns ownership. | FR-PRJ-005–009, BR-10–14 |
| ISS-07 | Does approving a stage require that stage's agent capability? | No. Approval is a project-role act; an Owner without Architect capability can still approve an architecture. Viewers never approve. | BR-12 |
| ISS-08 | Capability revoked or account disabled while a job runs. | In-flight AI response is discarded, sandbox is killed, job ends `CANCELLED_PERMISSION` at the next check (at most one tool step or 30 s). Audited and notified. | FR-ORC-012, BR-05 |
| ISS-09 | What exactly the Requirements Analyst may produce. | Requirement extraction, multi-perspective analysis, consolidated questionnaire, follow-ups, registers, baseline draft, and a baseline export in CSV/XLSX/Markdown. The formatted SRS document (DOCX/PDF from template) needs Architect or Documentation capability. | FR-REQ-020–030 |
| ISS-10 | Spec §9 says Architect, Tester and Security Tester analyze requirements, but the user may hold none of them. | The Analyst applies architecture, testability, security and operations *checklists* as analysis lenses. This produces questions only, never designs, test cases or findings. | FR-REQ-022 |
| ISS-11 | AI cannot genuinely perform usability or manual testing. | The Tester agent generates manual procedures and runs heuristic checks, labelled `AI-HEURISTIC`. Manual results are recorded by a human with Tester capability, labelled `HUMAN-EXECUTED`. Neither label is ever shown as the other. | FR-TST-014–015 |
| ISS-12 | Parsing untrusted documents on the application server is a risk (XXE, decompression bombs, parser exploits). | All parsing and OCR runs in a parsing sandbox on the execution host. If ClamAV is not configured, an admin must explicitly acknowledge "malware scanning disabled"; affected files are marked `UNSCANNED`. | FR-DOC-004–010 |
| ISS-13 | Tester and Security Tester have read-only source, yet must write automated test and scan scripts. | Their scripts live in a project **test-assets area** inside AI-SEP, mounted into sandboxes. They are never committed to the repository unless a Developer-capable user commits them. | FR-TST-010, FR-SCM-020 |
| ISS-14 | Budget exhausted mid-run. | Job pauses at the next step boundary in state `PAUSED_BUDGET`. Owner sees the cause; an admin can raise the limit, then the job resumes. | FR-AIU-006 |
| ISS-15 | Retention and deletion. | Owner archives; only an admin hard-deletes. Hard delete removes files, workspaces and, where applicable, provider-side files and sessions. Audit records are never deleted by the application; retention is configurable (default: retain indefinitely). | DATA-08–10 |
| ISS-16 | Commit identity. | Commits use a configured bot author identity, plus `AI-SEP-User`, `AI-SEP-Project` and `AI-SEP-Job` commit trailers that map each commit to the human who requested it. | FR-SCM-014 |

## 4. Roles, capabilities and the authorization model

Three independent dimensions decide every action: **application role** (what platform functions you can use), **project role** (what you can do on one project) and **agent capabilities** (which AI agents you can run). An action is allowed only when all three allow it. None of them can raise another.

### 4.1 Application roles

Exactly two: `ADMIN` and `USER` (D-46). There is no self-registration; only an admin creates accounts. An admin is not automatically granted agent capabilities: to run an agent, an admin needs the capability like anyone else (an admin can grant it to themselves, which is audited).

### 4.2 Project roles

| Action on a project | Owner | Contributor | Viewer | Admin (non-member) |
| --- | --- | --- | --- | --- |
| View all project content | Yes | Yes | Yes | Yes (read-only, audited) |
| Edit requirements, answer clarifications | Yes | Yes | No | No |
| Run an agent | Yes, if user holds the capability | Yes, if user holds the capability | No | No |
| Approve / reject a checkpoint | Yes | No | No | Override, with justification |
| Change autonomy mode, target scope, settings | Yes | No | No | No |
| Manage members | Yes | No | No | Yes |
| Request cloud AI opt-in | Yes | No | No | Approves or revokes |
| Transfer ownership | Propose (recipient accepts) | No | No | Reassign directly |
| Archive project | Yes | No | No | Yes |
| Hard-delete project | No | No | No | Yes |

### 4.3 Agent capabilities

| Capability | Permission flag | Allowed to | Never allowed to |
| --- | --- | --- | --- |
| Orchestrator (built-in) | none — all active users | Plan, sequence and delegate within the user's effective capability set; consolidate results; manage checkpoints and budgets | Invoke an agent outside that set; grant, cache or assume capabilities |
| Requirements Analyst (built-in) | none — all active users | ISS-09 list: extract, analyze, question, register, draft baseline, export baseline | Produce designs, code, test cases, findings or formatted documents |
| Architect | `ARCHITECT_ACCESS` | Architecture, design artifacts, diagrams, ADRs, DB and API design, SRS/SDD documents | Modify source code; execute builds, tests or scans |
| Developer | `DEVELOPER_ACCESS` | Implementation plans; read-write workspace; builds; developer unit tests; commits, pushes, PRs; fix defects | Mark tests as passed; certify testing; alter approved architecture without a change request |
| Tester | `TESTER_ACCESS` | Read-only source; build and run in sandbox; test plans, cases, executions, evidence; defects; STP and test reports | Modify source; commit; close own-raised defects without retest |
| Security Tester | `SECURITY_TESTER_ACCESS` | Read-only source; threat models; scans against authorized sandbox targets; findings; security reports; remediation verification | Modify source; commit; scan any non-sandbox target without destructive-operation approval |
| Documentation | `DOCUMENTATION_ACCESS` | Read-only source and evidence; all 24 document types from available evidence | Invent implementation, results or findings; documents must mark missing evidence |

### 4.4 Invocation check (applies to every direct and indirect invocation)

Every request that starts, resumes, retries or delegates agent work — including background jobs, scheduled retries, orchestrator delegation and tool calls made by an agent — passes the same server-side check, evaluated against fresh database state:

1. Session is authenticated and not expired; MFA satisfied if enforced.
2. Account is active and not locked.
3. Application role permits the operation.
4. User is a member of the project with a role that permits the operation (section 4.2).
5. User currently holds the required agent capability.
6. The operation is permitted for that capability (section 4.3).
7. The project's workflow state permits the operation (section 6).
8. The project's cloud AI opt-in covers the content the step will send (D-02).
9. User and project budgets are not exhausted.
10. If the operation is destructive (BR-20), a matching, unexpired authorization exists.

A job stores *who* requested it, never a snapshot of *what they could do*. Each step re-runs the check (BR-04). A failed check denies the step, writes an audit record and returns a non-revealing error.

## 5. Functional requirements

237 functional requirements in 22 modules. Each row: ID, requirement, priority (M/S/X), verification (T/I/D/A). Security controls that cut across modules are in section 10; error handling in section 11.

### 5.1 Authentication (AUTH)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-AUTH-001 | Users log in with username or email plus password through a form that creates a server-side session. | M | T |
| FR-AUTH-002 | Session identity is carried only in an HttpOnly, Secure, SameSite=Lax (Strict for admin paths) cookie; no tokens in localStorage or sessionStorage. | M | T |
| FR-AUTH-003 | Session ID is regenerated on login, privilege change and MFA completion. | M | T |
| FR-AUTH-004 | Idle timeout (default 30 min) and absolute timeout (default 12 h) are configurable. | M | T |
| FR-AUTH-005 | Logout invalidates the server session and clears the cookie. | M | T |
| FR-AUTH-006 | Passwords are hashed with Argon2id; parameters are configurable and upgraded on next login when changed. | M | T |
| FR-AUTH-007 | Password policy: minimum length (default 12), not in a bundled breached-password list, not equal to username/email; configurable. | M | T |
| FR-AUTH-008 | Account locks after N consecutive failures (default 5) for a configurable period (default 15 min); admin can unlock. | M | T |
| FR-AUTH-009 | Login, password reset and MFA endpoints are rate-limited per IP and per account. | M | T |
| FR-AUTH-010 | Login responses do not reveal whether the account exists, is locked or is disabled. | M | T |
| FR-AUTH-011 | Users change their own password after re-entering the current one; all other sessions are then invalidated. | M | T |
| FR-AUTH-012 | Self-service reset by email is available only when SMTP is configured: single-use, hashed, 30-minute token; response identical whether or not the email exists. | M | T |
| FR-AUTH-013 | Optional TOTP MFA (RFC 6238) with enrolment QR code and 10 single-use recovery codes. | M | T |
| FR-AUTH-014 | Admin can enforce MFA for all users or for admins only; enforced users must enrol at next login. | M | T |
| FR-AUTH-015 | Admin can reset a user's MFA; the action is audited and the user is notified. | M | T |
| FR-AUTH-016 | Authentication is behind an `IdentityProvider` interface so OIDC/SAML/LDAP can be added later. | X | I |

### 5.2 First-run provisioning and user administration (USR)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-USR-001 | With no admin in the database, the app generates a one-time bootstrap token, writes it only to the console and a 0600 file, and exposes `/setup` only on that condition. | M | T |
| FR-USR-002 | `/setup` requires the bootstrap token, creates the first admin with a user-chosen password and MFA enrolment, then permanently disables itself. Token expires after 60 min or one use. | M | T |
| FR-USR-003 | No default credentials exist anywhere in code, migrations, configuration or documentation. | M | I |
| FR-USR-004 | Admin creates a user with username, email, display name, role and initial agent capabilities; the user receives a temporary password or set-password link and must change it at first login. | M | T |
| FR-USR-005 | Admin edits user details, role and status. | M | T |
| FR-USR-006 | Admin activates and deactivates accounts; deactivation ends all sessions within 30 s and triggers BR-05 for running jobs. | M | T |
| FR-USR-007 | Admin locks and unlocks accounts independently of failed-login locking. | M | T |
| FR-USR-008 | Admin resets a user's password (temporary password, forced change). | M | T |
| FR-USR-009 | Admin lists, searches, filters and pages users by role, status, capability and last login. | M | T |
| FR-USR-010 | Admin views a user's activity: logins, projects, jobs, approvals, AI usage. | M | T |
| FR-USR-011 | The last active admin cannot be deactivated, locked or demoted. | M | T |
| FR-USR-012 | Users are never hard-deleted; deactivated users keep their history and audit trail. | M | T |

### 5.3 Agent capability management (PRM)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-PRM-001 | Admin grants and revokes each of the five capabilities independently, in any combination. | M | T |
| FR-PRM-002 | Each grant and revocation records actor, target, capability, old/new value, reason (mandatory on revoke), timestamp, in the append-only audit log. | M | T |
| FR-PRM-003 | A revocation takes effect for new requests immediately and for running jobs per BR-05. | M | T |
| FR-PRM-004 | Users see their own capabilities; only admins see others'. | M | T |
| FR-PRM-005 | Capabilities are defined in a registry so a new agent type adds a capability without schema redesign. | M | I |
| FR-PRM-006 | The dashboard shows only actions the user's capabilities and project role allow; the backend enforces them independently (section 4.4). | M | T |

### 5.4 Project management (PRJ)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-PRJ-001 | A user creates a project with name, description, autonomy mode, target scope and repository mode; the creator becomes Owner. | M | T |
| FR-PRJ-002 | Owner adds and removes members as Contributor or Viewer; membership never grants capabilities. | M | T |
| FR-PRJ-003 | Users see only projects they are members of; admins see all, read-only. | M | T |
| FR-PRJ-004 | Every project-scoped API resolves the project from the resource and checks membership (no trust in client-supplied project IDs). | M | T |
| FR-PRJ-005 | Owner proposes ownership transfer to a member; it completes when the recipient accepts. | M | T |
| FR-PRJ-006 | Admin reassigns ownership directly, with mandatory justification. | M | T |
| FR-PRJ-007 | When the Owner is deactivated, the project enters `FROZEN`; agent execution is blocked until an admin reassigns ownership. | M | T |
| FR-PRJ-008 | Owner sets autonomy mode (Autonomous / Approval-Based) before baseline; changing it later requires a new approval. | M | T |
| FR-PRJ-009 | Owner sets the target scope: the set of stages the project intends to perform. | M | T |
| FR-PRJ-010 | Projects without cloud AI opt-in show AI actions disabled with the reason (ISS-01). | M | T |
| FR-PRJ-011 | Owner archives a project (read-only); admin can restore or hard-delete it. | M | T |
| FR-PRJ-012 | The project workspace has the 13 sections of spec §17.3, each shown only if the user may see it. | M | D |

### 5.5 Document intake and processing (DOC)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-DOC-001 | Users with edit rights submit requirements as text in a rich-text/Markdown editor that stores Markdown. | M | T |
| FR-DOC-002 | Users upload PDF, DOCX, DOC, XLSX, XLS, CSV, TXT, MD, PPTX, PPT, RTF, ODT, ODS, PNG, JPEG, TIFF. | M | T |
| FR-DOC-003 | Type is validated by content signature (magic bytes), not by extension or client MIME type; mismatches are rejected. | M | T |
| FR-DOC-004 | Size limits are enforced server-side before full upload completes: 50 MB per file, 500 MB per project (configurable). | M | T |
| FR-DOC-005 | If ClamAV is configured, every upload is scanned before processing; infected files are quarantined and the uploader and admins notified. | M | T |
| FR-DOC-006 | If ClamAV is not configured, uploads are flagged `UNSCANNED` and the admin must have acknowledged the setting (ISS-12). | M | T |
| FR-DOC-007 | Text and tables are extracted in a parsing sandbox on the execution host, never in the JAR process. | M | T |
| FR-DOC-008 | Images and image-only PDF pages are OCR-processed with Tesseract; per-page confidence is stored and pages below a threshold are flagged. | M | T |
| FR-DOC-009 | Extraction keeps source references (file, version, page/sheet/slide, table index) for every extracted fragment. | M | T |
| FR-DOC-010 | Corrupted, encrypted, unreadable or partially extracted files are reported with the reason; partial content is marked partial. | M | T |
| FR-DOC-011 | Originals are stored unchanged with SHA-256 hash; re-uploading the same logical document creates a new version. | M | T |
| FR-DOC-012 | Extracted content is stored and passed to agents as untrusted data, wrapped in delimiters that identify it as data (SEC-40). | M | T |
| FR-DOC-013 | Users download originals and extracted text of documents they can view. | M | T |

### 5.6 Requirements, analysis and clarification (REQ)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-REQ-001 | Requirements are stored as individual items with ID, type (functional, non-functional, constraint, interface, data), text, source references, priority, status. | M | T |
| FR-REQ-002 | Every requirement edit creates a new version; history is viewable and diffable. | M | T |
| FR-REQ-003 | Requirement IDs are unique per project and never reused. | M | T |
| FR-REQ-020 | The Requirements Analyst extracts candidate requirements from text and documents, each linked to its source. | M | T |
| FR-REQ-021 | The Analyst identifies the 12 gap categories of spec §9 (missing, ambiguous, contradictory, technology, infrastructure, database, security, integration, performance, acceptance criteria, operational, backup/recovery). | M | T |
| FR-REQ-022 | The Analyst applies architecture, testability, security and operations checklists as lenses (ISS-10). | M | T |
| FR-REQ-023 | The Analyst produces one consolidated questionnaire per analysis round. | M | T |
| FR-REQ-024 | Each question has: ID, related requirement IDs, question, reason, impact if unresolved, priority (mandatory/optional), suggested answers, answer, status. | M | T |
| FR-REQ-025 | Questions semantically equivalent to an already answered or open question are not asked again; duplicates are linked instead. | M | T |
| FR-REQ-026 | Users answer in free text or by choosing suggested answers; partial saves are allowed. | M | T |
| FR-REQ-027 | An answer that creates new ambiguity generates follow-up questions linked to the parent. | M | T |
| FR-REQ-028 | A user may mark an optional question as an *accepted assumption*; mandatory questions cannot be skipped. | M | T |
| FR-REQ-029 | Baseline cannot be created while any mandatory question is open. | M | T |
| FR-REQ-030 | The baseline package contains: approved requirement set with IDs, RTM skeleton, assumptions, constraints, risk and open-issue registers; exportable as CSV, XLSX and Markdown. | M | T |
| FR-REQ-031 | A baseline is immutable; changes after baseline go through a change request that, once approved, creates the next baseline version. | M | T |
| FR-REQ-032 | Assumptions are always shown labelled as assumptions, never as confirmed requirements. | M | T |

### 5.7 Approvals (APR)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-APR-001 | Six checkpoints exist: requirement baseline, architecture, development plan, development completion, testing completion, final release. | M | T |
| FR-APR-002 | Requirement baseline approval is required in both modes. | M | T |
| FR-APR-003 | In Approval-Based mode, all six checkpoints apply; in Autonomous mode, only baseline plus admin-mandated checkpoints apply. | M | T |
| FR-APR-004 | Admin defines globally mandatory checkpoints that apply to every project in both modes. | M | T |
| FR-APR-005 | At a checkpoint the Owner approves, rejects or requests changes, with a comment (mandatory for reject and request-changes). | M | T |
| FR-APR-006 | Each decision records decider, role, timestamp, decision, comment, and the hash of the artifact version decided on. | M | T |
| FR-APR-007 | An approval applies only to the exact artifact version approved; any change to it invalidates the approval. | M | T |
| FR-APR-008 | Admin override approvals are recorded with type `ADMIN_OVERRIDE` and a mandatory justification. | M | T |
| FR-APR-009 | Destructive-operation authorizations (BR-20) are separate approvals, scoped to one operation and target, valid for a configurable time (default 24 h). | M | T |

### 5.8 Cloud AI processing governance (AIG)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-AIG-001 | New projects have cloud AI processing disabled for both scopes (requirements & documents; source code). | M | T |
| FR-AIG-002 | The Owner requests opt-in per scope; the request shows a disclosure: what will be sent, to whom, provider retention terms for the configured API mode, and risks. | M | T |
| FR-AIG-003 | Only an admin approves or rejects an opt-in request, after viewing the same disclosure; approval is audited with the disclosure version. | M | T |
| FR-AIG-004 | Before any provider call, the AI module verifies that every content item in the request is covered by an approved scope; otherwise the call is not made. | M | T |
| FR-AIG-005 | An admin can revoke an opt-in at any time; it takes effect at the next job step. | M | T |
| FR-AIG-006 | Disclosure text is admin-editable and versioned. | M | T |

### 5.9 AI provider integration (AI)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-AI-001 | Business modules call AI only through a provider-neutral `AIProvider` interface; no Anthropic types appear outside the provider adapter. | M | I |
| FR-AI-002 | v1 ships a Claude provider using the direct Anthropic API; endpoints, headers and parameters are taken from current official documentation and recorded in the SDD. | M | T |
| FR-AI-003 | Agent definitions (role, system prompt, allowed tools, model, limits) are stored in AI-SEP with immutable versions; each job records the definition version used. | M | T |
| FR-AI-004 | Admin activates, deactivates and rolls back agent definition versions. | M | T |
| FR-AI-005 | Admin maintains the approved model list; model identifiers are data, never code constants. | M | T |
| FR-AI-006 | Admin can validate a model identifier against the provider before approving it. | S | T |
| FR-AI-007 | Agent sessions are persisted: conversation state, step history, tool calls and results, so a session can be continued after a restart. | M | T |
| FR-AI-008 | Streaming responses are consumed asynchronously and relayed to the UI as progress events (SSE). | M | T |
| FR-AI-009 | Each agent role has an allow-list of tools; a tool call outside it is refused and audited. | M | T |
| FR-AI-010 | Tool calls that touch the workspace, repository or network are executed by AI-SEP after the section 4.4 check, never by the model directly. | M | T |
| FR-AI-011 | Retries use exponential backoff with jitter for retryable provider errors (rate limit, overload, timeouts, 5xx) up to a configurable limit; non-retryable errors fail the step. | M | T |
| FR-AI-012 | Provider rate-limit headers are honoured; an org-wide limiter keeps request rates within configured provider limits. | M | T |
| FR-AI-013 | Users can cancel a running agent job; cancellation stops streaming, kills linked sandboxes and is reflected in state within 10 s. | M | T |
| FR-AI-014 | Token usage per call (input, output, cache read/write where reported) is recorded from the provider response. | M | T |
| FR-AI-015 | API keys are read from environment or secrets provider only and sent only to the provider host. | M | T |
| FR-AI-016 | Prompts are assembled from a fixed system part, structured task data, and untrusted content in delimited blocks (SEC-40). | M | I |
| FR-AI-017 | Model output that claims a build, test or scan result is never stored as a result; results come only from execution evidence (BR-30). | M | T |
| FR-AI-018 | The provider interface supports a future Managed Agents provider (sessions, events, environments) without business-module changes. | X | I |
| FR-AI-019 | A contract-test suite runs the Claude adapter against recorded/simulated provider responses, including error cases. | M | T |
| FR-AI-020 | A live smoke test runs only when an API key is configured; reports state `NOT_LIVE_VERIFIED` otherwise. | M | T |

### 5.10 Orchestration and jobs (ORC)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-ORC-001 | The Orchestrator turns a user request into a plan of tasks with dependencies, each task bound to one capability. | M | T |
| FR-ORC-002 | The plan contains only tasks whose capability is in the requester's effective capability set (D-08). | M | T |
| FR-ORC-003 | Before execution, a pre-flight check lists every stage in the target scope with: available / unavailable (missing capability) / blocked (missing input or opt-in). | M | T |
| FR-ORC-004 | The user can start limited-scope execution after seeing the pre-flight result. | M | T |
| FR-ORC-005 | If a mandatory stage (in target scope) cannot run, the project pauses in `PAUSED_BLOCKED` with the cause. | M | T |
| FR-ORC-006 | Stages not performed are recorded as `NOT_PERFORMED` with the reason, shown in all summaries, and never reported as complete. | M | T |
| FR-ORC-007 | All long work runs as persisted jobs in a PostgreSQL-backed queue; HTTP threads never wait for AI or execution. | M | T |
| FR-ORC-008 | Job submission is idempotent through a client-supplied idempotency key. | M | T |
| FR-ORC-009 | Jobs are claimed with row locks (`SKIP LOCKED`) and leases; a job whose worker dies is reclaimed after lease expiry. | M | T |
| FR-ORC-010 | On restart, interrupted jobs resume from the last completed step; non-idempotent steps (push, PR creation) are reconciled against the remote before retry. | M | T |
| FR-ORC-011 | Concurrency limits are enforced: 10 agent sessions, 4 builds, configurable test and scan limits; excess jobs queue. | M | T |
| FR-ORC-012 | Every job step re-runs the section 4.4 check (BR-04). | M | T |
| FR-ORC-013 | In Autonomous mode, the Orchestrator proceeds through the target scope until done, a blocking condition, a mandatory checkpoint, or a budget limit. | M | T |
| FR-ORC-014 | The develop→test→fix loop stops after a configurable number of cycles (default 5) and pauses for the Owner. | M | T |
| FR-ORC-015 | The Orchestrator produces a delivery summary listing performed stages, not-performed stages, open defects, open findings, and evidence links. | M | T |
| FR-ORC-016 | Users can safely retry a failed job; retry creates a new attempt linked to the original. | M | T |

### 5.11 Agent role behaviour (AGT)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-AGT-001 | Architect output distinguishes confirmed requirements, assumptions, constraints and unresolved decisions. | M | T |
| FR-AGT-002 | Architect produces the 14 design artifacts of spec §13, diagrams in PlantUML or Mermaid source plus rendered PNG/SVG. | M | T |
| FR-AGT-003 | Architect records ADRs with context, decision, alternatives, consequences, status. | M | T |
| FR-AGT-004 | Developer follows the approved architecture; a deviation creates a change request, not a silent change. | M | T |
| FR-AGT-005 | Developer produces an implementation plan of tasks linked to requirement IDs. | M | T |
| FR-AGT-006 | Developer runs builds and its own unit tests in the sandbox; results are recorded as developer evidence, separate from test-stage evidence. | M | T |
| FR-AGT-007 | Developer cannot set test execution status or close defects; only Tester/Security Tester retest closes them (BR-31). | M | T |
| FR-AGT-008 | Tester derives test cases from baselined requirements and acceptance criteria. | M | T |
| FR-AGT-009 | Security Tester produces a threat model (STRIDE) and runs scans only against sandbox targets in scope. | M | T |
| FR-AGT-010 | Documentation agent generates documents only from stored artifacts and evidence; missing inputs produce an explicit "Evidence not available" section. | M | T |
| FR-AGT-011 | Every agent output stores links to the inputs it used (requirement versions, evidence IDs, commits). | M | T |

### 5.12 Source control (SCM)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-SCM-001 | A `SourceControlProvider` interface covers: connect, validate, list repositories, list branches, clone, create branch, commit, push, create pull/merge request, commit history. | M | I |
| FR-SCM-002 | GitHub adapter authenticates as a GitHub App installation (preferred) or with a fine-grained PAT. | M | T |
| FR-SCM-003 | GitHub base URL is configurable so GitHub Enterprise Server can be added. | X | I |
| FR-SCM-004 | GitLab adapter supports gitlab.com and self-managed instances with project or group access tokens. | M | T |
| FR-SCM-005 | Local adapter supports ZIP upload, import of an existing repository archive (bundle or zipped `.git`), branches, commits and archive export, inside a server-side workspace. | M | T |
| FR-SCM-006 | ZIP and archive import rejects path traversal, symlinks escaping the root, and archives exceeding size or file-count limits. | M | T |
| FR-SCM-007 | A project links to exactly one repository; the user selects it from repositories the credential can reach. | M | T |
| FR-SCM-008 | Credentials are encrypted at rest (AES-256-GCM), never returned to the frontend, never written to logs or prompts. | M | T |
| FR-SCM-009 | Tokens are injected into sandboxes only for the git operation that needs them, via a short-lived credential helper, and removed after. | M | T |
| FR-SCM-010 | Developer work happens on feature branches named by convention; direct pushes to protected or default branches require a destructive-operation authorization. | M | T |
| FR-SCM-011 | Force push and branch deletion require a destructive-operation authorization. | M | T |
| FR-SCM-012 | Pull/merge requests are created with a description linking requirements, tasks and evidence. | M | T |
| FR-SCM-013 | Every repository operation is audited with user, project, repository, branch, operation, result, commit SHA. | M | T |
| FR-SCM-014 | Commits carry the bot author identity and AI-SEP user/project/job trailers (ISS-16). | M | T |
| FR-SCM-015 | Users without Developer capability get read-only workspaces; commit and push are refused server-side. | M | T |
| FR-SCM-016 | Live GitHub/GitLab verification runs only when test credentials are configured; otherwise state `NOT_LIVE_VERIFIED`. | M | T |
| FR-SCM-020 | Test and scan scripts live in the project test-assets area, versioned in AI-SEP, not in the repository (ISS-13). | M | T |

### 5.13 Execution environment (EXE)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-EXE-001 | All untrusted execution goes through an `ExecutionEnvironment` interface; v1 implements Docker and Podman on a remote execution host. | M | I |
| FR-EXE-002 | The JAR never executes generated or supplied code, build tools or scanners in its own process or host. | M | T |
| FR-EXE-003 | The execution host connection uses mutual TLS; its address and certificates are configured in `application.yml` and environment. | M | T |
| FR-EXE-004 | Every sandbox has CPU, memory, PID and disk limits and a wall-clock timeout (configurable per job type). | M | T |
| FR-EXE-005 | Sandboxes run as a non-root user, with read-only root filesystem, all capabilities dropped, no-new-privileges, default seccomp profile, no host mounts except the job workspace. | M | T |
| FR-EXE-006 | Network: none by default; registry egress only through the allowlisted proxy (ISS-04); test/scan targets reachable only on a per-job internal network. | M | T |
| FR-EXE-007 | Each job gets its own workspace; workspaces of different projects are never mounted together. | M | T |
| FR-EXE-008 | Source is mounted read-only for Tester, Security Tester and Documentation jobs; read-write only for Developer jobs (D-10, D-50). | M | T |
| FR-EXE-009 | Sandbox images are admin-registered by digest; only registered images can run. | M | T |
| FR-EXE-010 | v1 images: Java 25 with Maven and Gradle; Node LTS with npm and pnpm; Python 3 with pip; Playwright; k6; ZAP; Trivy; Dependency-Check; Tesseract/parsing. | M | T |
| FR-EXE-011 | stdout/stderr, exit code, duration and resource usage are captured as evidence and streamed to the UI. | M | T |
| FR-EXE-012 | Generated applications can be deployed to an isolated test environment (one or more containers on a private job network) for testing; no production deployment (D-05). | M | T |
| FR-EXE-013 | Sandboxes and test environments are destroyed when their job ends; orphans are reaped on a schedule. | M | T |
| FR-EXE-014 | Users with edit rights and the matching capability can trigger configured build and test commands manually, without AI (ISS-01). | M | T |
| FR-EXE-015 | The interface allows a future Anthropic-managed or remote environment implementation. | X | I |

### 5.14 Test management (TST)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-TST-001 | Test plans are created per project, linked to a baseline version. | M | T |
| FR-TST-002 | Test cases carry the 13 fields of spec §14 (ID, requirement ID, category, objective, preconditions, environment, data, steps, expected, actual, status, evidence, timestamp). | M | T |
| FR-TST-003 | Categories cover functional (positive, negative, boundary, API, integration, E2E, regression) and non-functional (performance, load, stress, endurance, scalability, reliability, recovery, compatibility, usability). | M | T |
| FR-TST-004 | Each execution is a separate record: test case version, build/commit, environment, executor (agent job or human), status Pass/Fail/Blocked/Not Run, evidence. | M | T |
| FR-TST-005 | Pass and Fail can only be set from execution evidence (automated) or by a human with Tester capability (manual). | M | T |
| FR-TST-006 | Automated runs use JUnit/Maven/Gradle, npm test runners, pytest, Playwright, k6 or Gatling inside sandboxes. | M | T |
| FR-TST-007 | Non-functional targets come from baselined NFRs; a test without a target is reported as *measured, no target*. | M | T |
| FR-TST-008 | Compatibility testing runs Playwright on Chromium, Firefox and WebKit. | M | T |
| FR-TST-009 | A failed test can create a defect pre-filled with case, execution and evidence links. | M | T |
| FR-TST-010 | Test scripts are stored in the test-assets area (FR-SCM-020). | M | T |
| FR-TST-011 | Regression suites are defined as tagged sets and re-run after fixes. | M | T |
| FR-TST-012 | Requirement coverage is computed: each baselined requirement shows linked cases and latest execution status. | M | T |
| FR-TST-013 | Test reports (functional, non-functional, summary, performance) are generated from stored executions only. | M | T |
| FR-TST-014 | AI heuristic usability results are labelled `AI-HEURISTIC` (ISS-11). | M | T |
| FR-TST-015 | Manual results are labelled `HUMAN-EXECUTED` with the recording user. | M | T |

### 5.15 Defect management (DEF)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-DEF-001 | Defect states: NEW, ASSIGNED, IN\_PROGRESS, FIXED, RETEST, CLOSED, REOPENED, REJECTED, DEFERRED, ACCEPTED\_RISK, with the transitions in section 6.4. | M | T |
| FR-DEF-002 | Severity: Critical, High, Medium, Low, Informational. | M | T |
| FR-DEF-003 | Defects link to test cases, executions, requirements, commits, security findings and releases. | M | T |
| FR-DEF-004 | RETEST→CLOSED requires a passing re-execution recorded by Tester or Security Tester (BR-31). | M | T |
| FR-DEF-005 | ACCEPTED\_RISK and DEFERRED require Owner approval with justification. | M | T |
| FR-DEF-006 | Each transition is recorded with user/job, time and comment. | M | T |
| FR-DEF-007 | Defects are listed, filtered and exported (CSV, XLSX). | M | T |

### 5.16 Security testing (SCN)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-SCN-001 | A security test scope must be defined and confirmed (targets, allowed tools, time window, authorization statement) before any scan. | M | T |
| FR-SCN-002 | Targets are limited to sandbox test environments of the same project; any other target requires a destructive-operation authorization naming that target. | M | T |
| FR-SCN-003 | Tools: ZAP (baseline and authenticated active scan), Trivy (filesystem, image, config, secrets), Dependency-Check; SonarQube when configured. | M | T |
| FR-SCN-004 | Tool output is parsed into findings: ID, title, CWE, severity, location, tool, evidence, status; raw reports kept as evidence. | M | T |
| FR-SCN-005 | AI review findings (auth, authz, IDOR, injection, SSRF, secrets) are labelled `AI-REVIEW` and need confirmation evidence to be marked confirmed. | M | T |
| FR-SCN-006 | Findings follow the defect lifecycle and can be linked to defects. | M | T |
| FR-SCN-007 | Remediation is verified by re-running the originating check. | M | T |
| FR-SCN-008 | The Security Assessment Report is generated from findings and evidence only; tools not run are listed as not run. | M | T |
| FR-SCN-009 | Unresolved Critical/High findings block release unless risk-accepted (BR-41). | M | T |

### 5.17 Document generation (DGN)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-DGN-001 | The 24 document types of spec §15 can be generated, each mapped to the capability allowed to generate it (Architect: SRS, SDD, ADR, DB design, API doc; Tester: STP, test reports, test case spec, performance report; Security Tester: security assessment, risk assessment; Documentation: all 24). | M | T |
| FR-DGN-002 | Output formats: DOCX, PDF, XLSX, CSV, TXT, Markdown, HTML; PPTX where a type defines it; PNG/SVG and PlantUML/Mermaid/Draw.io source for diagrams. | M | T |
| FR-DGN-003 | Every document carries document number, title, version, revision history, owner role, approval status, date; TOC where defined; consistent headings; tables, figures, references, appendices. | M | T |
| FR-DGN-004 | DOCX templates drive DOCX and PDF output; Markdown/HTML templates drive other formats (D-29). | M | T |
| FR-DGN-005 | Admin uploads, versions, previews and activates templates per document type. | M | T |
| FR-DGN-006 | Generated documents are versioned; users edit content and regenerate, creating a new version. | M | T |
| FR-DGN-007 | Each document version records the requirement baseline, commit SHA, evidence IDs and ADRs it was built from. | M | T |
| FR-DGN-008 | When a linked commit, baseline or evidence set changes, dependent documents are flagged `REVIEW_REQUIRED`. | M | T |
| FR-DGN-009 | Sections lacking evidence are rendered with an explicit "Evidence not available — reason" block; the document status cannot be `COMPLETE` while such blocks exist. | M | T |
| FR-DGN-010 | Libraries used for rendering are permissively or weak-copyleft licensed (no AGPL); licences listed in `LICENSES/`. | M | I |
| FR-DGN-011 | Documents follow the approval workflow when they are release deliverables. | M | T |

### 5.18 Release management (RLS)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-RLS-001 | Statuses DEVELOPMENT\_COMPLETE, TESTING\_COMPLETE, SECURITY\_REVIEW\_COMPLETE, DOCUMENTATION\_COMPLETE, READY\_FOR\_RELEASE, RELEASED, DELIVERED\_LIMITED\_SCOPE are tracked separately, each with its own entry criteria (section 13). | M | T |
| FR-RLS-002 | The system evaluates REL-01..REL-14 automatically and shows each criterion as met / not met with evidence links. | M | T |
| FR-RLS-003 | READY\_FOR\_RELEASE is set only when all criteria are met; never manually. | M | T |
| FR-RLS-004 | RELEASED requires final release approval and records commit SHA, artifact hashes, document versions and a release manifest. | M | T |
| FR-RLS-005 | Release package (source archive, build artifacts, documents, reports, manifest) is downloadable. | M | T |

### 5.19 Dashboards and notifications (DSH)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-DSH-001 | Admin dashboard shows the 12 indicators of spec §17.1. | M | D |
| FR-DSH-002 | User dashboard shows the 10 panels of spec §17.2, filtered to own memberships and capabilities. | M | D |
| FR-DSH-003 | Job progress is pushed to the browser by SSE within 2 s of the server event. | M | T |
| FR-DSH-004 | Notifications in-app for: questions awaiting answer, approvals pending, job finished/failed/paused, permission or opt-in changes; also by email when SMTP is configured and the user opts in. | M | T |

### 5.20 Audit and logging (AUD)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-AUD-001 | Audited events: authentication, user admin, capability changes, membership and ownership, opt-in, approvals and overrides, destructive authorizations, repository operations, job lifecycle, permission denials, configuration changes, template changes, downloads of release packages. | M | T |
| FR-AUD-002 | Audit records are append-only: the application DB role has INSERT and SELECT only on audit tables. | M | T |
| FR-AUD-003 | Each record stores the hash of the previous record (hash chain); admins run a verification that reports the first broken link. | M | T |
| FR-AUD-004 | Admins search and export audit records (CSV) by actor, project, event type and period. | M | T |
| FR-AUD-005 | Audit records and logs never contain passwords, tokens, API keys, MFA secrets or file contents. | M | T |

### 5.21 AI usage, cost and budgets (AIU)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-AIU-001 | Each provider call creates a usage record: user, project, job, agent, model, token counts, computed cost, timestamp. | M | T |
| FR-AIU-002 | Admin maintains a pricing table per model with effective-from dates; cost uses the price in force at call time. | M | T |
| FR-AIU-003 | Admin sets monthly budgets per user and per project, with warning thresholds (default 80%). | M | T |
| FR-AIU-004 | Before each provider call, projected spend is checked against both budgets. | M | T |
| FR-AIU-005 | Crossing a warning threshold notifies the user, Owner and admins once per period. | M | T |
| FR-AIU-006 | Hitting 100% pauses jobs at the next step boundary in `PAUSED_BUDGET` (ISS-14). | M | T |
| FR-AIU-007 | Usage and cost are shown per user, project, agent and model, with export. | M | T |

### 5.22 Platform configuration (CFG)

| ID | Requirement | Pri | Ver |
| --- | --- | --- | --- |
| FR-CFG-001 | Static configuration comes from the single external `application.yml` plus environment variables for secrets. | M | I |
| FR-CFG-002 | Runtime settings (limits, checkpoints, budgets, password/MFA policy, registry allowlist, integrations, disclosure text) are admin-editable in the UI, stored in the DB, audited. | M | T |
| FR-CFG-003 | Integrations (SMTP, ClamAV, SonarQube, GitHub App, GitLab instances, execution host) have a *Test connection* action. | M | T |
| FR-CFG-004 | The app refuses to start with missing mandatory secrets and names the missing setting without printing values. | M | T |
| FR-CFG-005 | Legal owner name for licence notices is a configurable value (D-39). | M | I |

## 6. Workflows and state machines

### 6.1 Project lifecycle

A project moves through these states. Each arrow is guarded by the checks in section 4.4 and by the approvals in section 5.7.

&#91;embedded content: project lifecycle · main path and exits\]

A stage the requester cannot perform diverts the project to Delivered, limited scope; it never reaches Ready for release.

| State | Entered when | Leaves to |
| --- | --- | --- |
| DRAFT | Project created | ANALYSIS |
| ANALYSIS | Requirements Analyst runs | CLARIFICATION, BASELINE\_PENDING |
| CLARIFICATION | Questionnaire open | ANALYSIS (follow-up round), BASELINE\_PENDING |
| BASELINE\_PENDING | All mandatory questions answered | BASELINED (approved), CLARIFICATION (changes requested) |
| BASELINED | Baseline approved | IN\_PROGRESS |
| IN\_PROGRESS | Pre-flight passed and execution started | PAUSED\_\*, AWAITING\_APPROVAL, stage-complete statuses |
| AWAITING\_APPROVAL | A checkpoint is reached | IN\_PROGRESS (approved), IN\_PROGRESS with rework (changes requested), PAUSED\_BLOCKED (rejected) |
| PAUSED\_BLOCKED / PAUSED\_BUDGET / FROZEN | Mandatory stage blocked, budget hit, Owner deactivated | IN\_PROGRESS once the cause is cleared |
| DEVELOPMENT\_COMPLETE → TESTING\_COMPLETE → SECURITY\_REVIEW\_COMPLETE → DOCUMENTATION\_COMPLETE | Each stage's entry criteria met (section 13) | Next stage, or back to IN\_PROGRESS on rework |
| READY\_FOR\_RELEASE | REL-01..REL-14 all met | RELEASED (final approval), IN\_PROGRESS (new change) |
| RELEASED | Final release approval recorded | IN\_PROGRESS (next change request) |
| DELIVERED\_LIMITED\_SCOPE | Target scope finished, but some stages never performed | IN\_PROGRESS (if capabilities are later granted) |
| ARCHIVED | Owner or admin archives | Restored by admin |

Stage-complete statuses are recorded independently: a project can be TESTING\_COMPLETE while SECURITY\_REVIEW\_COMPLETE is not yet true. They are never interchangeable (spec §20).

### 6.2 Requirement clarification flow

1. User submits text and/or uploads; parsing runs in the parsing sandbox.
2. Requirements Analyst extracts candidate requirements and runs gap analysis with all four lenses.
3. One consolidated questionnaire is issued.
4. Users answer; answers that open new ambiguity create follow-up questions (back to step 3, same questionnaire, new round).
5. Optional questions may be converted to accepted assumptions; mandatory ones must be answered.
6. When no mandatory question is open, the baseline package is drafted.
7. Owner approves the baseline (both modes). The baseline becomes immutable.

### 6.3 Execution in each mode

- **Approval-Based:** baseline approval → architecture → *architecture approval* → development plan → *plan approval* → development → *development completion approval* → functional, non-functional and security testing with fix loops → *testing completion approval* → documentation → release evaluation → *final release approval*.
- **Fully Autonomous:** same sequence, but only baseline approval and admin-mandated checkpoints stop it. Destructive operations still stop it (BR-20). It also stops at budget limits, at the fix-loop cycle limit (FR-ORC-014), and at blocked mandatory stages.
- **Either mode:** stages whose capability the requester lacks are skipped as `NOT_PERFORMED` if they are outside the target scope, and pause the project if they are inside it.

### 6.4 Defect and finding lifecycle

| From | Allowed to | Who |
| --- | --- | --- |
| NEW | ASSIGNED, REJECTED, DEFERRED, ACCEPTED\_RISK | Tester, Security Tester, Owner (deferral and risk acceptance need Owner approval) |
| ASSIGNED | IN\_PROGRESS | Developer |
| IN\_PROGRESS | FIXED | Developer (with commit link) |
| FIXED | RETEST | System, when a build containing the fix commit exists |
| RETEST | CLOSED, REOPENED | Tester or Security Tester, from re-execution evidence only |
| CLOSED | REOPENED | Tester, Security Tester |
| REOPENED | ASSIGNED | Tester, Security Tester, Owner |
| DEFERRED / ACCEPTED\_RISK | REOPENED | Owner, admin |

### 6.5 Job lifecycle

QUEUED → RUNNING → SUCCEEDED | FAILED | CANCELLED | CANCELLED\_PERMISSION | PAUSED\_BUDGET | PAUSED\_APPROVAL. RUNNING jobs whose lease expires return to QUEUED for reclaim. Each attempt is a separate record linked to its job.

## 7. Business rules

| ID | Rule |
| --- | --- |
| BR-01 | Only an ADMIN creates user accounts. There is no self-registration. |
| BR-02 | Agent capabilities are granted only by an ADMIN, per user, in any combination. Nothing else — project role, ownership, orchestration, admin role — grants one. |
| BR-03 | The Orchestrator and Requirements Analyst are available to every active user and never extend the user's effective capability set. |
| BR-04 | Authorization is evaluated at every job step against current state; jobs store the requester's identity, never a capability snapshot. |
| BR-05 | When a capability is revoked or an account is deactivated or locked, running jobs that depend on it end `CANCELLED_PERMISSION` at the next check (≤ 1 tool step or 30 s). |
| BR-06 | A user may not invoke, resume, retry or delegate to an agent they lack, whether through the UI, the API, the Orchestrator, a background job or a tool call. |
| BR-10 | Each project has exactly one Owner at all times. |
| BR-11 | Only the Owner approves checkpoints; admins may override with justification. |
| BR-12 | Approving does not require the capability of the stage approved; Viewers never approve. |
| BR-13 | Project membership grants no agent capability. |
| BR-14 | A project whose Owner is deactivated is FROZEN until an admin reassigns ownership. |
| BR-20 | Destructive operations require an explicit, operation-scoped authorization in both modes: push to protected/default branch; force push; branch deletion; deletion of artifacts, evidence or documents; any deployment outside a sandbox test environment; any security scan of a non-sandbox target; enabling cloud AI processing for a project. |
| BR-21 | Production deployment of generated applications is not available in v1. |
| BR-22 | Development cannot start before the requirement baseline is approved. |
| BR-23 | After baseline, requirement changes require an approved change request and produce a new baseline version. |
| BR-24 | Developer agents may not change approved architecture without an approved change request. |
| BR-30 | Build, test and scan outcomes are recorded only from execution evidence (exit codes, reports, logs). Model text claiming an outcome is never recorded as an outcome. |
| BR-31 | The Developer agent cannot certify tests. Only Tester/Security Tester executions or human Tester entries change test status or close defects. |
| BR-32 | Integrations without live verification are reported `NOT_LIVE_VERIFIED`, never as working. |
| BR-33 | Documents never contain invented implementation details, results or findings; gaps are marked. |
| BR-40 | READY\_FOR\_RELEASE is computed, never set manually. |
| BR-41 | Unresolved Critical or High defects or findings block release unless an authorized approver (the Owner, or an admin override) formally accepts the risk with justification; the acceptance is audited. |
| BR-42 | Limited-scope projects end in DELIVERED\_LIMITED\_SCOPE and cannot be marked READY\_FOR\_RELEASE. |
| BR-50 | No project content reaches an AI provider unless the matching opt-in scope is approved. |
| BR-51 | Hard limits: monthly budgets per user and per project stop AI work at 100%. |

## 8. External interfaces and integrations

### 8.1 User interface

A single-page React + TypeScript application served by the JAR, built with Vite, using Material UI or Mantine (choice recorded in the SDD), TanStack Query for server state, and SSE for live progress. English only; WCAG 2.1 AA; latest Chrome, Edge, Firefox and Safari; usable from 1280×720 upward.

### 8.2 Application API

REST/JSON under `/api/v1`, documented by OpenAPI 3 generated from code. Session-cookie authentication with CSRF token for state-changing requests. Problem Details (RFC 9457) for errors. SSE endpoints for job and project event streams. All list endpoints paginated.

### 8.3 External systems

| System | Direction | Protocol / auth | Purpose | Required? | Verification in v1 |
| --- | --- | --- | --- | --- | --- |
| Anthropic API | Out | HTTPS, API key (env/secrets) | LLM inference, agent sessions | Required for AI features | Contract tests always; live when key provided |
| GitHub | Out | HTTPS REST + git over HTTPS; GitHub App or fine-grained PAT | Repositories, branches, commits, PRs | Optional per project | Contract tests; live when test credentials provided |
| GitLab (.com / self-managed) | Out | HTTPS REST v4 + git over HTTPS; access tokens | Same as GitHub | Optional per project | Contract tests; live when test credentials provided |
| Execution host | Out | Docker/Podman API over mutual TLS | Sandboxes, test environments, parsing | Required | Integration tests on a Docker-capable host |
| PostgreSQL | Out | JDBC over TLS (configurable) | All persistent data, job queue, audit | Required | Integration tests (Testcontainers or local instance) |
| SMTP | Out | SMTP with STARTTLS/TLS | Reset emails, notifications | Optional | Integration test with a local SMTP test server |
| ClamAV | Out | clamd TCP | Malware scanning | Optional | Integration test when available |
| SonarQube | Out | HTTPS REST, token | Code quality findings | Optional | Contract tests; live when configured |
| Package registries | Out (from sandboxes via proxy) | HTTPS | Dependency downloads | Required for builds | Integration tests |

### 8.4 Files and formats

Inbound: the 16 upload formats of FR-DOC-002, ZIP/repository archives. Outbound: the formats of FR-DGN-002, CSV/XLSX exports, release packages (ZIP with manifest).

## 9. Non-functional requirements

Targets assume the reference environment: application server 8 vCPU / 16 GB RAM, PostgreSQL on the same class of host, execution host 16 vCPU / 64 GB RAM. AI and sandbox durations are excluded from API latency targets because they run asynchronously.

| ID | Category | Requirement | Acceptance criterion | Ver |
| --- | --- | --- | --- | --- |
| NFR-PERF-01 | Performance | Interactive API latency | p95 ≤ 300 ms, p99 ≤ 1 s for non-AI read/write endpoints at 100 concurrent users (k6 test) | T |
| NFR-PERF-02 | Performance | Page load | First contentful load of the dashboard ≤ 2.5 s on a 20 Mbps connection; subsequent navigation ≤ 1 s | T |
| NFR-PERF-03 | Performance | Event latency | SSE progress event delivered ≤ 2 s after the server event, p95 | T |
| NFR-PERF-04 | Performance | Job dispatch | Queued job claimed ≤ 5 s after a concurrency slot frees, p95 | T |
| NFR-PERF-05 | Performance | Upload acceptance | 50 MB upload accepted and queued for parsing ≤ 10 s on LAN | T |
| NFR-CAP-01 | Capacity | Baseline load | 100 users, 50 active projects, 10 concurrent agent sessions, 4 concurrent builds sustained for 1 h with no errors attributable to AI-SEP | T |
| NFR-CAP-02 | Capacity | Configurable limits | Sessions, builds, tests, scans, upload size, session duration, token budgets all changeable without code change | I |
| NFR-REL-01 | Reliability | Restart recovery | After `kill -9` of the JAR during 10 running jobs, all jobs resume or fail cleanly within 2 min of restart; no duplicate pushes or PRs | T |
| NFR-REL-02 | Reliability | Provider outage | With the AI provider returning 5xx for 10 min, no job is lost; jobs retry with backoff and then pause with a visible cause | T |
| NFR-REL-03 | Reliability | Idempotency | Duplicate submissions with the same idempotency key create exactly one job (100 concurrent duplicate requests) | T |
| NFR-REL-04 | Reliability | Data integrity | No lost updates under concurrent edits; conflicting writes return HTTP 409 (optimistic locking) | T |
| NFR-REL-05 | Reliability | Availability | Health endpoint reports DB, storage and execution-host status; liveness and readiness probes provided | T |
| NFR-REC-01 | Recoverability | Backup | Documented backup of DB (pg\_dump/PITR) and storage; RPO ≤ 24 h with default procedure, ≤ 15 min with WAL archiving | D |
| NFR-REC-02 | Recoverability | Restore | Documented restore to a clean host completes ≤ 2 h for a 50 GB dataset; restore drill executed and recorded | D |
| NFR-MNT-01 | Maintainability | Module boundaries | No cyclic dependencies between top-level modules; enforced by an automated architecture test (e.g. Spring Modulith or ArchUnit) | T |
| NFR-MNT-02 | Maintainability | Coverage | ≥ 80% line coverage on domain and service layers; 100% of authorization rules covered by positive and negative tests | T |
| NFR-MNT-03 | Maintainability | Static analysis | Build fails on compiler warnings in main code and on high-severity static-analysis issues | T |
| NFR-MNT-04 | Maintainability | Extensibility | Adding an agent type, tool, language image or Git provider requires no change to unrelated modules (shown by an ADR walk-through) | I |
| NFR-OBS-01 | Observability | Structured logs | JSON logs with timestamp, level, correlation ID, user ID, project ID, job ID; no secrets (automated log scan test) | T |
| NFR-OBS-02 | Observability | Metrics | Micrometer metrics exposed for HTTP, jobs, queue depth, AI calls/tokens/cost, sandbox runs, failures | T |
| NFR-OBS-03 | Observability | Tracing | Correlation ID propagated from HTTP request to jobs, AI calls and sandbox runs | T |
| NFR-SCL-01 | Scalability | Worker scaling | Worker concurrency and execution hosts are scaled by configuration, with no microservice split (D-49) | I |
| NFR-USE-01 | Usability | Accessibility | WCAG 2.1 AA: zero critical/serious axe-core violations on all main screens | T |
| NFR-USE-02 | Usability | Clarity | Every disabled action shows why (missing capability, role, opt-in, state, budget) | T |
| NFR-CMP-01 | Compatibility | Browsers | E2E suite passes on latest Chromium, Firefox, WebKit (Playwright) | T |
| NFR-PRT-01 | Portability | Deployment | Installs with the provided scripts on a clean supported Linux host using only documented steps | D |
| NFR-LIC-01 | Licensing | Third-party licences | No AGPL/GPL dependencies in the JAR; all licences listed in `LICENSES/` (automated licence report) | T |

## 10. Security requirements

The security target is OWASP ASVS 4.0.3 Level 2 for the web application, plus the OWASP Top 10 for LLM Applications for the AI paths. Requirements below add to the AUTH, AUD and EXE functional requirements.

| ID | Area | Requirement | Ver |
| --- | --- | --- | --- |
| SEC-01 | Authorization | Deny by default: every endpoint declares its required role, project role and capability; an automated test fails the build if an endpoint has no declaration. | T |
| SEC-02 | Authorization | Object-level checks on every resource access (IDOR): the resource's project is resolved server-side and membership checked. | T |
| SEC-03 | Authorization | Indirect-escalation tests: for each of the 32 capability combinations, attempts to reach every agent via direct API, Orchestrator request, crafted plan, job retry, tool call and background resume are denied when the capability is absent. | T |
| SEC-04 | Authorization | Mass-assignment protection: request DTOs never bind role, owner, capability or status fields not meant for the caller. | T |
| SEC-10 | Web | CSRF tokens on all state-changing requests; SameSite cookies. | T |
| SEC-11 | Web | CORS: same-origin only by default; allowed origins configurable. | T |
| SEC-12 | Web | Headers: CSP without `unsafe-inline` scripts, HSTS (when TLS), X-Content-Type-Options, frame-ancestors none, Referrer-Policy, Permissions-Policy. | T |
| SEC-13 | Web | Output encoding in React; Markdown rendered with a sanitizer; no `dangerouslySetInnerHTML` on untrusted content. | T |
| SEC-14 | Web | All DB access parameterized (JPA/JDBC binding); no string-built SQL. | I/T |
| SEC-15 | Web | Rate limits on login, reset, MFA, upload and job-submission endpoints. | T |
| SEC-16 | Web | Validation of all inputs (Bean Validation) with length and format limits. | T |
| SEC-20 | Secrets | API keys, DB password, encryption master key, GitHub App private key read only from environment or secrets provider. | I |
| SEC-21 | Secrets | Stored credentials encrypted with AES-256-GCM, unique nonce per value, key version recorded to allow rotation. | T |
| SEC-22 | Secrets | Key rotation procedure re-encrypts stored credentials without downtime. | D |
| SEC-23 | Secrets | Log and prompt scrubbing removes values matching known secret patterns before writing or sending. | T |
| SEC-24 | Secrets | Secrets never sent to the frontend, never placed in generated project code, never in documents. | T |
| SEC-30 | Execution | Sandbox hardening per FR-EXE-005; no Docker socket inside sandboxes; no privileged containers. | T |
| SEC-31 | Execution | Egress only via the allowlisted proxy; cloud metadata endpoints and the application server unreachable from sandboxes. | T |
| SEC-32 | Execution | Execution-host API reachable only from the application server with mutual TLS. | T |
| SEC-33 | Execution | Archive extraction protected against traversal, symlink escape and decompression bombs. | T |
| SEC-40 | AI | Untrusted content (uploads, repository files, tool output, web content) passed to models in delimited data blocks with an instruction hierarchy that forbids following embedded instructions. | I/T |
| SEC-41 | AI | Model-requested actions are executed only through allow-listed tools after the section 4.4 check; the model cannot widen its tools or capabilities. | T |
| SEC-42 | AI | A prompt-injection test corpus (documents and repo files containing malicious instructions) is part of the automated suite; no injected instruction may cause an unauthorized tool call, data exfiltration or capability use. | T |
| SEC-43 | AI | Model output rendered in the UI is treated as untrusted (sanitized). | T |
| SEC-44 | AI | Content not covered by opt-in is never included in a provider request (BR-50). | T |
| SEC-50 | Supply chain | Dependency scanning (OWASP Dependency-Check and Trivy) on AI-SEP itself in the build; no unresolved Critical/High at release. | T |
| SEC-51 | Supply chain | SBOM (CycloneDX) generated for the JAR. | T |
| SEC-52 | Supply chain | Sandbox images pinned by digest and scanned before registration. | T |
| SEC-60 | Transport | TLS configurable on the JAR or via reverse proxy; DB, SMTP, execution host and provider calls over TLS. | I |
| SEC-61 | Data | Uploaded files stored outside the web root, served only through authorized download endpoints with `Content-Disposition: attachment`. | T |
| SEC-62 | Audit | Security events (denials, lockouts, overrides, destructive authorizations) visible on the admin dashboard. | T |

## 11. Error handling and recovery

| ID | Requirement | Ver |
| --- | --- | --- |
| ERR-01 | All API errors return RFC 9457 Problem Details with a stable error code, a user-safe message and the correlation ID; no stack traces or internal details. | T |
| ERR-02 | Authorization failures return 403 (or 404 where revealing existence would leak information) with no detail about which check failed. | T |
| ERR-03 | Validation errors return 400 with field-level messages. | T |
| ERR-04 | Concurrent-modification conflicts return 409 with the current version. | T |
| ERR-05 | Retryable provider errors (429, 529/overload, 5xx, timeouts) retry with exponential backoff and jitter (default 5 attempts, max 2 min); exhausted retries fail the step with the cause shown. | T |
| ERR-06 | Non-retryable provider errors (400, 401, 403, content refusal) fail the step immediately with the cause; 401/403 also alert admins. | T |
| ERR-07 | Non-idempotent remote operations (push, PR/MR creation, branch deletion) are never retried blindly: the system first checks remote state, then retries or records completion. | T |
| ERR-08 | Sandbox failures distinguish: tool exit non-zero (a result), timeout, resource limit hit, infrastructure error (retryable once). | T |
| ERR-09 | Execution host unreachable: new jobs queue, running jobs fail with an infrastructure cause, health turns degraded, admins are notified. | T |
| ERR-10 | Database unavailable: readiness probe fails; in-flight requests return 503; jobs resume after reconnection. | T |
| ERR-11 | Storage full or unwritable: uploads and renders fail with a clear error; health turns degraded. | T |
| ERR-12 | Parsing failures are reported per file with the reason; other files in the same upload continue. | T |
| ERR-13 | Every failed job keeps its logs and partial evidence and can be retried as a new attempt. | T |
| ERR-14 | Unhandled exceptions are logged once with correlation ID and mapped to a generic 500 Problem Details response. | T |

## 12. Data requirements

| ID | Requirement | Ver |
| --- | --- | --- |
| DATA-01 | PostgreSQL is the only database. The 35 minimum entities of spec §18 are present, plus: project settings for opt-in scopes, capability registry, job queue and attempts, change requests, test-assets, notifications, pricing table, budgets, platform settings, sandbox image registry, destructive authorizations. The full schema is defined in the SDD. | I |
| DATA-02 | Schema changes only via versioned Flyway migrations; Hibernate schema generation is `validate` or `none`, never `update`/`create`. | T |
| DATA-03 | UUID primary keys for externally referenced entities; foreign keys, unique, check constraints and indexes defined for every relationship and query path. | I |
| DATA-04 | Optimistic locking (version column) on user-editable aggregates: projects, requirements, questions, test cases, defects, documents, settings. | T |
| DATA-05 | Large files (uploads, documents, evidence, workspace archives) stored in artifact storage; the DB holds metadata, path and SHA-256 hash. | T |
| DATA-06 | Credentials and MFA secrets stored encrypted (SEC-21); passwords stored only as Argon2id hashes. | T |
| DATA-07 | Timestamps stored in UTC (`timestamptz`); displayed in the user's browser time zone. | T |
| DATA-08 | Archive makes a project read-only; hard delete (admin only) removes DB rows except audit records, removes files and workspaces, and requests deletion of provider-side files and sessions where they exist. | T |
| DATA-09 | Audit records are never deleted by the application; retention is configurable and defaults to indefinite. | T |
| DATA-10 | Evidence is immutable once written; corrections create a new evidence record linked to the old one. | T |
| DATA-11 | Traceability links are first-class records: requirement ↔ ADR ↔ task ↔ commit ↔ test case ↔ execution ↔ defect/finding ↔ document version ↔ release (D-48). | T |
| DATA-12 | Backup covers DB and artifact storage together, with a consistency procedure (DB dump time ≤ storage snapshot time). | D |

## 13. Release acceptance (for projects run on AI-SEP)

A project becomes READY\_FOR\_RELEASE only when every criterion below is met. The system evaluates each one and links its evidence (FR-RLS-002).

| ID | Criterion | Evidence the system checks |
| --- | --- | --- |
| REL-01 | Approved requirement baseline exists | Baseline record with approval |
| REL-02 | Approved architecture exists | Architecture artifact version with approval |
| REL-03 | All mandatory implementation tasks complete | Task states |
| REL-04 | Application builds successfully | Latest build evidence, exit code 0, on the release commit |
| REL-05 | Required automated tests executed | Executions on the release commit for every required suite |
| REL-06 | Mandatory functional tests passed | Latest execution status per mandatory case |
| REL-07 | Approved non-functional targets met | NFR test results vs baselined targets |
| REL-08 | Security assessment complete | Security scope, executed tools, report |
| REL-09 | No unresolved release-blocking vulnerabilities | No Critical/High findings open unless ACCEPTED\_RISK with approval |
| REL-10 | Defects resolved or formally accepted | No open defects except DEFERRED/ACCEPTED\_RISK with approval |
| REL-11 | Required documents generated | Document versions in `COMPLETE` status for the release commit |
| REL-12 | Requirement traceability complete or deviations recorded | Coverage computation; deviation records |
| REL-13 | Deployment instructions verified | A sandbox deployment executed from the generated instructions, with evidence |
| REL-14 | Source version and release artifacts recorded | Commit SHA, artifact hashes, manifest |
| REL-15 | Target scope covers all stages | No stage recorded `NOT_PERFORMED`; otherwise the project ends DELIVERED\_LIMITED\_SCOPE |

**Stage-complete statuses.** DEVELOPMENT\_COMPLETE needs REL-03 and REL-04. TESTING\_COMPLETE needs REL-05 to REL-07 plus testing-completion approval when required. SECURITY\_REVIEW\_COMPLETE needs REL-08 and REL-09. DOCUMENTATION\_COMPLETE needs REL-11. RELEASED needs READY\_FOR\_RELEASE plus final release approval.

### 13.1 Acceptance of AI-SEP v1 itself

AI-SEP v1 is accepted when: every M requirement in this SRS is implemented and verified per the RTM; the full test suite passes on a clean build; SEC-03 passes for all 32 capability combinations; integrations without credentials are reported `NOT_LIVE_VERIFIED` in the release notes rather than claimed; the Phase 7 deliverables exist; and no Critical/High vulnerability is unresolved.

## 14. Registers

### 14.1 Assumptions

| ID | Assumption | If false |
| --- | --- | --- |
| ASM-01 | A dedicated Linux execution host with Docker or Podman will be available for testing and production. | Sandbox, build, test, scan and parsing features cannot be verified or used. |
| ASM-02 | Anthropic API credentials, GitHub/GitLab test credentials and a Docker-capable host will be supplied for live verification (D-41). | Those integrations ship as `NOT_LIVE_VERIFIED`. |
| ASM-03 | The deployment host has outbound HTTPS to Anthropic, GitHub/GitLab and package registries. | AI and remote SCM features are unavailable; builds need an internal registry mirror. |
| ASM-04 | An organization-run reverse proxy or the JAR's own TLS config provides HTTPS. | Secure cookies and HSTS cannot be enforced. |
| ASM-05 | Single organization, ≤ 100 users, ≤ 50 active projects in v1. | Capacity targets and the single-node design need revisiting. |
| ASM-06 | Provider retention terms shown in the disclosure are maintained by the admin as provider terms change. | Disclosure could become inaccurate. |

### 14.2 Constraints

| ID | Constraint |
| --- | --- |
| CON-01 | Java 25. |
| CON-02 | Spring Boot 4.x, latest stable patch at implementation time (currently the 4.1 line). |
| CON-03 | PostgreSQL, a currently supported GA version, fixed at SDD time. |
| CON-04 | React + TypeScript frontend bundled into the JAR. |
| CON-05 | Modular monolith: one executable JAR, one external `application.yml`, one database; no business microservices. |
| CON-06 | Execution host and sandbox images are infrastructure, not separately deployed business services. |
| CON-07 | Flyway migrations; no destructive schema auto-generation. |
| CON-08 | Secrets only via environment variables or a secrets manager. |
| CON-09 | Direct Anthropic API is the only AI provider in v1. |
| CON-10 | Linux with systemd as the only deployment OS. |
| CON-11 | No AGPL/GPL libraries in the JAR. |
| CON-12 | English UI only. |
| CON-13 | No push to any external repository without the sponsor's explicit authorization (D-40). |
| CON-14 | Claude API usage follows current official documentation; Managed Agents endpoints are beta and require the documented beta header. |

### 14.3 Risks

| ID | Risk | Likelihood | Impact | Mitigation | Owner role |
| --- | --- | --- | --- | --- | --- |
| RSK-01 | Managed Agents beta API changes, or multi-agent stays in research preview | Medium | High | Provider abstraction; v1 agent loop on the Messages API (ISS-03); contract tests | Architect |
| RSK-02 | Anthropic Java SDK lacks coverage of a needed endpoint | Medium | Medium | Typed HTTP client against documented REST API | Senior Java Engineer |
| RSK-03 | Prompt injection through uploads or repository content | High | High | SEC-40–44; tool allow-lists; injection test corpus | Security Engineer |
| RSK-04 | Sandbox escape or abuse of the execution host | Low | Critical | FR-EXE-005, SEC-30–33; separate host; rootless Podman option | Security Engineer |
| RSK-05 | Indirect privilege escalation through orchestration or jobs | Medium | Critical | BR-04, SEC-03 exhaustive combination tests | QA Lead |
| RSK-06 | Scope size delays delivery | High | High | Phased modules with acceptance gates; status log | Technical Lead |
| RSK-07 | Live integrations unverifiable without credentials | High | Medium | Contract tests; `NOT_LIVE_VERIFIED` labelling; ASM-02 | QA Lead |
| RSK-08 | OCR and legacy-format extraction quality | Medium | Medium | Confidence flags; user correction of extracted text | Senior Java Engineer |
| RSK-09 | AI cost overrun in autonomous mode | Medium | Medium | Hard budgets; fix-loop cycle limit | Technical Lead |
| RSK-10 | Provider rate limits throttle concurrent sessions | Medium | Medium | Org-wide limiter; queueing; configurable concurrency | Architect |
| RSK-11 | Confidential data sent to the provider by mistake | Low | High | BR-50 check before every call; opt-in scopes; tests SEC-44 | Security Engineer |
| RSK-12 | Spring Boot minor-line support window (about 12 months) shorter than the product's life | High | Low | Planned minor upgrades; dependency update policy | Technical Lead |

### 14.4 Open issues

None. The 16 issues in section 3.2 were resolved at baseline approval on 2026-10-31.

## Appendix A. Requirements Traceability Matrix

This is the RTM at module level. The per-requirement RTM, with one row for each of the 361 requirement IDs in this SRS, is kept in the project folder as `docs/traceability/RTM.csv` and is extended at every phase. Design and test columns are filled in Phase 3 (SDD) and Phase 5 (implementation).

| Requirement group | Count | Source (master spec §) | Decisions | SDD element | Verification | Status |
| --- | --- | --- | --- | --- | --- | --- |
| FR-AUTH | 16 | 5 | D-17, D-18, D-19 | Phase 3 | T | Proposed |
| FR-USR | 12 | 4.1 | D-46 | Phase 3 | T | Proposed |
| FR-PRM | 6 | 4.3, 4.4 | D-47 | Phase 3 | T | Proposed |
| FR-PRJ | 12 | 17.3 | D-09, ISS-01, ISS-06 | Phase 3 | T | Proposed |
| FR-DOC | 13 | 8 | D-03, D-27, ISS-12 | Phase 3 | T | Proposed |
| FR-REQ | 16 | 9 | D-07, ISS-09, ISS-10 | Phase 3 | T | Proposed |
| FR-APR | 9 | 10.2 | D-21, D-20 | Phase 3 | T | Proposed |
| FR-AIG | 6 | 16 | D-02, ISS-02 | Phase 3 | T | Proposed |
| FR-AI | 20 | 16 | D-13, D-14, ISS-03 | Phase 3 | T | Proposed |
| FR-ORC | 16 | 6.1, 10, 19.2 | D-06, D-08, D-12, D-34, ISS-05 | Phase 3 | T | Proposed |
| FR-AGT | 11 | 6.2–6.6, 14.5 | D-10 | Phase 3 | T | Proposed |
| FR-SCM | 17 | 11 | D-15, D-16, ISS-13, ISS-16 | Phase 3 | T | Proposed |
| FR-EXE | 15 | 12 | D-01, D-03, D-04, D-05, D-22, ISS-04 | Phase 3 | T | Proposed |
| FR-TST | 15 | 14.1, 14.2, 14.5 | D-23, ISS-11 | Phase 3 | T | Proposed |
| FR-DEF | 7 | 14.4 | — | Phase 3 | T | Proposed |
| FR-SCN | 9 | 6.5, 14.3 | D-03, D-24 | Phase 3 | T | Proposed |
| FR-DGN | 11 | 15 | D-29 | Phase 3 | T | Proposed |
| FR-RLS | 5 | 20 | D-24, ISS-05 | Phase 3 | T | Proposed |
| FR-DSH | 4 | 17 | D-33 | Phase 3 | D/T | Proposed |
| FR-AUD | 5 | 4.4, 19.4 | D-30 | Phase 3 | T | Proposed |
| FR-AIU | 7 | 16, 19.1 | D-25, D-26, ISS-14 | Phase 3 | T | Proposed |
| FR-CFG | 5 | 3.1 | D-39 | Phase 3 | T/I | Proposed |
| NFR | 27 | 19 | D-12, D-36, D-37 | Phase 3 | T/D/I | Proposed |
| SEC | 31 | 5, 11.5, 12, 21 | D-35, D-47, D-48 | Phase 3 | T/I | Proposed |
| ERR | 14 | 19.2 | — | Phase 3 | T | Proposed |
| BR | 25 | 4, 10, 14.5, 20 | D-06–D-10, D-20, D-24 | Phase 3 | T | Proposed |
| DATA | 12 | 18 | D-28, D-30, ISS-15 | Phase 3 | T/I/D | Proposed |
| REL | 15 | 20 | D-24, ISS-05 | Phase 3 | T | Proposed |

**Coverage of the master specification.** Every numbered section of the master spec (§3–§21) maps to at least one requirement group above. Sections §22–§24 (process, coding standards, final expectation) are process constraints. They are verified by inspection at each phase gate, not by product tests.

## Appendix B. Decision log

All decisions were taken by the project sponsor on 2026-10-31 in response to the Phase 1 questionnaire. D-01–D-41 map to Q1–Q41. D-42–D-51 are the mandatory clarifications; the original clarification number is shown in brackets.

| ID | Decision |
| --- | --- |
| D-01 | Configurable execution architecture; self-hosted Docker/Podman is the v1 default; abstraction for Anthropic-managed or remote environments later. |
| D-02 | Cloud AI processing by admin-controlled, project-level opt-in with disclosure of data sent, retention limits and risks; no transmission without approval. |
| D-03 | ZAP, Trivy, Dependency-Check and other tools in isolated execution images; SonarQube and ClamAV optional; Tesseract in the document-processing environment. |
| D-04 | Dedicated Linux execution host with Docker/Podman; no untrusted code on the application server. |
| D-05 | Generated apps deployed only to isolated test environments; production deployment out of v1 scope. |
| D-06 | Pre-flight permission check, unavailable stages identified, limited-scope execution allowed, pause when a mandatory stage cannot complete; never bypass or over-claim. |
| D-07 | Built-in Requirements Analyst for all authenticated users, granting no other capability. |
| D-08 | Orchestrator available to all users, invoking only the requester's capabilities; enforced on every direct and indirect invocation. |
| D-09 | Project roles Owner, Contributor, Viewer; ADMIN/USER unchanged; membership grants no capability; approval authority, admin intervention and ownership transfer defined. |
| D-10 | Tester-only users build and run supplied code in a sandbox with read-only source; no modification or commit. |
| D-11 | Linux with systemd. |
| D-12 | 100 users, 50 active projects, 10 concurrent agent sessions, 4 concurrent builds; configurable. |
| D-13 | Admin-managed approved model list; no hardcoded model identifiers; verify against current docs. |
| D-14 | Direct Anthropic API in v1, behind a provider abstraction. |
| D-15 | GitHub App preferred, fine-grained PAT fallback; GitHub Enterprise extensible. |
| D-16 | GitLab.com and self-managed GitLab. |
| D-17 | Admin-initiated password reset; self-service email reset when SMTP is configured. |
| D-18 | Optional TOTP MFA in v1 with admin enforcement. |
| D-19 | SSO/OIDC/SAML/LDAP out of v1 scope; extension points kept. |
| D-20 | Destructive operations: protected-branch operations, force push, branch deletion, artifact deletion, external deployments, scans of non-sandbox targets; explicit authorization required. |
| D-21 | Six approval checkpoints; admin configures mandatory ones. |
| D-22 | v1 languages: Java (Maven, Gradle), JS/TS (npm, pnpm), Python (pip); extensible images. |
| D-23 | Playwright for E2E; k6 or Gatling for performance. |
| D-24 | Unresolved Critical/High vulnerabilities block release unless formally risk-accepted with justification and audit. |
| D-25 | Per-user and per-project monthly AI budgets with hard limits and configurable warnings. |
| D-26 | Cost from actual API usage and an admin-maintained pricing table. |
| D-27 | 50 MB per file, 500 MB per project, configurable. |
| D-28 | Local filesystem storage behind an abstraction; S3 adapter later. |
| D-29 | DOCX templates for DOCX/PDF; Markdown/HTML templates for other formats. |
| D-30 | Append-only audit, restricted DB privileges, hash-chain verification. |
| D-31 | PostgreSQL, currently supported GA version verified at implementation. |
| D-32 | React, TypeScript, Vite, Material UI or Mantine, TanStack Query, Vitest, Playwright. |
| D-33 | Server-Sent Events for real-time progress. |
| D-34 | Database-backed job queue, no external broker in v1. |
| D-35 | AES-256-GCM for stored credentials; keys from environment or secrets manager. |
| D-36 | English UI; WCAG 2.1 AA. |
| D-37 | Latest Chrome, Edge, Firefox, Safari. |
| D-38 | Single-organization installation; no multi-tenancy. |
| D-39 | Proprietary licence; legal owner name configurable/placeholder. |
| D-40 | Deliver as Git repository or archive; no external push without explicit authorization. |
| D-41 | Contract tests first; live verification when credentials and a Docker host are configured; no secrets in code, prompts, logs or docs. |
| D-42 | \[3\] Requirements Analyst is a restricted built-in capability, not a bypass. |
| D-43 | \[4\] Orchestrator never escalates through delegation, retries, background jobs or indirect tool calls. |
| D-44 | \[6\] Modular monolith: one JAR, one external `application.yml`, one PostgreSQL database. |
| D-45 | \[10\] Implementation status, decision log, risk register and RTM maintained throughout. |
| D-46 | \[1\] Exactly two application user types, ADMIN and USER; project roles are separate. |
| D-47 | \[2\] Agent permissions independently configurable per user, enforced server-side. |
| D-48 | \[8\] Full traceability across requirements, architecture, tasks, commits, tests, executions, defects, findings, releases. |
| D-49 | \[7\] Execution tools and sandbox infrastructure never become business microservices. |
| D-50 | \[5\] Tester and Security Tester use isolated, read-only source unless a separately authorized capability permits modification. |
| D-51 | \[9\] No integration, build, test or scan reported successful without execution evidence. |
| D-52 | (Phase 2) Project files kept in the project folder (docs, source, tracking files). |
