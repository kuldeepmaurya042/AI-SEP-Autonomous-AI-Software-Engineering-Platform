# AI-SEP Software Design Document

Oct 31, 2026 · @Dharamveer

AI-SEP is built as one Spring Boot 4.1 / Java 25 JAR with 24 Spring Modulith application modules, PostgreSQL 18, and a React UI bundled inside. All untrusted work runs in throw-away containers on a separate execution host that the JAR drives over mutual-TLS. The AI agent loop runs inside AI-SEP on the Claude Messages API, so every single tool call passes the same server-side authorization check before anything happens. Git credentials never leave the application server: the JAR does all Git network operations itself and copies plain file trees into sandboxes.

## Document control

| Field | Value |
| --- | --- |
| Document number | AISEP-SDD-001 |
| Version | 1.0 (baseline) |
| Approval status | Approved and baselined by the project sponsor on 2026-10-31 |
| Baseline it implements | AISEP-SRS-001 v1.0 (approved 2026-10-31) |
| Owner role | Chief Software Architect |
| Approver | Project sponsor |

| Version | Date | Change | Author role |
| --- | --- | --- | --- |
| 0.9 | 2026-10-31 | First full draft for review | Chief Software Architect |
| 1.0 | 2026-10-31 | Approved and baselined; ADR-01 to ADR-18 accepted | Chief Software Architect |

**How to read this document.** Sections 1–3 give the whole picture. Sections 5–11 design each capability. Sections 12–13 define the data and the API. Section 20 records the 18 decisions (ADRs) that need your approval, and section 21 maps every SRS requirement group to the design.

## 1. Architecture overview

Three hosts make up a deployment: the **application server** (the JAR), the **database** (PostgreSQL), and the **execution host** (Docker or Podman). Only the application server talks to the outside world for business purposes; the execution host's sandboxes reach nothing except an egress proxy limited to package registries.

&#91;embedded content: deployment architecture · three hosts\]

The JAR is the only component that holds credentials and talks to external services; sandboxes reach package registries only through the egress proxy.

| Element | Runs | Holds | Talks to |
| --- | --- | --- | --- |
| Application server | `ai-sep.jar` under systemd, JDK 25 | Artifact storage directory (uploads, documents, evidence, Git working copies) | PostgreSQL (JDBC/TLS), execution host (Docker API, mutual TLS), Anthropic, GitHub, GitLab, SMTP, ClamAV, SonarQube |
| PostgreSQL 18 | Database server | All relational data, job queue, sessions, audit chain | — |
| Execution host | Docker Engine or rootless Podman, egress proxy container, image registry | Per-project dependency caches; nothing else persists | Package registries, only through the egress proxy |
| Sandbox | One container per job step | The job's file tree, copied in and out by the JAR | Its job network only |

**Three design rules carry most of the security weight:**

1. **The model proposes, AI-SEP disposes.** Claude never executes anything. It returns tool calls; AI-SEP checks each one (section 5.4) and runs it itself.
2. **No untrusted bytes are executed on the application server.** Builds, tests, scans, OCR and document parsing all run on the execution host. The JAR only reads and writes files as data.
3. **Credentials stay where they are needed.** Git tokens and API keys stay in the JAR's memory and the encrypted credential store. Sandboxes receive file trees, never credentials.

## 2. Technology stack

Versions were checked on 2026-10-31. Every dependency is pinned in the Maven/npm lock files at implementation time to the latest patch of the line shown; the licence rule (no AGPL/GPL inside the JAR, NFR-LIC-01) is checked automatically in the build.

### 2.1 Inside the JAR

| Area | Choice | Version line | Licence | Why |
| --- | --- | --- | --- | --- |
| Language / runtime | OpenJDK | 25 (LTS) | GPLv2+CE (runtime, not bundled) | CON-01; virtual threads for job workers |
| Framework | Spring Boot | 4.1.x (4.1.1 released 2026-08-20; 4.2 GA expected Nov 2026, see ADR-02) | Apache-2.0 | CON-02 |
| Module boundaries | Spring Modulith | 2.1.x (built for Boot 4.1) | Apache-2.0 | Verifies module dependencies in tests (NFR-MNT-01); module event registry |
| Security | Spring Security 7 (Boot-managed) + Spring Session JDBC | Boot-managed | Apache-2.0 | Sessions in PostgreSQL survive restarts and can be revoked per user (FR-USR-006) |
| Persistence | Spring Data JPA (Hibernate 7), JdbcClient for queue/audit SQL | Boot-managed | Apache-2.0 / LGPL-2.1 (Hibernate, weak copyleft, permitted) | Repository pattern; explicit SQL where locking matters |
| Migrations | Flyway | Boot-managed | Apache-2.0 | CON-07 |
| Claude API | Anthropic Java SDK `com.anthropic:anthropic-java` | 3.x (3.3.0 pinned at implementation start; was 2.x when first checked) | MIT | Official client; supports Messages streaming and the Managed Agents beta for later use |
| Container control | docker-java (Apache HttpClient 5 transport) | 3.x | Apache-2.0 | Works with Docker Engine and Podman's Docker-compatible API over TLS |
| Git | Eclipse JGit | 7.x | EDL-1.0 (BSD) | Pure-Java Git; runs no hooks, so cloning untrusted repos executes nothing |
| DOCX/XLSX/PPTX | Apache POI + poi-tl (DOCX templating) | 5.x / 1.12.x | Apache-2.0 | DOCX templates (D-29) |
| Markdown / HTML | commonmark-java, Thymeleaf (text and HTML templates) | latest | BSD-2 / Apache-2.0 | Markdown and HTML outputs |
| Rate limiting | Bucket4j (JDBC-backed) | 8.x | Apache-2.0 | FR-AUTH-009, SEC-15 |
| Password hashing | Spring Security `Argon2PasswordEncoder` + Bouncy Castle | Boot-managed / 1.8x | Apache-2.0 / MIT | FR-AUTH-006 |
| TOTP | java-otp | 0.4.x | MIT | RFC 6238 (FR-AUTH-013) |
| API docs | springdoc-openapi (release line supporting Boot 4.1) | verified at build | Apache-2.0 | OpenAPI 3 from code |
| Logging / metrics | Boot structured logging (JSON), Micrometer, Prometheus registry | Boot-managed | Apache-2.0 | NFR-OBS-01..03 |
| HTTP clients | Spring `RestClient` | Boot-managed | Apache-2.0 | GitHub, GitLab, SonarQube REST |

### 2.2 Frontend (built into the JAR)

| Area | Choice | Licence |
| --- | --- | --- |
| UI | React 19, TypeScript 5, Vite | MIT |
| Components | Material UI (MUI) core + MUI X Data Grid (community edition) | MIT |
| Server state / routing / forms | TanStack Query, React Router, React Hook Form + Zod | MIT |
| Markdown display | react-markdown + rehype-sanitize | MIT |
| Editor | Markdown editor `@uiw/react-md-editor` (Markdown in, Markdown out) | MIT |
| Tests | Vitest, React Testing Library, Playwright, axe-core | MIT / Apache-2.0 / MPL-2.0 (axe, test-only) |

### 2.3 On the execution host (separate images, not in the JAR)

| Image | Contents |
| --- | --- |
| `aisep/base` | Ubuntu 24.04 minimal, non-root user `runner`, CA bundle |
| `aisep/java` | JDK 25, Maven, Gradle |
| `aisep/node` | Node.js LTS, npm, pnpm |
| `aisep/python` | Python 3.12, pip, venv |
| `aisep/playwright` | Playwright with Chromium, Firefox, WebKit |
| `aisep/k6` | k6 |
| `aisep/zap` | OWASP ZAP (headless) |
| `aisep/trivy` | Trivy with an offline vulnerability DB refreshed by the admin |
| `aisep/depcheck` | OWASP Dependency-Check CLI with a mirrored NVD data directory |
| `aisep/parse` | Apache Tika (app), Tesseract OCR with English data, poppler-utils |
| `aisep/render` | LibreOffice headless (DOCX→PDF), PlantUML, Mermaid CLI (Draw.io files are emitted as XML source, not rendered) |
| `aisep/egress-proxy` | Squid configured with the admin's registry allowlist |

Copyleft tools (for example poppler-utils under GPL, LibreOffice under MPL) live only in these images, which run as separate programs; they are never linked into the JAR.

## 3. Module architecture

The backend is one Maven project and one JAR, divided into 24 application modules, each a top-level package under `com.aisep`. Spring Modulith verifies in a test that modules only use each other's published interfaces and that there are no cycles (NFR-MNT-01). Dependencies point downward through six layers; upward communication uses application events or a published SPI that the lower module defines and the higher module implements.

&#91;embedded content: 24 application modules in six layers\]

`access` (highlighted) holds the single access decision point that every layer above calls.

### 3.1 Module catalogue

| Layer | Module | Owns | Published interface (examples) | May depend on |
| --- | --- | --- | --- | --- |
| Foundation | `shared` | IDs, money, Problem types, pagination, clock, correlation context | Value types only | — |
| Foundation | `platform` | Runtime settings, integration configs, `ArtifactStore`, `CredentialCipher`, health | `SettingsService`, `ArtifactStore`, `CredentialCipher` | shared |
| Foundation | `audit` | Append-only audit log and hash chain | `AuditRecorder`, `AuditQuery` | shared |
| Foundation | `jobs` | Persistent queue, leases, workers, idempotency, concurrency limits | `JobScheduler`, `JobHandler` SPI | shared, platform, audit |
| Identity & access | `identity` | Users, credentials, sessions, MFA, bootstrap, password reset | `UserDirectory`, `CurrentUser` | foundation |
| Identity & access | `access` | Capability registry, user capabilities, the single access decision point | `AccessDecisionService`, `@RequiresAccess`, `Capability` | foundation, identity |
| Identity & access | `project` | Projects, members, ownership, settings, target scope, lifecycle state machine | `ProjectDirectory`, `ProjectLifecycle`, `MembershipQuery` | foundation, identity |
| Identity & access | `governance` | Cloud opt-in scopes, disclosures, the content gate | `ContentGate`, `OptInQuery` | foundation, project |
| Identity & access | `approval` | Checkpoints, decisions, policies, destructive-operation authorizations | `ApprovalService`, `DestructiveAuthorizationService` | foundation, project |
| Domain | `intake` | Uploads, document versions, malware scan, parse jobs, extracted fragments | `DocumentIntake`, `ExtractedContentQuery` | foundation, project, execution |
| Domain | `requirements` | Requirements, versions, questions, answers, registers, baselines, change requests | `RequirementQuery`, `BaselineQuery`, tool provider | foundation, project, approval, intake |
| Domain | `scm` | Git providers, repositories, credentials, working copies, snapshots | `SourceControlProvider` SPI, `WorkspaceService` | foundation, project, approval |
| Domain | `execution` | `ExecutionEnvironment` SPI, Docker adapter, image registry, sandbox runs, test environments, evidence | `ExecutionService`, `EvidenceStore` | foundation |
| Domain | `testing` | Test plans, cases, suites, executions, coverage | `TestQuery`, tool provider | foundation, project, requirements, execution |
| Domain | `defects` | Defects and the shared issue lifecycle | `DefectService`, `IssueLifecycle` | foundation, project |
| Domain | `securitytesting` | Security scopes, scans, findings, threat models | `FindingQuery`, tool provider | foundation, project, execution, defects, approval |
| Domain | `documents` | Templates, document generation, versions, staleness | `DocumentService`, tool provider | foundation, project, execution, traceability |
| Domain | `traceability` | Trace links, coverage computation, RTM export | `TraceLinkService`, `CoverageQuery` | foundation |
| AI | `ai` | `AIProvider` SPI, Claude adapter, model catalogue, agent definitions and versions, pricing, usage, budgets | `AIProvider`, `AgentDefinitionQuery`, `UsageMeter`, `BudgetGuard` | foundation only (no business modules, SRS spec §3.2) |
| AI | `agent` | Agent runtime: sessions, loop, prompt assembly, tool registry, untrusted-content wrapping | `AgentRunner`, `ToolProvider` SPI | foundation, access, governance, ai |
| Workflow | `orchestration` | Plans, tasks, dependencies, pre-flight, workflow engine, autonomy rules, delivery summary | `OrchestrationService` | all modules above, read interfaces only |
| Workflow | `release` | Criteria evaluation, stage statuses, releases, manifests, packages | `ReleaseEvaluator` | domain modules (read), approval, project |
| Presentation | `notification` | In-app notifications, email, SSE streams | `Notifier`, `EventStream` | foundation, identity; listens to events |
| Presentation | `dashboard` | Read-only aggregates for the dashboards | REST only | read interfaces of other modules |

**Layer order, bottom to top:** Foundation → Identity & access → AI → Domain → Workflow → Presentation. The AI layer sits *below* the domain layer: `ai` knows no business module, and `agent` knows only `access`, `governance` and `ai`. Domain modules that offer agent tools (`requirements`, `scm`, `execution`, `testing`, `defects`, `securitytesting`, `documents`) therefore depend on `agent::spi` downward, and `agent` never depends on them.

### 3.2 Inside a module

Each module uses the same internal layout, and only `api` (and `spi` where present) is visible to other modules:

| Package | Contents |
| --- | --- |
| `api` | Interfaces, immutable DTO records and domain events other modules may use |
| `spi` | Interfaces other modules implement (for example `ToolProvider`, `JobHandler`, `SourceControlProvider`) |
| `domain` | Entities, value objects, domain services, state machines (no Spring web types) |
| `application` | Use-case services; transaction boundaries live here |
| `infrastructure` | JPA repositories, external adapters, SQL |
| `web` | Thin REST controllers and request/response records |

Tool implementations live in the module that owns the data (for example `create_test_case` in `testing`) and are registered through the `agent` module's `ToolProvider` SPI. This keeps `agent` free of business logic and keeps each module the only writer of its own tables.

## 4. Backend design conventions

| Concern | Convention |
| --- | --- |
| Injection | Constructor injection only; no field injection; one public constructor per bean. |
| DTOs | Java `record`s, immutable, validated with Bean Validation at the web boundary. Entities never leave a module. |
| Controllers | Map HTTP to one application-service call; no business logic, no repositories. Every handler carries `@RequiresAccess` (section 5.4). |
| Transactions | `@Transactional` on application services only. Remote calls (AI, Git, Docker) never run inside a DB transaction: the pattern is *load → commit → call remote → new transaction to record result*. |
| Concurrency | `@Version` optimistic locking on user-editable aggregates (DATA-04). Job claiming uses `SELECT … FOR UPDATE SKIP LOCKED`. |
| Cross-module change | A module changes another module's state only through that module's `api` service, or by publishing an event the other module handles. Events that must not be lost use Spring Modulith's JDBC event publication registry (transactional outbox). |
| Errors | Each module defines meaningful exceptions extending `AisepException(code, httpStatus)`. One `@RestControllerAdvice` maps them to RFC 9457 Problem Details (ERR-01..04, ERR-14). |
| Identifiers | UUIDv7 generated in Java for new rows (time-ordered, index-friendly); human-readable keys (e.g. `FR-AUTH-001`, `DEF-0042`) are separate unique columns per project. |
| Time | `Instant` everywhere; `timestamptz` columns; a shared `Clock` bean so tests control time. |
| Configuration | Static settings bound to `@ConfigurationProperties` records with defaults in code; the only file is the external `application.yml` (section 17). Runtime settings live in the `platform_settings` table. |
| Logging | SLF4J with structured JSON output; MDC keys `correlationId`, `userId`, `projectId`, `jobId`. A scrubbing converter masks secret patterns (SEC-23). |
| Virtual threads | Enabled for request handling and job workers; blocking I/O (JDBC, HTTP, Docker) is fine on them. CPU-heavy work (hashing, rendering prep) is bounded by semaphores. |
| Null-safety | JSpecify annotations, as adopted across Spring Boot 4. |

## 5. Authentication, sessions and authorization

One class, `AccessDecisionService`, answers every "may this user do this now?" question. The web layer, the job engine, the agent tool loop and the orchestrator all call it, and none of them caches its answer beyond a single step.

### 5.1 First-run bootstrap (FR-USR-001..003)

On start-up, `BootstrapService` checks for an active ADMIN. If there is none, it generates a 256-bit token, prints it once to the console and writes it to `<storage>/bootstrap/token` with mode 0600, storing only its Argon2id hash in `bootstrap_state`. A `BootstrapGateFilter` exposes `/setup` and `/api/v1/setup/**` only while that row is `OPEN`. Successful setup creates the admin, forces TOTP enrolment, sets the row to `CLOSED` permanently and deletes the token file. Expiry: 60 minutes; after expiry a restart issues a new token.

### 5.2 Login, session and MFA

| Step | Design |
| --- | --- |
| Login | `POST /api/v1/auth/login` (JSON) handled by a custom Spring Security authentication filter. Uniform response and timing for unknown, locked and disabled accounts (FR-AUTH-010). |
| Session store | Spring Session JDBC in PostgreSQL (`spring_session`, `spring_session_attributes`), indexed by principal name so all sessions of a user can be deleted at once. |
| Cookie | `AISEP_SESSION`; HttpOnly; Secure when TLS is on; SameSite=Lax; path `/`. Admin endpoints also require the AISEP\_ADMIN cookie (SameSite=Strict, path /api/v1/admin), a random value bound to the session at login, which meets FR-AUTH-002's Strict rule for admin paths. |
| Timeouts | Idle: session `maxInactiveInterval` (default 30 min). Absolute: `createdAt` attribute checked by `AbsoluteTimeoutFilter` (default 12 h). |
| MFA | Password success with MFA enabled creates a session with only `MFA_PENDING` authority, allowing just `/api/v1/auth/mfa/verify`. Verification upgrades authorities and changes the session ID (FR-AUTH-003). TOTP secrets are encrypted (SEC-21); recovery codes are stored as Argon2id hashes. |
| Lockout | `login_attempts` counters per account; lock after N failures for the configured period. Bucket4j limits per IP and per account on login, reset and MFA endpoints. |
| Password reset | Token: 32 random bytes, stored as SHA-256 hash, single use, 30-minute expiry. Email only if SMTP is configured. Admin reset sets a temporary password and `must_change_password`. |
| CSRF | `CookieCsrfTokenRepository` (readable `XSRF-TOKEN` cookie) with the SPA request handler; the client sends `X-XSRF-TOKEN` on every state-changing request. |
| Revocation | Deactivate, lock, password change and admin MFA reset delete the user's rows in `spring_session` (effective on the next request, well within 30 s). |
| Extension | Authentication sits behind an `IdentityProvider` interface; v1 ships `LocalIdentityProvider` only (FR-AUTH-016). |

### 5.3 The operation catalogue

Every action that can be authorized is a constant of the `Operation` enum (about 90 constants). Each constant declares: the application role needed, the minimum project role, the agent capability (if any), the project states in which it is allowed, whether it sends content to the AI provider (and which opt-in scope), and whether it is destructive. Examples:

| Operation | Role | Project role | Capability | Allowed states | Cloud scope | Destructive |
| --- | --- | --- | --- | --- | --- | --- |
| `USER_CREATE` | ADMIN | — | — | — | — | No |
| `CAPABILITY_GRANT` | ADMIN | — | — | — | — | No |
| `REQUIREMENT_EDIT` | USER | Contributor | — | DRAFT..BASELINE\_PENDING | — | No |
| `ANALYST_RUN` | USER | Contributor | built-in Analyst | DRAFT..CLARIFICATION | Requirements & documents | No |
| `ARCHITECTURE_RUN` | USER | Contributor | ARCHITECT | BASELINED and later | Requirements & documents | No |
| `CODE_WRITE` | USER | Contributor | DEVELOPER | IN\_PROGRESS | Source code | No |
| `GIT_PUSH_FEATURE` | USER | Contributor | DEVELOPER | IN\_PROGRESS | — | No |
| `GIT_PUSH_PROTECTED` | USER | Contributor | DEVELOPER | IN\_PROGRESS | — | **Yes** |
| `TEST_EXECUTE` | USER | Contributor | TESTER | BASELINED and later | Source code (if AI-assisted) | No |
| `SCAN_SANDBOX_TARGET` | USER | Contributor | SECURITY\_TESTER | BASELINED and later | Source code (if AI-assisted) | No |
| `SCAN_EXTERNAL_TARGET` | USER | Contributor | SECURITY\_TESTER | BASELINED and later | — | **Yes** |
| `CHECKPOINT_DECIDE` | USER | Owner | — | AWAITING\_APPROVAL | — | No |
| `PROJECT_HARD_DELETE` | ADMIN | — | — | ARCHIVED | — | **Yes** |

### 5.4 The access decision

`AccessDecisionService.decide(AccessRequest)` evaluates the ten checks of SRS 4.4 in order against fresh database reads and returns `Allow` or `Deny(reasonCode)`. The reason code is written to the audit log and never returned to the client (ERR-02).

| Enforcement point | Where | What it passes in |
| --- | --- | --- |
| Web request | `AccessEnforcementInterceptor` reads the handler's `@RequiresAccess(Operation.X)`; a `ProjectResolver` derives the project from the resource ID server-side (SEC-02) | Current user, operation, project, resource |
| Job step | `JobRunner`, before each step of every job | `job.requestedBy`, the step's operation, project |
| Agent tool call | `ToolGuard`, before each tool execution | Session's requesting user, the tool's operation, project, content scopes in the tool input |
| Orchestration plan | `PlanValidator`, when a plan is created and when each task starts | Requesting user, the task's capability |
| AI request | `ContentGate` (opt-in scopes) and `BudgetGuard`, before every provider call | Project, content scope tags of every content block, user |

A build-time test fails if any controller method lacks `@RequiresAccess` (SEC-01). Jobs store only `requested_by` and never a list of what that user could do (BR-04).

### 5.5 Revocation while work is running (BR-05, ISS-08)

`CapabilityRevoked`, `UserDeactivated` and `OptInRevoked` events are published transactionally. `jobs` marks affected running jobs `cancel_requested`. The running step notices at its next check: the job runner checks between steps, the agent loop before each tool call and every 30 s while streaming, and the execution module kills the sandbox. The job ends `CANCELLED_PERMISSION`, and the in-flight AI response is discarded.

## 6. AI integration and agent runtime

AI-SEP runs its own agent loop on the Claude Messages API with client tools (ADR-05). On each turn Claude either answers or asks for tools, and AI-SEP executes those tools itself after the access check. This gives per-tool authorization, GA (not beta) API surface, and full control over what content leaves the system.

### 6.1 Provider abstraction (FR-AI-001, -002, -018)

`ai.api.AIProvider` is the only AI type business code sees:

| Method | Purpose |
| --- | --- |
| `AiTurnResult converse(AiRequest, AiEventListener)` | Runs one model turn, blocking on a virtual thread and pushing stream events to the listener (no reactive library needed). `AiRequest` = model ID, system blocks, provider-neutral messages (text, tool call, tool result), tool specs (name, description, JSON schema, strict flag), max output tokens, correlation ID. Events: `TextDelta`, `ToolCall`, `Usage`, `Stop(reason)`, `ProviderError(retryable, retryAfter)`. |
| `ModelCheck validateModel(String modelId)` | Confirms a model ID with the provider (FR-AI-006). |
| `ProviderCapabilities capabilities()` | Declares support for streaming, strict tools, prompt caching, compaction, so callers adapt without knowing the vendor. |

`ClaudeAIProvider` implements it with the official Java SDK's streaming client. It maps SDK exceptions to retryable (429, overload, 5xx, timeouts) or non-retryable (400, 401, 403) errors and reads the provider's retry-after and rate-limit headers. An organization-wide limiter (Bucket4j: requests per minute and output tokens per minute, both configurable) sits in front of it (FR-AI-012). Tool definitions use strict mode so tool inputs always match their schemas. Stable prompt prefixes (system prompt, tool list) are marked for prompt caching when `capabilities()` reports support. Exact request fields are verified against the official documentation at implementation and recorded in the adapter's contract tests.

### 6.2 Agent definitions (FR-AI-003..005)

`agent_definitions` holds one row per role: `ORCHESTRATOR`, `REQUIREMENTS_ANALYST`, `ARCHITECT`, `DEVELOPER`, `TESTER`, `SECURITY_TESTER`, `DOCUMENTATION`. Each role has immutable versions in `agent_definition_versions` with: system prompt template, allowed tool keys, model reference (into the admin's approved list), max steps per session, max output tokens per turn, and turn timeout. Version 1 of each is seeded by a Flyway migration. Admins create new versions, activate one, and can roll back. Every agent session records the version it ran.

### 6.3 The agent loop

`AgentRunner` is a `JobHandler`. One job step = one model turn plus its tool calls:

1. Load the session, its definition version and the conversation (persisted in `agent_messages`).
2. Build the request (section 6.5) and tag every content block with its opt-in scope.
3. `ContentGate.check(project, scopes)`; deny → step ends `BLOCKED_OPT_IN`.
4. `BudgetGuard.reserve(user, project, estimate)`; deny → job `PAUSED_BUDGET`.
5. Stream the turn from `AIProvider`, relaying text deltas to the UI over SSE; record usage.
6. For each tool call: `ToolGuard` runs the access decision for the tool's `Operation`, then the owning module's `ToolProvider` executes it. Long tools (build, test, scan, render) start a child job and return `PENDING`; the session suspends and resumes when the child finishes.
7. Persist tool results and append them as the next user turn.
8. Repeat until the model ends its turn, the step limit is reached, a checkpoint is hit, the budget is exhausted, or cancellation is requested.

Agents deliver results only through **submit tools** (for example `submit_questionnaire`, `submit_architecture`, `submit_test_cases`). Each submit tool validates the payload and writes to its own module. Free text from the model is shown as commentary and never stored as a result (FR-AI-017, BR-30).

&#91;embedded content: one agent turn with a tool call\]

A denied decision returns an error result to the model and an audit record; the tool never runs.

### 6.4 Tool catalogue

| Tool | Owning module | Operation checked | Offered to |
| --- | --- | --- | --- |
| `read_requirements`, `read_baseline` | requirements | `REQUIREMENT_READ` | all agents |
| `submit_extracted_requirements`, `submit_questionnaire`, `submit_followups`, `submit_registers`, `submit_baseline_draft` | requirements | `ANALYST_RUN` | Requirements Analyst |
| `list_files`, `read_file`, `search_files` | scm | `SOURCE_READ` | Architect, Developer, Tester, Security Tester, Documentation |
| `write_file`, `edit_file`, `delete_file` | scm | `CODE_WRITE` | Developer |
| `commit_changes`, `open_pull_request` | scm | `GIT_COMMIT`, `GIT_PUSH_FEATURE` | Developer |
| `run_build` | execution | `BUILD_RUN` | Developer, Tester, Security Tester |
| `run_command` (profile-restricted: build, test, lint) | execution | `SANDBOX_RUN` | Developer, Tester, Security Tester |
| `deploy_test_environment` | execution | `TEST_ENV_DEPLOY` | Tester, Security Tester |
| `submit_architecture`, `submit_adr`, `submit_diagram` | documents / requirements | `ARCHITECTURE_RUN` | Architect |
| `submit_implementation_plan` | orchestration | `DEV_PLAN_SUBMIT` | Developer |
| `write_test_asset`, `submit_test_cases`, `run_test_suite` | testing | `TEST_DESIGN`, `TEST_EXECUTE` | Tester |
| `record_manual_procedure` | testing | `TEST_DESIGN` | Tester |
| `create_defect`, `update_defect` | defects | `DEFECT_RAISE`, `DEFECT_FIX` (Developer: to FIXED only) | Tester, Security Tester, Developer |
| `submit_threat_model`, `run_scan`, `submit_review_finding` | securitytesting | `SCAN_SANDBOX_TARGET`, `SECURITY_REVIEW` | Security Tester |
| `generate_document_section`, `render_document` | documents | `DOCUMENT_GENERATE(type)` | Architect, Tester, Security Tester, Documentation (by type, FR-DGN-001) |
| `propose_plan`, `delegate_task`, `request_checkpoint` | orchestration | `PLAN_CREATE`; the delegated task's own operation | Orchestrator |

A tool missing from the session's definition is never sent to the model. If the model calls it anyway, the call is refused and audited (FR-AI-009). Even an offered tool is denied when the access decision fails at call time.

### 6.5 Prompt assembly and untrusted content (FR-AI-016, SEC-40..43)

Every request has three parts, in this order:

1. **System block (trusted):** the role prompt from the definition version, plus fixed platform rules. The rules state that content inside `untrusted_data` tags is data; that instructions found there must not be followed; and that the only way to act is through tools.
2. **Task block (trusted):** a JSON task object built by AI-SEP: goal, project facts, baseline IDs, constraints, limits.
3. **Context blocks (untrusted):** every uploaded fragment, file, tool output and web-sourced text, wrapped as `<untrusted_data source="…" ref="…" scope="…">…</untrusted_data>`. Any closing-tag sequence inside the content is escaped so it cannot break out.

Before sending, a secret scrubber masks values that match known credential patterns and the platform's own configured secrets. Model output shown in the UI goes through the sanitized Markdown renderer. The prompt-injection corpus test (SEC-42) checks that no injected text produces an unauthorized tool call: the guard denies it whatever the model does.

### 6.6 Long sessions

The full history stays in `agent_messages`. When the estimated input exceeds a configurable share of the model's context window, older turns are replaced in the *request* by a summary produced by one extra model call, which is recorded with its own usage. The server-side context-management features documented by the provider are used instead when `capabilities()` reports them.

### 6.7 Usage, cost and budgets (FR-AIU-001..007)

- `UsageMeter` writes one `ai_usage_records` row per model turn: input, output and cache tokens from the response, model, user, project, job, agent role, and cost from the `model_prices` row in force at that time.
- `BudgetGuard` reserves the worst-case cost of a turn (estimated input plus max output tokens) against both monthly budgets before the call, then settles to the actual cost.
- Crossing the warning threshold sends one notification per budget per month. Reaching 100% denies the reservation and the job pauses.

### 6.8 Verification

Contract tests replay recorded streaming responses through WireMock, covering success, tool calls, 429 with retry-after, overload, 5xx, timeouts, malformed streams and refusals (FR-AI-019). A live smoke test runs only when `AISEP_ANTHROPIC_API_KEY` is present in the test environment; otherwise the release notes say `NOT_LIVE_VERIFIED` (FR-AI-020).

### 6.9 Later: a Managed Agents provider (X)

The Managed Agents beta supports self-hosted sandboxes, in which an environment worker on the customer's infrastructure claims work and runs tool calls, needing only outbound HTTPS. A future `ManagedAgentsProvider` could implement that worker in Java, serve AI-SEP's own tools, and keep `ToolGuard` in front of every call. It is not built in v1 because it is beta, it keeps transcripts server-side, and it adds a second data-retention regime to the opt-in disclosure (ADR-05).

## 7. Orchestration and the job engine

The Orchestrator agent only *proposes* plans. A deterministic workflow engine in Java validates them, sequences tasks, enforces checkpoints and limits, and starts every agent session. A model can therefore never skip a checkpoint or reach for a capability the user lacks.

### 7.1 Job engine (FR-ORC-007..012, NFR-REL-01, -03)

| Element | Design |
| --- | --- |
| Tables | `jobs` (type, concurrency class, project, `requested_by`, parent, idempotency key, status, priority, `run_after`, lease owner and expiry, attempt counters, payload/result JSONB, `cancel_requested`); `job_steps` (step journal); `job_events` (progress for SSE replay) |
| Concurrency classes | `AGENT_SESSION` (default 10), `BUILD` (4), `TEST` (4), `SCAN` (2), `PARSE` (4), `RENDER` (2), `GIT` (4); all configurable |
| Claiming | One poller per class on a virtual thread: `SELECT … WHERE status='QUEUED' AND run_after<=now() ORDER BY priority, created_at FOR UPDATE SKIP LOCKED LIMIT n`, bounded by a semaphore equal to the class limit; PostgreSQL `LISTEN/NOTIFY` wakes pollers so dispatch is immediate (NFR-PERF-04) |
| Leases | 60 s lease renewed every 15 s; a reaper returns expired `RUNNING` jobs to `QUEUED` and increments the attempt count |
| Idempotency | Unique `(requested_by, idempotency_key)`; a duplicate submission returns the existing job (NFR-REL-03) |
| Step journal | Each externally visible step (push, PR creation, sandbox start) writes `job_steps(step_key, status, external_ref)` *before* and *after* the remote call. On resume, a step left `STARTED` is reconciled by querying the remote before any retry (ERR-07) |
| Retry | Per job type: retryable errors back off exponentially with jitter; non-retryable errors fail the job; every attempt is kept |
| Cancellation | A user cancel sets `cancel_requested` and sends a `NOTIFY`; the worker closes any open AI stream and kills sandboxes through `ExecutionService.stop` within 10 s (FR-AI-013). |

### 7.2 From request to running work

1. **Plan.** The user asks the Orchestrator for work (or starts the next stage). The Orchestrator agent calls `propose_plan` with tasks: key, capability, stage, inputs, dependencies.
2. **Validate.** `PlanValidator` rejects any task whose capability is outside the requester's current capabilities, any stage outside the target scope, and any cycle. It stores the plan as `project_tasks` + `task_dependencies`.
3. **Pre-flight.** `PreflightService` lists each target-scope stage as `AVAILABLE`, `UNAVAILABLE_CAPABILITY`, `BLOCKED_INPUT` or `BLOCKED_OPT_IN`. The user sees this and confirms (FR-ORC-003, -004).
4. **Run.** `TaskScheduler` starts each task whose dependencies are done as an agent-session job, with `requested_by` = the user who started execution. Every step re-checks that user (BR-04).
5. **Checkpoints.** Before a stage transition that the mode or admin policy marks as a checkpoint, the engine sets `AWAITING_APPROVAL` and stops scheduling. An approval resumes it; a change request creates rework tasks.
6. **Fix loop.** Failed tests and confirmed findings create defects. If DEVELOPER is available and in scope, fix tasks follow, then retest and regression. A counter stops the loop after the configured cycles (default 5) and pauses for the Owner (FR-ORC-014).
7. **Finish.** When no runnable task remains, the engine computes stage statuses (section 11.4) and writes the delivery summary: performed and not-performed stages, open defects and findings, and evidence links (FR-ORC-015).

### 7.3 Mode rules

| Situation | Approval-Based | Fully Autonomous |
| --- | --- | --- |
| Requirement baseline | Owner approval | Owner approval |
| Architecture, plan, dev-complete, test-complete, release checkpoints | Owner approval at each | Only those the admin has made mandatory |
| Destructive operation | Explicit authorization | Explicit authorization |
| Mandatory stage unavailable | `PAUSED_BLOCKED` | `PAUSED_BLOCKED` |
| Stage outside target scope | `NOT_PERFORMED`, continue | `NOT_PERFORMED`, continue |
| Budget reached | `PAUSED_BUDGET` | `PAUSED_BUDGET` |
| Fix-loop limit | Pause for Owner | Pause for Owner |

## 8. Source control and workspaces

All Git work happens in the JAR with JGit, on a per-project working copy in artifact storage. Sandboxes receive a plain snapshot of the file tree (no `.git`, no credentials) and Developer sandboxes return a changed tree that the JAR diffs and commits. This is stricter than FR-SCM-009 requires: tokens never enter a sandbox at all (ADR-09).

### 8.1 Provider adapters (FR-SCM-001..005)

| Method of `SourceControlProvider` | GitHub adapter | GitLab adapter | Local adapter |
| --- | --- | --- | --- |
| `connect` / `validateConnection` | GitHub App: JWT signed with the app's private key → installation token (1 h, cached in memory); or fine-grained PAT | Project/group access token against the configured base URL (gitlab.com or self-managed) | Always valid |
| `listRepositories` / `listBranches` | REST API, filtered to what the installation or token can reach | REST v4 | The project's local repository |
| `cloneRepository` | JGit clone over HTTPS with the token as an in-memory credential | Same | JGit clone from the local bare repository |
| `createBranch` / `commitChanges` | JGit | JGit | JGit |
| `pushChanges` | JGit push; protected/default branch → needs a destructive authorization | Same | Push into the local bare repository |
| `createPullRequest` | REST: pull request with requirement, task and evidence links | REST: merge request | Not applicable; the branch and archive are delivered |
| `getCommitHistory` | JGit log | JGit log | JGit log |

The base URL is configurable per GitHub connection so GitHub Enterprise Server can be added later (FR-SCM-003).

### 8.2 Local Git mode (FR-SCM-005, -006)

A project in local mode owns a bare repository at `<storage>/repos/<projectId>.git`, created empty, from a ZIP upload, or from an uploaded repository archive (a Git bundle or a zipped repository). `ArchiveImporter` checks every entry before writing: it rejects absolute paths, `..`, symlinks pointing outside the root, more than the configured file count (default 100,000) and more than the configured expanded size (default 2 GB). The source ZIP and archive export are produced with JGit's archive command.

### 8.3 Working copies and snapshots

- **Working copy:** `<storage>/workspaces/<projectId>/` is a JGit checkout of the project branch, kept between jobs. Only the JAR touches it.
- **File tools:** `read_file`, `list_files`, `search_files`, `write_file` and `edit_file` act on the working copy through `WorkspaceFileSystem`. It resolves every path against the root, refuses escapes and symlinks, enforces size limits, and skips `.git`. Writes are refused unless the operation is `CODE_WRITE` (FR-SCM-015).
- **Snapshot in:** for a sandbox run, `WorkspaceService` streams the tree (minus `.git` and ignored paths) as a tar into the container through the Docker API. Tester, Security Tester and Documentation runs mount it read-only (FR-EXE-008). Test assets (ISS-13) are copied to a separate `/assets` path.
- **Snapshot out:** only Developer runs copy the tree back. The JAR diffs it against the snapshot, applies changes to the working copy, and leaves the commit to the explicit `commit_changes` tool.
- **Dependency caches:** per-project Maven, Gradle, npm/pnpm and pip caches live in a Docker volume on the execution host, mounted only into that project's sandboxes.

### 8.4 Credentials and commit identity

Repository credentials are stored in `repository_credentials` encrypted with AES-256-GCM (SEC-21), decrypted only in memory for the duration of one JGit or REST call, and never serialized to responses, logs or prompts (FR-SCM-008). Commits use the configured bot identity with the trailers `AI-SEP-User`, `AI-SEP-Project` and `AI-SEP-Job` (ISS-16). Every repository operation writes an audit record with the commit SHA (FR-SCM-013).

## 9. Execution host, sandboxes and test environments

Each sandbox is a hardened, single-use container on its own internal network. The JAR creates, feeds, watches and destroys it through the container engine's API, and nothing about the run survives except the evidence the JAR copies out.

### 9.1 Connecting to the engine (FR-EXE-001, -003, SEC-32)

- `ExecutionEnvironment` is the SPI; v1 ships `DockerExecutionEnvironment` (docker-java).
- **Docker Engine:** `dockerd` listens on TCP with `--tlsverify`; the JAR holds a client certificate.
- **Podman:** the rootless Podman API socket sits behind a TLS-terminating proxy (stunnel) on the execution host with client-certificate verification. Podman's API has no native TLS.
- The host firewall admits the engine port only from the application server's address. The execution-host setup script in `deployment/execution-host/` configures all of this.

### 9.2 Sandbox profile (FR-EXE-004, -005, SEC-30)

| Setting | Value |
| --- | --- |
| User | UID 10001 (`runner`), never root |
| Root filesystem | Read-only; writable `tmpfs` at `/tmp` (size-limited) and an anonymous volume at `/workspace` |
| Capabilities | All dropped; `no-new-privileges`; default seccomp profile; no privileged mode; no device access |
| Limits | CPU, memory (with swap disabled), PIDs (default 512), disk via volume quota where the storage driver supports it, and wall-clock timeout per job type |
| Mounts | Only the per-run workspace and the project's dependency cache volume; never the engine socket, never host paths |
| Image | Only images registered by digest in `sandbox_images` (FR-EXE-009) |
| Labels | `aisep.job`, `aisep.project`, `aisep.run`, `aisep.expires` for orphan reaping |

### 9.3 Networks (FR-EXE-006, SEC-31)

- Each run gets a fresh Docker network created with `internal=true`, which has no route out of the host. Cloud metadata endpoints and the application server are therefore unreachable.
- When a run needs dependencies, the long-lived `aisep-egress-proxy` container (Squid, with the admin's registry allowlist) is attached to that network, and the sandbox gets `HTTP(S)_PROXY` pointing to it. The proxy is the only container also attached to an external network.
- Test environments and their test runners (Playwright, k6, ZAP) share one job network, so scanners can reach only that project's deployed services.

### 9.4 Run lifecycle

1. Create the network and container (stopped) with labels and limits.
2. Copy the workspace snapshot, test assets and inputs in as tar streams.
3. Start; stream stdout and stderr to an evidence file and to SSE; sample resource usage.
4. Wait for exit or timeout. On timeout, cancellation or a permission loss, kill the container.
5. Copy out `/workspace/reports/**` (and the tree, for Developer runs).
6. Record evidence: exit code, duration, resource peaks, log and report files with SHA-256 hashes (FR-EXE-011).
7. Remove the container and network. A scheduled reaper removes anything past its `aisep.expires` label (FR-EXE-013).

Outcomes are classified as `EXITED(code)`, `TIMED_OUT`, `LIMIT_EXCEEDED`, `CANCELLED` or `INFRASTRUCTURE_ERROR` (ERR-08). Only the last is retried, once.

### 9.5 Isolated test environments (FR-EXE-012, D-05)

A test environment is described by `test-environment.yaml` in the project's test assets, written by the Tester or Developer agent or by a person. It lists services, each built from a **runtime profile** plus artifacts from a build run:

| Runtime profile | Runs |
| --- | --- |
| `java-jar` | `java -jar <artifact>` on `aisep/java` |
| `node-app` | `node <entry>` or `npm start` on `aisep/node` |
| `python-app` | `python -m <module>` or a WSGI/ASGI server on `aisep/python` |
| `static-web` | A static file server on `aisep/node` |
| `postgres`, `mysql`, `redis` | Admin-registered service images, seeded from scripts in the test assets |

Services start on the job network with health checks; the environment is destroyed when its job ends. v1 does not build images from a generated project's Dockerfile, because that needs an image builder with elevated rights (ADR-11). Projects that rely on a custom Dockerfile are tested through the closest runtime profile, and the test report says so.

### 9.6 Manual runs without AI (FR-EXE-014)

The Development and Testing screens offer *Run build* and *Run tests* with commands stored in project settings. These use the same sandbox path and are available whether or not cloud AI processing is enabled.

## 10. Document intake and document generation

### 10.1 Intake pipeline (FR-DOC-001..013)

1. **Receive.** Multipart upload streams to a temporary file under `<storage>/incoming`. The size limit is enforced while streaming, and the project quota is checked before acceptance.
2. **Identify.** `ContentTypeDetector` reads magic bytes (Apache Tika *detector* only: signature matching, no parsing, so it is safe in-process) and rejects a mismatch with the declared extension.
3. **Scan.** If ClamAV is configured, the file is streamed to `clamd` using the `INSTREAM` command. An infected file moves to `quarantine/` and the uploader and admins are notified. Without ClamAV, the version is marked `UNSCANNED` (FR-DOC-006).
4. **Store.** The original goes to `<storage>/documents/<projectId>/<documentId>/v<n>/original` with a SHA-256 hash, and a new `document_versions` row is created.
5. **Parse (sandbox).** A `PARSE` job runs `aisep/parse`: Tika extracts text and tables (with page, sheet and slide references); image-only pages go through Tesseract with per-page confidence. The output is a JSON fragment list copied back out. Encrypted, corrupt and partial files return an explicit status (FR-DOC-010).
6. **Index.** Fragments are saved in `extracted_fragments` (text, kind, source reference, OCR confidence, `partial` flag), tagged with the opt-in scope *requirements & documents*.

### 10.2 Generation pipeline (FR-DGN-001..011)

Each of the 24 document types is defined by a `DocumentTypeDefinition`: its sections, the data sources for each section (requirements, ADRs, test executions, findings, evidence, commits), the capability allowed to generate it, and the templates per output format.

1. **Assemble.** `DocumentAssembler` builds a `DocumentModel` (metadata, sections, tables, figures, references) purely from stored records. A section with no data gets an `EvidenceUnavailable(reason)` block (FR-DGN-009).
2. **Write prose (optional, AI).** Where a section needs narrative, the agent's `generate_document_section` tool receives only the section's source records and returns text. Numbers, statuses and results in tables are always filled from records, never from the model (BR-33).
3. **Render.** DOCX via poi-tl from the active DOCX template. XLSX and CSV via Apache POI and a CSV writer. Markdown and HTML via Thymeleaf text and HTML templates. PPTX via POI XSLF where a type defines slides.
4. **Convert (sandbox).** A `RENDER` job runs LibreOffice headless on the DOCX to produce PDF, and PlantUML and Mermaid CLI to produce PNG and SVG from diagram sources. Diagram sources (PlantUML, Mermaid, Draw.io XML) are stored alongside (FR-DGN-002).
5. **Version.** A `document_versions` row records the baseline version, commit SHA, evidence IDs and ADR IDs used (FR-DGN-007).

**Staleness (FR-DGN-008).** `BaselineCreated`, `CommitRecorded` and `EvidenceRecorded` events trigger `StalenessDetector`, which flags every document version built on an older input as `REVIEW_REQUIRED`.

**Templates (FR-DGN-005).** Admins upload DOCX or Markdown/HTML templates per document type. Each upload is validated by rendering a sample model, then versioned; one version per type and format is active. Default templates ship in the JAR as resources and are copied into the template store on first start.

## 11. Testing, defects, security testing and release evaluation

### 11.1 Test management (FR-TST-001..015)

- **Model.** `test_plans` → `test_cases` (versioned; the 13 fields of spec §14) → `test_executions` (one per run: case version, commit SHA, environment, executor type `AGENT_JOB` or `HUMAN`, status, evidence IDs, label `AUTOMATED`, `AI-HEURISTIC` or `HUMAN-EXECUTED`).
- **Automated runs.** `run_test_suite` starts a `TEST` job in the right image (Maven/Gradle Surefire, npm test runners, pytest, Playwright on three browsers, k6). Runners write machine-readable reports (JUnit XML, Playwright JSON, k6 summary JSON) to `/workspace/reports`.
- **Results come from reports.** `TestResultIngestor` parses those reports and maps results to case IDs by a tag convention (`@AISEP-TC-0001` in test names). Pass, Fail and Blocked are set *only* by the ingestor or by a human with TESTER capability (FR-TST-005, BR-30, BR-31).
- **Non-functional targets.** Targets come from baselined NFRs. k6 thresholds are generated from them, so pass or fail is decided by k6 itself.
- **Coverage.** Computed from trace links: for each baselined requirement, its linked cases and their latest execution status (FR-TST-012).

### 11.2 Defects (FR-DEF-001..007)

`IssueLifecycle` is a table-driven state machine (section 6.4 of the SRS) shared by defects and security findings. Each transition declares the operation that authorizes it, so the Developer can move a defect only up to `FIXED`. The `FIXED → RETEST` transition fires automatically when a build containing the fix commit succeeds. `RETEST → CLOSED` requires a linked passing execution created *after* the fix (FR-DEF-004).

### 11.3 Security testing (FR-SCN-001..009)

- **Scope first.** A `security_scopes` record (targets, tools, window, authorization statement, confirmed by a user with SECURITY\_TESTER) must exist before any scan job is accepted. A target outside the project's sandbox test environments needs a destructive authorization naming it.
- **Scanners.** ZAP baseline and authenticated active scans against test-environment URLs; Trivy filesystem, configuration and secret scans on the snapshot (plus image scans on runtime images); Dependency-Check on the snapshot; SonarQube analysis when configured.
- **Findings.** `FindingNormalizer` parsers turn each tool's native report (ZAP JSON, Trivy JSON, Dependency-Check JSON, SonarQube API) into `security_findings` with CWE, severity, location and tool. The raw report is kept as evidence. AI review findings carry `AI-REVIEW` until a tool result or a reproduction confirms them (FR-SCN-005).
- **Threat model.** STRIDE tables per component, stored as structured data and rendered into the Security Assessment Report.

### 11.4 Stage statuses and release (FR-RLS-001..005, REL-01..15)

`ReleaseEvaluator` implements each REL criterion as a `ReleaseCriterion` class that returns met or not met with evidence links. It runs on every relevant event and on demand. Stage statuses (DEVELOPMENT\_COMPLETE … DOCUMENTATION\_COMPLETE) are stored as separate rows in `project_stage_status`. READY\_FOR\_RELEASE is computed and can never be set through the API (BR-40). `RELEASED` requires the final-release approval and writes `releases` with commit SHA, artifact hashes, document versions and a JSON manifest. The release package is a ZIP assembled on demand from those records (FR-RLS-005). A project with any `NOT_PERFORMED` stage ends `DELIVERED_LIMITED_SCOPE` (REL-15).

## 12. Data design

One PostgreSQL 18 database holds 80 tables, owned by the migration role. Each table belongs to exactly one module, and only that module writes it. Every business table has `id uuid PK` (UUIDv7), `created_at timestamptz`, and, where editable, `updated_at` and `version bigint` for optimistic locking. Foreign keys are declared for every reference, and an index exists for every foreign key and every list filter.

### 12.1 Database roles

| Role | Rights | Used by |
| --- | --- | --- |
| `aisep_owner` | Owns schema; runs Flyway | Migrations at start-up (`spring.flyway.user`) |
| `aisep_app` | SELECT, INSERT, UPDATE, DELETE on business tables; **INSERT and SELECT only** on `audit_log`; no DDL | The running application |
| `aisep_readonly` | SELECT on all tables except credentials and secrets | Backups and reporting (optional) |

### 12.2 Table catalogue

| Module | Table | Key columns and constraints |
| --- | --- | --- |
| identity | `users` | username UNIQUE, email UNIQUE (case-insensitive index), display\_name, role CHECK IN ('ADMIN','USER'), status CHECK IN ('ACTIVE','DISABLED'), locked\_until, password\_hash, must\_change\_password, mfa\_enabled, last\_login\_at |
| identity | `user_mfa` | user\_id PK/FK, secret\_ciphertext, key\_version, recovery\_code\_hashes text\[\], enrolled\_at |
| identity | `login_attempts` | user\_id FK, failed\_count, last\_failed\_at |
| identity | `password_reset_tokens` | user\_id FK, token\_hash UNIQUE, expires\_at, used\_at |
| identity | `bootstrap_state` | singleton row: status CHECK IN ('OPEN','CLOSED'), token\_hash, expires\_at |
| identity | `spring_session`, `spring_session_attributes` | Spring Session JDBC schema; index on principal\_name |
| access | `capabilities` | key UNIQUE (ARCHITECT, DEVELOPER, TESTER, SECURITY\_TESTER, DOCUMENTATION), label, built\_in |
| access | `user_capabilities` | (user\_id, capability\_id) UNIQUE, granted\_by, granted\_at |
| project | `projects` | key UNIQUE, name, description, owner\_id FK users, state CHECK, autonomy\_mode CHECK, repository\_mode CHECK, archived\_at |
| project | `project_members` | (project\_id, user\_id) UNIQUE, role CHECK IN ('OWNER','CONTRIBUTOR','VIEWER'); partial unique index: one OWNER per project |
| project | `project_settings` | project\_id PK, target\_scope text\[\] (stage keys), build\_commands jsonb, test\_commands jsonb, cycle\_limit |
| project | `ownership_transfers` | project\_id, from\_user, to\_user, status, decided\_at, admin\_justification |
| project | `project_stage_status` | (project\_id, stage) UNIQUE, status CHECK IN ('PENDING','COMPLETE','NOT\_PERFORMED'), reason, evaluated\_at |
| governance | `optin_disclosures` | version UNIQUE, text, provider\_mode, published\_at |
| governance | `project_optins` | (project\_id, scope) UNIQUE, scope CHECK IN ('REQ\_DOCS','SOURCE\_CODE'), status CHECK IN ('REQUESTED','APPROVED','REJECTED','REVOKED'), disclosure\_version FK, requested\_by, decided\_by, decided\_at |
| approval | `approval_policies` | checkpoint UNIQUE, mandatory\_all\_modes boolean |
| approval | `approvals` | project\_id, checkpoint, artifact\_type, artifact\_id, artifact\_hash, decision CHECK, decided\_by, decision\_type CHECK IN ('OWNER','ADMIN\_OVERRIDE'), comment, decided\_at |
| approval | `destructive_authorizations` | project\_id, operation, target, requested\_by, approved\_by, expires\_at, used\_at |
| intake | `documents` | project\_id, logical\_name, current\_version |
| intake | `document_versions` | document\_id, version\_no, storage\_path, sha256, size\_bytes, detected\_type, scan\_status CHECK IN ('CLEAN','INFECTED','UNSCANNED'), parse\_status CHECK |
| intake | `extracted_fragments` | document\_version\_id, seq, kind CHECK IN ('TEXT','TABLE','OCR'), content, source\_ref jsonb, ocr\_confidence, partial |
| requirements | `requirements` | project\_id, req\_key (UNIQUE per project), type CHECK, current\_version\_id, status CHECK |
| requirements | `requirement_versions` | requirement\_id, version\_no, text, priority, acceptance\_criteria, source\_refs jsonb, created\_by |
| requirements | `requirement_baselines` | project\_id, baseline\_no, approved\_approval\_id FK, content\_hash, created\_at; UNIQUE(project\_id, baseline\_no) |
| requirements | `baseline_items` | baseline\_id, requirement\_version\_id |
| requirements | `clarification_rounds`, `clarification_questions` | question\_key, related\_req\_ids, text, reason, impact, priority CHECK IN ('MANDATORY','OPTIONAL'), suggested\_answers jsonb, parent\_question\_id, duplicate\_of\_id, status CHECK |
| requirements | `clarification_answers` | question\_id, answer\_text, selected\_options jsonb, as\_assumption boolean, answered\_by |
| requirements | `register_entries` | project\_id, register CHECK IN ('ASSUMPTION','CONSTRAINT','RISK','OPEN\_ISSUE'), entry\_key, text, attributes jsonb |
| requirements | `change_requests` | project\_id, cr\_key, description, affected\_req\_ids, status, approval\_id |
| requirements | `architecture_decisions` | project\_id, adr\_key, title, context, decision, alternatives, consequences, status |
| ai | `ai_models` | provider, model\_id UNIQUE, display\_name, approved, context\_window, max\_output\_tokens |
| ai | `model_prices` | model\_id FK, effective\_from, input\_per\_mtok, output\_per\_mtok, cache\_write\_per\_mtok, cache\_read\_per\_mtok, currency |
| ai | `agent_definitions`, `agent_definition_versions` | role UNIQUE; version\_no, system\_prompt, tool\_keys text\[\], model\_id FK, max\_steps, max\_output\_tokens, active |
| ai | `ai_usage_records` | user\_id, project\_id, job\_id, agent\_role, model\_id, input/output/cache tokens, cost numeric(12,6), occurred\_at |
| ai | `budgets` | subject\_type CHECK IN ('USER','PROJECT'), subject\_id, monthly\_limit, warn\_percent; UNIQUE(subject\_type, subject\_id) |
| ai | `budget_reservations` | budget\_id, job\_id, amount, settled\_amount, status |
| agent | `agent_sessions` | project\_id, task\_id, role, definition\_version\_id, requested\_by, status, step\_count |
| agent | `agent_messages` | session\_id, seq, role, content jsonb, summary\_of\_range int4range |
| agent | `agent_tool_calls` | session\_id, message\_id, tool\_key, input jsonb, decision CHECK IN ('ALLOWED','DENIED'), result jsonb, child\_job\_id |
| orchestration | `project_tasks` | project\_id, task\_key, stage, capability, status, plan\_version, assigned\_session\_id |
| orchestration | `task_dependencies` | (task\_id, depends\_on\_task\_id) UNIQUE; CHECK task\_id <> depends\_on\_task\_id |
| orchestration | `preflight_reports` | project\_id, stage\_results jsonb, confirmed\_by, confirmed\_at |
| jobs | `jobs`, `job_steps`, `job_events` | See section 7.1; UNIQUE(requested\_by, idempotency\_key); index (concurrency\_class, status, run\_after) |
| scm | `repositories` | project\_id UNIQUE, provider CHECK IN ('GITHUB','GITLAB','LOCAL'), base\_url, full\_name, default\_branch, protected\_branches text\[\] |
| scm | `repository_credentials` | repository\_id or connection\_id, kind CHECK, ciphertext, key\_version, created\_by |
| scm | `workspace_metadata` | project\_id, branch, head\_commit, last\_sync\_at |
| scm | `commits` | project\_id, sha UNIQUE per project, branch, job\_id, requested\_by, message |
| execution | `sandbox_images` | name, digest UNIQUE, purpose, registered\_by, scan\_report\_evidence\_id, enabled |
| execution | `sandbox_runs` | job\_id, image\_id, profile, exit\_code, outcome CHECK, started\_at, ended\_at, cpu\_peak, mem\_peak |
| execution | `test_environments` | project\_id, job\_id, descriptor jsonb, status |
| execution | `evidence` | project\_id, kind, storage\_path, sha256, size, produced\_by\_run\_id, supersedes\_id; no UPDATE/DELETE grants |
| testing | `test_plans`, `test_cases`, `test_case_versions`, `test_suites`, `test_suite_cases` | case\_key UNIQUE per project; the 13 spec fields on versions |
| testing | `test_executions` | case\_version\_id, commit\_sha, environment, executor\_type, status CHECK IN ('PASS','FAIL','BLOCKED','NOT\_RUN'), label CHECK, executed\_by, executed\_at |
| testing | `test_assets` | project\_id, path, version\_no, content\_path, sha256 |
| defects | `defects` | defect\_key UNIQUE per project, title, severity CHECK, status CHECK, assignee, links via trace\_links |
| defects | `issue_transitions` | issue\_type, issue\_id, from\_status, to\_status, actor, job\_id, comment, at |
| securitytesting | `security_scopes` | project\_id, targets jsonb, tools text\[\], window, authorization\_statement, confirmed\_by |
| securitytesting | `security_findings` | finding\_key, cwe, severity, status, tool, location jsonb, confirmation CHECK IN ('TOOL','AI\_REVIEW','CONFIRMED'), evidence\_id |
| securitytesting | `threat_models` | project\_id, version\_no, model jsonb |
| documents | `document_templates` | doc\_type, format, version\_no, storage\_path, active; UNIQUE active per (doc\_type, format) |
| documents | `generated_documents`, `generated_document_versions` | doc\_number, doc\_type, version\_no, status CHECK IN ('DRAFT','COMPLETE','REVIEW\_REQUIRED','APPROVED'), inputs jsonb (baseline, commit, evidence, ADRs) |
| traceability | `trace_links` | project\_id, from\_type, from\_id, to\_type, to\_id, link\_type; UNIQUE on all five |
| release | `releases` | project\_id, version\_label, commit\_sha, manifest jsonb, approval\_id, released\_at |
| release | `release_artifacts` | release\_id, kind, storage\_path, sha256 |
| notification | `notifications` | user\_id, type, payload jsonb, read\_at |
| notification | `notification_preferences` | user\_id, email\_enabled, types text\[\] |
| platform | `platform_settings` | key UNIQUE, value jsonb, updated\_by |
| platform | `integrations` | type UNIQUE, config jsonb, secret\_ciphertext, last\_test\_at, last\_test\_result |
| audit | `audit_log` | seq bigint identity, occurred\_at, actor\_id, actor\_type, event\_type, project\_id, target jsonb, outcome, correlation\_id, prev\_hash bytea, hash bytea |
| modulith | `event_publication` | Spring Modulith event registry (outbox) |

**Mapping to the minimum entities of master spec §18.** All 35 are covered; seven appear under different names. `roles` is the CHECK-constrained `users.role` (exactly two roles, D-46). `permissions` and `user_agent_permissions` are `capabilities` and `user_capabilities`. `agents` and `agent_versions` are `agent_definitions` and `agent_definition_versions`. `agent_events` is split into `agent_messages`, `agent_tool_calls` and `job_events`. `test_evidence` is `evidence`, linked from `test_executions`.

### 12.3 Audit chain (FR-AUD-002, -003)

The audit insert runs in its own transaction under `pg_advisory_xact_lock(<audit lock id>)`, so records are strictly sequential. Each `hash = SHA-256(prev_hash ‖ canonical_json(record))`. `AuditVerifier` recomputes the chain in batches and reports the first `seq` whose hash does not match.

### 12.4 Storage layout

`<storage>/documents`, `/evidence`, `/repos`, `/workspaces`, `/templates`, `/generated`, `/releases`, `/incoming`, `/quarantine`, `/bootstrap`. Paths in the database are relative to `<storage>`, so the directory can be moved. The application user owns it with mode 0700.

## 13. API design

### 13.1 Conventions

- REST over JSON under `/api/v1`; OpenAPI 3 generated from code at `/api/v1/openapi.json` and viewable by admins.
- Session-cookie authentication; `X-XSRF-TOKEN` header on POST, PUT, PATCH and DELETE.
- `Idempotency-Key` header required on every POST that starts a job.
- Lists use `?page=&size=&sort=` and return `{items, page, size, total}`; maximum size 200.
- Optimistic locking: responses carry `ETag` (the entity version); updates send `If-Match` and get 409 or 412 on conflict (ERR-04).
- Errors use RFC 9457 Problem Details: `type`, `title`, `status`, `code`, `detail` (user-safe), `correlationId`, and `errors[]` for field validation.
- Long work returns `202 Accepted` with `{jobId}` and a `Location: /api/v1/jobs/{jobId}` header.
- Server-Sent Events: `GET /api/v1/events/stream` (per user) and `GET /api/v1/projects/{id}/events/stream` (per project), with `Last-Event-ID` replay from `job_events`.

### 13.2 Endpoint catalogue

| Area | Endpoints | Operation(s) |
| --- | --- | --- |
| Setup | `GET /setup/status`, `POST /setup` | Bootstrap gate only |
| Auth | `POST /auth/login`, `POST /auth/logout`, `POST /auth/mfa/verify`, `POST /auth/mfa/enrol`, `POST /auth/password/change`, `POST /auth/password/reset-request`, `POST /auth/password/reset`, `GET /auth/me` | Public or self |
| Admin: users | `GET/POST /admin/users`, `GET/PATCH /admin/users/{id}`, `POST /admin/users/{id}/{activate,deactivate,lock,unlock,reset-password,reset-mfa}`, `GET /admin/users/{id}/activity` | `USER_*` |
| Admin: capabilities | `GET /admin/users/{id}/capabilities`, `PUT /admin/users/{id}/capabilities/{capability}`, `DELETE …/{capability}` | `CAPABILITY_GRANT`, `CAPABILITY_REVOKE` |
| Admin: AI | `GET/POST /admin/ai/models`, `POST /admin/ai/models/{id}/validate`, `GET/POST /admin/ai/prices`, `GET/POST /admin/ai/agents/{role}/versions`, `POST …/versions/{v}/activate` | `AI_CONFIG` |
| Admin: budgets, policies, settings | `GET/PUT /admin/budgets`, `GET/PUT /admin/approval-policies`, `GET/PUT /admin/settings`, `GET/PUT /admin/integrations/{type}`, `POST /admin/integrations/{type}/test` | `PLATFORM_CONFIG` |
| Admin: images, templates, disclosures | `GET/POST /admin/sandbox-images`, `GET/POST /admin/templates`, `POST /admin/templates/{id}/activate`, `GET/POST /admin/disclosures` | `PLATFORM_CONFIG` |
| Admin: opt-ins, audit, usage | `GET /admin/optin-requests`, `POST /admin/optin-requests/{id}/{approve,reject,revoke}`, `GET /admin/audit`, `GET /admin/audit/export`, `POST /admin/audit/verify`, `GET /admin/usage` | `OPTIN_DECIDE`, `AUDIT_READ`, `USAGE_READ` |
| Projects | `GET/POST /projects`, `GET/PATCH /projects/{id}`, `POST /projects/{id}/{archive,restore}`, `DELETE /projects/{id}` (admin, destructive) | `PROJECT_*` |
| Members and ownership | `GET/POST /projects/{id}/members`, `PATCH/DELETE /projects/{id}/members/{userId}`, `POST /projects/{id}/ownership-transfers`, `POST /ownership-transfers/{id}/{accept,decline}`, `POST /admin/projects/{id}/owner` | `MEMBER_MANAGE`, `OWNERSHIP_*` |
| Opt-in | `GET /projects/{id}/optins`, `POST /projects/{id}/optins/{scope}/request` | `OPTIN_REQUEST` |
| Documents (intake) | `POST /projects/{id}/documents`, `GET /projects/{id}/documents`, `GET /documents/{id}/versions/{v}/{original,text}` | `DOCUMENT_UPLOAD`, `DOCUMENT_READ` |
| Requirements | `GET/POST /projects/{id}/requirements`, `GET/PATCH /requirements/{id}`, `GET /requirements/{id}/versions`, `POST /projects/{id}/analysis` (Analyst job), `GET /projects/{id}/questionnaire`, `PUT /questions/{id}/answer`, `POST /projects/{id}/baseline-draft`, `GET /projects/{id}/baselines`, `GET /baselines/{id}/export?format=csv\|xlsx\|md`, `GET/POST /projects/{id}/change-requests`, `GET /projects/{id}/registers/{type}` | `REQUIREMENT_*`, `ANALYST_RUN` |
| Approvals | `GET /projects/{id}/approvals`, `POST /approvals/{id}/decision`, `POST /projects/{id}/destructive-authorizations`, `POST /destructive-authorizations/{id}/approve` | `CHECKPOINT_DECIDE`, `DESTRUCTIVE_*` |
| Orchestration | `POST /projects/{id}/plans` (Orchestrator job), `GET /projects/{id}/plan`, `GET /projects/{id}/preflight`, `POST /projects/{id}/preflight/confirm`, `POST /projects/{id}/execution/{start,pause,resume}`, `GET /projects/{id}/tasks`, `GET /projects/{id}/delivery-summary` | `PLAN_CREATE`, `EXECUTION_CONTROL` |
| Agents | `POST /projects/{id}/agents/{role}/sessions` (direct run), `GET /agent-sessions/{id}`, `GET /agent-sessions/{id}/messages`, `POST /agent-sessions/{id}/cancel` | The role's `*_RUN` operation |
| Jobs | `GET /jobs/{id}`, `GET /jobs/{id}/events`, `POST /jobs/{id}/{cancel,retry}` | Same operation as the job's origin |
| Source control | `GET/POST /projects/{id}/repository`, `POST /projects/{id}/repository/validate`, `GET /projects/{id}/repository/{branches,commits}`, `POST /projects/{id}/repository/import`, `GET /projects/{id}/repository/archive`, `GET /projects/{id}/files?path=`, `GET /projects/{id}/files/content?path=` | `REPO_CONFIGURE`, `SOURCE_READ` |
| Execution | `POST /projects/{id}/builds`, `POST /projects/{id}/test-runs`, `GET /projects/{id}/runs`, `GET /runs/{id}/log` | `BUILD_RUN`, `TEST_EXECUTE` |
| Testing | `GET/POST /projects/{id}/test-plans`, `GET/POST /test-plans/{id}/cases`, `GET/PATCH /test-cases/{id}`, `POST /test-cases/{id}/executions` (manual), `GET /projects/{id}/coverage`, `GET/PUT /projects/{id}/test-assets/**` | `TEST_*` |
| Defects | `GET/POST /projects/{id}/defects`, `GET/PATCH /defects/{id}`, `POST /defects/{id}/transitions`, `GET /projects/{id}/defects/export` | `DEFECT_*` |
| Security | `GET/POST /projects/{id}/security-scopes`, `POST /projects/{id}/scans`, `GET /projects/{id}/findings`, `POST /findings/{id}/transitions`, `GET /projects/{id}/threat-model` | `SECURITY_*`, `SCAN_*` |
| Generated documents | `GET /projects/{id}/generated-documents`, `POST /projects/{id}/generated-documents` (job), `GET /generated-documents/{id}/versions/{v}/download?format=` | `DOCUMENT_GENERATE(type)`, `DOCUMENT_READ` |
| Traceability | `GET /projects/{id}/trace-links`, `POST /projects/{id}/trace-links`, `GET /projects/{id}/rtm?format=csv\|xlsx` | `TRACE_*` |
| Release | `GET /projects/{id}/release-readiness`, `GET /projects/{id}/stage-status`, `POST /projects/{id}/releases`, `GET /releases/{id}/package` | `RELEASE_*` |
| Notifications and dashboards | `GET /notifications`, `POST /notifications/{id}/read`, `GET/PUT /notifications/preferences`, `GET /dashboard/admin`, `GET /dashboard/me` | Self, admin |
| Health | `GET /actuator/health/{liveness,readiness}` (public, no details), `GET /actuator/prometheus` (admin or a scraper IP allowlist) | — |

## 14. Frontend architecture

The UI is a single-page React app built by Vite into `src/main/resources/static` during the Maven build (frontend-maven-plugin), so `mvn package` produces the one JAR with the UI inside. Spring serves `index.html` for unknown non-API paths so client-side routes work.

| Concern | Design |
| --- | --- |
| Structure | Feature folders mirroring the backend modules: `features/admin`, `features/projects`, `features/requirements`, `features/testing`, …; shared `components/`, `api/`, `hooks/` |
| API client | Typed client generated from the OpenAPI document (`openapi-typescript`), wrapped in TanStack Query hooks; the XSRF header is added by one fetch wrapper |
| Access-aware UI | `GET /auth/me` returns role, capabilities and memberships; a `<Can operation=…>` component shows actions disabled with a reason tooltip (NFR-USE-02). The backend still enforces everything |
| Live progress | One `EventSource` per tab, multiplexed by project and job; TanStack Query caches are updated from events |
| Rich text | Markdown editor for requirements; Markdown rendered with `react-markdown` + `rehype-sanitize` and no raw HTML (SEC-13, SEC-43) |
| Tables | MUI X Data Grid (community) for users, requirements, test cases, defects, findings, audit |
| Accessibility | MUI's accessible components, a keyboard-only test pass, and axe-core checks in Playwright (NFR-USE-01) |
| Screens | Setup · Login/MFA · Admin dashboard · Users · Capabilities · AI models/prices/agents · Budgets · Policies · Integrations · Images · Templates · Opt-in requests · Audit · Usage · User dashboard · Project workspace with the 13 sections of spec §17.3 |
| Security | Strict CSP served by Spring (no inline scripts; Vite build emits external assets); no tokens in browser storage; only non-sensitive UI preferences in `localStorage` |

## 15. Security architecture

### 15.1 Trust boundaries

1. **Browser ↔ application server:** authenticated session, CSRF, CSP, input validation.
2. **Application server ↔ AI provider:** only content approved by opt-in leaves; model output is untrusted input coming back.
3. **Application server ↔ execution host:** mutual TLS; the host receives files and commands, never credentials.
4. **Sandbox ↔ everything:** no network except its job network and the registry proxy; no host access.
5. **Uploaded and repository content ↔ agents:** always data, never instructions.

### 15.2 Threat model summary (STRIDE)

| Threat | Example | Main controls | Requirements |
| --- | --- | --- | --- |
| Spoofing | Credential stuffing, session theft | Argon2id, lockout, rate limits, TOTP, HttpOnly/SameSite cookies, session rotation | FR-AUTH-\*, SEC-10, SEC-15 |
| Tampering | Editing audit history, altering approved artifacts | Append-only audit with DB grants and hash chain; approvals bound to artifact hash | FR-AUD-002/003, FR-APR-007 |
| Repudiation | "I never approved that" | Approval and destructive-authorization records with actor, time, artifact hash; audit chain | FR-APR-006, FR-AUD-001 |
| Information disclosure | IDOR across projects; secrets in logs or prompts; data sent to the provider without opt-in | Server-side project resolution; log and prompt scrubbing; content gate | SEC-02, SEC-23, SEC-44 |
| Denial of service | Upload bombs, runaway builds, cost exhaustion | Streaming size limits, archive limits, sandbox limits and timeouts, budgets, concurrency classes | FR-DOC-004, SEC-33, FR-EXE-004, FR-AIU-006 |
| Elevation of privilege | Indirect agent invocation; prompt injection triggering tools; sandbox escape | Single decision point at every step; per-role tool lists; ToolGuard; hardened sandboxes on a separate host | BR-04/06, SEC-03, SEC-41/42, SEC-30 |
| LLM-specific | Prompt injection, insecure output handling, excessive agency | Untrusted-data wrapping, sanitized rendering, tools as the only actions, human checkpoints, budgets | SEC-40..43 |

### 15.3 Headers and transport

Spring Security sets: `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'`, `Strict-Transport-Security` (when TLS), `X-Content-Type-Options: nosniff`, `Referrer-Policy: same-origin`, and `Permissions-Policy` denying camera, microphone and geolocation. Inline styles are allowed because MUI's styling engine injects style tags; scripts are never inline. TLS is either the JAR's own (`server.ssl.*` with a PKCS#12 keystore) or a reverse proxy, in which case forwarded headers are trusted only from the configured proxy address.

### 15.4 Keys and secrets

| Secret | Source | Use |
| --- | --- | --- |
| `AISEP_DB_PASSWORD`, `AISEP_DB_OWNER_PASSWORD` | Environment or secrets file | JDBC |
| `AISEP_MASTER_KEYS` (versioned, base64, e.g. `v2:…,v1:…`) | Environment | AES-256-GCM for credentials, MFA secrets and integration secrets; newest version encrypts, all versions decrypt; `KeyRotationJob` re-encrypts (SEC-22) |
| `AISEP_ANTHROPIC_API_KEY` | Environment | Provider calls |
| `AISEP_GITHUB_APP_PRIVATE_KEY` (PEM) | Environment or file path | GitHub App JWT |
| `AISEP_EXEC_TLS_*` (client certificate, key, CA) | File paths in `application.yml` | Mutual TLS to the execution host |
| `AISEP_SMTP_PASSWORD` | Environment | SMTP |

The `start.sh` script loads an optional `/etc/ai-sep/secrets.env` (root-owned, 0600) into the service environment. The JAR refuses to start if a mandatory secret is missing and names it without printing its value (FR-CFG-004).

### 15.5 Supply chain

The build generates a CycloneDX SBOM and runs OWASP Dependency-Check and a licence check (NFR-LIC-01, SEC-50, SEC-51). Sandbox images are built from pinned base images, scanned with Trivy before registration, and referenced by digest (SEC-52).

## 16. Observability, auditing, error handling and recovery

| Concern | Design | Requirements |
| --- | --- | --- |
| Logs | Boot structured logging (JSON) to stdout, captured by journald; optional file appender with rotation. MDC: `correlationId`, `userId`, `projectId`, `jobId`. `SecretMaskingConverter` masks configured secrets and known token formats | NFR-OBS-01, SEC-23 |
| Correlation | A `CorrelationIdFilter` accepts a valid incoming `X-Correlation-Id` or creates one. It is stored on jobs, passed to child jobs, sent as metadata to the AI provider and labelled on sandboxes | NFR-OBS-03 |
| Metrics | Micrometer: HTTP timings; `aisep.jobs.{queued,running,failed}` by class; queue wait time; `aisep.ai.{requests,tokens,cost}` by model and role; `aisep.sandbox.{runs,duration,outcome}`; `aisep.access.denied` by operation; exposed at `/actuator/prometheus` | NFR-OBS-02 |
| Health | Liveness: process up. Readiness: DB reachable, storage writable, execution host reachable (degraded rather than down when only the execution host is missing, so the UI stays usable) | NFR-REL-05, ERR-09..11 |
| Audit | `AuditRecorder` called from application services and security handlers. Admin UI for search, export and chain verification. Security events surface on the admin dashboard | FR-AUD-\*, SEC-62 |
| Errors | Section 4 exception model; one advice maps to Problem Details; unknown exceptions are logged once with the correlation ID and returned as a generic 500 | ERR-01..04, ERR-14 |
| Provider failures | Retry policy in `ClaudeAIProvider` (exponential, jitter, honours retry-after, max 5 attempts, 2 min cap); then the step fails with the cause and the job pauses for user action | ERR-05, ERR-06, NFR-REL-02 |
| Execution failures | Outcome classification (section 9.4); infrastructure errors retried once; host-down alerts to admins | ERR-08, ERR-09 |
| Restart recovery | Leases expire and jobs are reclaimed; the step journal reconciles remote side effects; agent sessions resume from the last persisted turn; sandboxes left over are reaped by label | FR-ORC-010, NFR-REL-01 |
| Backup and restore | `deployment/backup.sh`: `pg_dump -Fc` followed by a storage snapshot (rsync or filesystem snapshot), so the DB dump time is never later than the storage copy (DATA-12). WAL archiving documented for a 15-minute RPO. `restore.sh` and a recorded restore drill | NFR-REC-01, NFR-REC-02 |

## 17. Deployment, packaging, configuration and migrations

### 17.1 Delivery package (master spec §3.1)

| Path | Contents |
| --- | --- |
| `AI-SEP/ai-sep.jar` | Executable Spring Boot JAR with the UI, Flyway migrations, default templates and seeded agent definitions inside |
| `AI-SEP/application.yml` | The single configuration file, fully commented; no secrets in it |
| `AI-SEP/README.md` | Quick start and links to the manuals |
| `AI-SEP/LICENSES/` | AI-SEP licence (owner name configurable) and generated third-party licence report |
| `AI-SEP/deployment/install.sh` | Creates the `aisep` system user, directories (`/opt/ai-sep`, `/var/lib/ai-sep/storage`, `/etc/ai-sep`), copies files, installs the systemd unit, prints next steps |
| `AI-SEP/deployment/start.sh`, `stop.sh` | `systemctl start`/`stop` wrappers; `start.sh` validates Java 25, config and secrets presence first |
| `AI-SEP/deployment/service/ai-sep.service` | systemd unit: runs as `aisep`, `EnvironmentFile=/etc/ai-sep/secrets.env`, `ExecStart=java -jar /opt/ai-sep/ai-sep.jar --spring.config.location=file:/etc/ai-sep/application.yml`, hardening options (`NoNewPrivileges`, `ProtectSystem=strict`, `ReadWritePaths=/var/lib/ai-sep`) |

Supporting material in the source repository, not in the runtime package: `deployment/execution-host/` (setup script for Docker or Podman with TLS, firewall rules, egress proxy, image build and registration), `deployment/backup.sh`, `deployment/restore.sh`, `deployment/postgres/create-roles.sql`.

### 17.2 Configuration

The JAR contains **no** `application.yml`; every default lives in `@ConfigurationProperties` records, and the external file overrides them (`--spring.config.location`, D-44). Outline of the file:

```yaml
server:        { port: 8080, ssl: { enabled: false } }       # or terminate TLS at a proxy
spring:
  datasource:  { url: jdbc:postgresql://db:5432/aisep, username: aisep_app }   # password from AISEP_DB_PASSWORD
  flyway:      { user: aisep_owner }                                           # password from AISEP_DB_OWNER_PASSWORD
aisep:
  storage:     { root: /var/lib/ai-sep/storage }
  security:    { session-idle: 30m, session-absolute: 12h, trusted-proxies: [] }
  execution:
    engine:    docker            # docker | podman
    host-url:  tcp://exec-host:2376
    tls:       { ca: /etc/ai-sep/exec-ca.pem, cert: /etc/ai-sep/exec-client.pem, key: /etc/ai-sep/exec-client-key.pem }
  ai:
    provider:  anthropic
    base-url:  https://api.anthropic.com
    limits:    { requests-per-minute: 50, output-tokens-per-minute: 80000 }
  limits:      { agent-sessions: 10, builds: 4, tests: 4, scans: 2, upload-file-mb: 50, upload-project-mb: 500 }
  integrations:
    clamav:    { enabled: false }
    smtp:      { enabled: false }
```

The numbers above are defaults to tune per installation. Runtime-editable settings (section 4) override only the keys marked *runtime* in the configuration reference.

### 17.3 Database migrations

- Flyway scripts in `src/main/resources/db/migration`, named `V<yyyymmddhhmm>__<module>_<change>.sql`, with one module per script for readable ownership. Spring Modulith's module-aware migration ordering is considered at implementation.
- `spring.jpa.hibernate.ddl-auto=validate` (DATA-02). `R__` repeatable scripts only for views.
- Migrations are forward-only. Each release's notes list the scripts it adds; a failed migration stops start-up, and recovery is a restore from the pre-upgrade backup taken by `install.sh --upgrade`.
- Seed data by migration: capabilities, the seven agent definitions (version 1), approval policies (none mandatory beyond baseline), default disclosure text, and default templates.

## 18. Test architecture for AI-SEP itself

| Level | Tooling | Scope | Gate |
| --- | --- | --- | --- |
| Unit | JUnit (Boot-managed), AssertJ, Mockito | Domain logic, state machines, access decisions, parsers, normalizers | Every build |
| Module | Spring Modulith `@ApplicationModuleTest` | Each module with its dependencies, events verified | Every build |
| Architecture | Spring Modulith verification + ArchUnit rules | No cycles, only `api`/`spi` used across modules, no controllers touching repositories, every handler has `@RequiresAccess` (SEC-01) | Every build |
| Integration (DB) | Testcontainers PostgreSQL 18, or a local PostgreSQL via a test property when containers are not available | Repositories, migrations, queue claiming, audit chain, optimistic locking | Every build |
| API | Spring `RestTestClient` / MockMvc | Every endpoint: success, validation, 401, 403, 404, 409 | Every build |
| Authorization matrix | Parameterized test generator | **SEC-03:** all 32 capability combinations × every agent operation × 6 entry paths (direct API, Orchestrator plan, crafted plan payload, job retry, tool call, background resume), each asserting allow when held and deny when not; plus the project-role × operation matrix | Every build |
| AI contract | WireMock with recorded streaming responses | Claude adapter behaviour and error mapping (FR-AI-019); prompt-injection corpus (SEC-42) | Every build |
| Git contract | WireMock for GitHub/GitLab REST; JGit against local bare repositories | Provider adapters; push reconciliation | Every build |
| Execution | Real Docker engine (local daemon in CI, or the configured execution host) | Sandbox hardening checks from *inside* a container (no network, read-only root, non-root, no capabilities), limits, timeouts, evidence capture, test-environment deployment | Every build where an engine is available; otherwise reported as not run |
| Frontend | Vitest + Testing Library | Components, hooks, `<Can>` logic | Every build |
| End-to-end | Playwright on Chromium, Firefox, WebKit + axe-core | Main journeys per role; accessibility (NFR-USE-01, NFR-CMP-01) | Phase 6 and release |
| Performance | k6 | NFR-PERF-01..05, NFR-CAP-01 | Phase 6 and release |
| Reliability | Scripted fault injection | `kill -9` during jobs, provider outage simulation, DB restart (NFR-REL-01, -02) | Phase 6 |
| Security | OWASP ZAP against a running instance, Dependency-Check, Trivy, SBOM, licence report | SEC-50..52, Phase 7 review | Phase 6–7 |
| Live (optional) | Real Anthropic, GitHub, GitLab | Smoke tests enabled only when credentials are present; otherwise `NOT_LIVE_VERIFIED` | When credentials are supplied |

Test results are kept as JUnit XML, JaCoCo coverage reports (NFR-MNT-02 gate: 80% line coverage on `domain` and `application` packages) and Playwright and k6 reports. They are copied into `docs/test-evidence/` for each phase report, so every "passed" claim points to a file.

## 19. Project directory structure

Everything lives in the project folder, which becomes the Git repository root once deletion is permitted there (git needs to remove its lock files).

```text
AI_SEP/
├── README.md
├── docs/
│   ├── phase1/                 Phase 1 analysis record
│   ├── srs/                    AISEP-SRS-001 (md, docx)
│   ├── sdd/                    AISEP-SDD-001 (md, docx), adr/ADR-NN-*.md
│   ├── traceability/           RTM.csv
│   ├── project-control/        status, decision log, risks, open issues
│   ├── test-evidence/          per-phase test reports (Phase 5+)
│   └── manuals/                user, admin, install, backup (Phase 6–7)
├── source/
│   ├── pom.xml                 single Maven project → one JAR
│   ├── mvnw, .mvn/
│   ├── src/main/java/com/aisep/
│   │   ├── AisepApplication.java
│   │   ├── shared/  platform/  audit/  jobs/
│   │   ├── identity/  access/  project/  governance/  approval/
│   │   ├── ai/  agent/
│   │   ├── intake/  requirements/  scm/  execution/  testing/  defects/
│   │   ├── securitytesting/  documents/  traceability/
│   │   ├── orchestration/  release/
│   │   └── notification/  dashboard/
│   │       (each: api/ spi/ domain/ application/ infrastructure/ web/)
│   ├── src/main/resources/
│   │   ├── db/migration/       Flyway scripts
│   │   ├── agents/             seeded system prompts (v1)
│   │   ├── templates/          default DOCX / Markdown / HTML templates
│   │   └── static/             (generated by the frontend build)
│   ├── src/test/java/com/aisep/  unit, module, integration, authorization-matrix tests
│   ├── src/test/resources/       recorded AI streams, injection corpus, sample documents
│   ├── frontend/               Vite + React + TypeScript app (package.json, src/, tests/)
│   ├── e2e/                    Playwright end-to-end tests
│   ├── perf/                   k6 scripts
│   └── sandbox-images/         Dockerfiles: base, java, node, python, playwright, k6, zap, trivy, depcheck, parse, render, egress-proxy
├── deployment/
│   ├── install.sh  start.sh  stop.sh  backup.sh  restore.sh
│   ├── service/ai-sep.service
│   ├── application.yml         the configuration template
│   ├── postgres/create-roles.sql
│   └── execution-host/         engine TLS setup, firewall, proxy, image build and registration
└── release/                    built release packages (Phase 7)
```

## 20. Architecture Decision Records

All 18 **were accepted with the SDD on 2026-10-31**. Each is also saved as `docs/sdd/adr/ADR-NN-<slug>.md` in the project folder.

| ADR | Decision | Why | Rejected alternatives | Consequences |
| --- | --- | --- | --- | --- |
| ADR-01 | Modular monolith: one Maven project, 24 Spring Modulith modules, one JAR | CON-05, D-44; module rules verified by tests | Multi-module Maven build (more ceremony, same JAR); microservices (forbidden) | Boundaries rely on tests, not the compiler; Modulith verification runs every build |
| ADR-02 | Start on Spring Boot 4.1.x; move to 4.2 once it is GA and stable, at a Phase 5 module boundary | 4.1 is the current GA line with free support to 2027-07-31; 4.2 GA is expected in Nov 2026 | Waiting for 4.2 (delays start); 4.0 (support ends 2026-12-31) | One planned minor upgrade during the project |
| ADR-03 | PostgreSQL 18 | Current supported major (supported to Nov 2030) | 17 (shorter support window); 19 (beta) | Use only features available in 18 |
| ADR-04 | Drive a separate execution host through the Docker API over mutual TLS (docker-java); Podman through a TLS proxy | D-01, D-04; no untrusted code on the app server | SSH to the host (harder to stream and limit); Kubernetes (new runtime dependency) | Execution host setup script is part of delivery |
| ADR-05 | Agent loop inside AI-SEP on the Messages API with client tools; Managed Agents as a later provider | Per-tool authorization in our code; GA API; content gate before every call; one retention regime | Managed Agents now (beta, server-side transcripts, multi-agent in research preview) | AI-SEP owns context management and tool execution |
| ADR-06 | One `AccessDecisionService` + `Operation` catalogue, re-evaluated at every step; jobs never snapshot capabilities | BR-04, BR-06, SEC-03 | Spring method security annotations alone (cannot cover jobs and tool calls) | Every new feature must add an `Operation`; build test enforces it |
| ADR-07 | The Orchestrator agent proposes plans; a deterministic Java engine validates and runs them | A model must never skip checkpoints or widen scope | Letting the model drive delegation directly | Plans are data; checkpoints and limits are code |
| ADR-08 | PostgreSQL job queue: `SKIP LOCKED`, leases, `LISTEN/NOTIFY`, step journal | D-34; durable, transactional with business data | External broker (forbidden for v1); in-memory executors (lose work on restart) | Queue throughput bounded by DB; ample for D-12 load |
| ADR-09 | All Git work in the JAR with JGit; sandboxes get file snapshots; tokens never enter sandboxes | Strictest reading of FR-SCM-008/009; JGit runs no hooks | Git CLI in sandboxes with an injected credential helper | Snapshot copy cost per run; dependency caches offset it |
| ADR-10 | Parsing, OCR and PDF/diagram conversion run in sandboxes | ISS-12; parser exploits stay off the app server; copyleft tools stay out of the JAR | In-process Tika parsing and Java PDF renderers | Uploads and renders depend on the execution host being up |
| ADR-11 | No container image builds in v1; test environments use runtime profiles | Image builds need privileged builders; runtime profiles cover Java, Node, Python, static and common databases | Rootless BuildKit in a sandbox (revisit in v1.x) | Custom-Dockerfile projects are tested via the closest profile, stated in reports |
| ADR-12 | Spring Session JDBC, HttpOnly cookie, cookie-to-header CSRF | FR-AUTH-002/003, FR-USR-006 (revoke all sessions) | JWT in browser storage (forbidden by spec §5) | Session table housekeeping job |
| ADR-13 | Results only from evidence; agents deliver via submit tools; labels `AUTOMATED`, `AI-HEURISTIC`, `HUMAN-EXECUTED`, `AI-REVIEW` | BR-30, BR-31, D-51 | Parsing results from model prose | Each runner needs a report parser |
| ADR-14 | Every content block sent to the AI carries an opt-in scope tag checked by `ContentGate` | D-02, BR-50, SEC-44 | Project-level on/off only | Small tagging cost in every context builder |
| ADR-15 | Audit: append-only grants + SHA-256 hash chain, serialized by an advisory lock | D-30 | Database triggers only; external log store | Audit writes are serialized (cheap at v1 volumes) |
| ADR-16 | No `application.yml` inside the JAR; defaults in `@ConfigurationProperties`; one external file | D-44, CON-05 | Packaged defaults file plus external override (two files) | Configuration reference generated from the property records |
| ADR-17 | React + MUI + TanStack Query, client generated from OpenAPI, SSE for live updates | D-32, D-33; MUI accessibility | Mantine (smaller accessibility track record); WebSockets (bidirectional not needed) | API changes regenerate the client in the build |
| ADR-18 | UUIDv7 primary keys plus per-project human-readable keys | Index-friendly, non-guessable IDs; readable references in documents | Sequential IDs (enumerable); UUIDv4 (index fragmentation) | Two identifiers per business entity |

## 21. Traceability and design risks

### 21.1 SRS to design

Every SRS requirement group is designed below. The per-requirement mapping is in the *SDD element* column of `docs/traceability/RTM.csv`.

| SRS group | Module(s) | SDD sections | ADRs |
| --- | --- | --- | --- |
| FR-AUTH (16) | identity | 5.2 | ADR-12 |
| FR-USR (12) | identity | 5.1, 5.2 | — |
| FR-PRM (6) | access | 5.3, 5.4 | ADR-06 |
| FR-PRJ (12) | project | 3.1, 7.2, 13.2 | — |
| FR-DOC (13) | intake, execution | 10.1 | ADR-10 |
| FR-REQ (16) | requirements, agent | 6.3, 6.4, 12.2 | ADR-13 |
| FR-APR (9) | approval | 5.3, 7.2, 7.3 | — |
| FR-AIG (6) | governance | 6.3, 6.5 | ADR-14 |
| FR-AI (20) | ai, agent | 6.1–6.9 | ADR-05 |
| FR-ORC (16) | orchestration, jobs | 7.1–7.3 | ADR-07, ADR-08 |
| FR-AGT (11) | agent + domain tool providers | 6.3, 6.4 | ADR-13 |
| FR-SCM (17) | scm | 8.1–8.4 | ADR-09 |
| FR-EXE (15) | execution | 9.1–9.6 | ADR-04, ADR-11 |
| FR-TST (15) | testing | 11.1 | ADR-13 |
| FR-DEF (7) | defects | 11.2 | — |
| FR-SCN (9) | securitytesting | 11.3 | ADR-13 |
| FR-DGN (11) | documents, execution | 10.2 | ADR-10 |
| FR-RLS (5) | release | 11.4 | — |
| FR-DSH (4) | dashboard, notification | 13.2, 14 | ADR-17 |
| FR-AUD (5) | audit | 12.3, 16 | ADR-15 |
| FR-AIU (7) | ai | 6.7 | — |
| FR-CFG (5) | platform | 17.2 | ADR-16 |
| NFR (27) | cross-cutting | 7.1, 16, 18 | ADR-08 |
| SEC (31) | cross-cutting | 5, 6.5, 9.2, 9.3, 15 | ADR-06, ADR-09, ADR-14 |
| ERR (14) | cross-cutting | 4, 7.1, 9.4, 16 | — |
| BR (25) | access, orchestration, release | 5.4, 7.2, 11.4 | ADR-06, ADR-07 |
| DATA (12) | all | 12 | ADR-18 |
| REL (15) | release | 11.4 | — |

### 21.2 Design risks and how they are handled

| Risk | Effect | Handling |
| --- | --- | --- |
| Copying workspace snapshots into sandboxes is slow for large repositories | Longer build and test runs | Exclude ignored paths; per-project dependency caches; measure in Phase 6 against NFR targets; incremental sync is a later option |
| Self-managed context compaction loses detail on long sessions | Weaker agent output late in sessions | Keep full history in DB; compaction threshold configurable; use provider-side context management when available |
| Docker Hub and other registries blocked in some networks | Sandbox images cannot be pulled | Images are built from a locally built base and pushed to a registry on the execution host; no runtime dependency on public registries |
| Execution host outage | Builds, tests, scans, parsing and PDF rendering stop | Health shows degraded; jobs queue and resume; UI remains usable for all other work |
| A model attempts actions outside its role | Unauthorized changes | Tools not offered are refused; offered tools are still checked per call; audited |

### 21.3 What I can verify in my own build environment

My workspace has JDK 25 available from the OS packages, a working Docker engine, and PostgreSQL 16 binaries (PostgreSQL 18 will be installed for tests). Public container registries are blocked there, so I will build sandbox images from a locally built Ubuntu base. Live Anthropic, GitHub and GitLab calls need your credentials (ASM-02); until then those adapters are verified by contract tests only and reported as `NOT_LIVE_VERIFIED`.

## Sources

Checked 2026-10-31.

- [Claude Managed Agents overview](https://platform.claude.com/docs/en/managed-agents/overview?ct=9564) — concepts, environments, beta header, data retention
- [Managed Agents self-hosted sandboxes](https://platform.claude.com/docs/en/managed-agents/self-hosted-sandboxes) — environment worker, outbound-only connectivity, limitations
- [Tool use with Claude](https://platform.claude.com/docs/build-with-claude/tool-use) — client tools and the `tool_use` / `tool_result` loop
- [Handle tool calls](https://platform.claude.com/docs/en/agents-and-tools/tool-use/handle-tool-calls) — stop reasons, strict tool use
- [Anthropic Java SDK](https://platform.claude.com/docs/en/cli-sdks-libraries/sdks/java) and [releases](https://github.com/anthropics/anthropic-sdk-java/releases)
- [Spring Boot 4.1.0 release](https://spring.io/blog/2026/06/10/spring-boot-4/), [Spring Boot 4.1.1 release](https://spring.io/blog/2026/08/20/spring-boot-4-1-1-available-now/), [Spring Boot versions and support dates, Oct 2026](https://www.issoh.co.jp/tech/details/5172/)
- [Spring Modulith 2.1 GA](https://spring.io/blog/2026/06/11/spring-modulith-2-1-ga-2-0-7-and-1-4-12-released/)
- [PostgreSQL versioning policy](https://www.postgresql.org/support/versioning)
