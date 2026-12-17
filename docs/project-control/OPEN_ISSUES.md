# AI-SEP — Open issues

Source: AISEP-SRS-001 v0.9, section 3.2. Each issue carries a proposed resolution that the SRS already applies.
All 16 were resolved as proposed when the sponsor approved SRS v1.0 on 2026-10-31.

| ID | Issue | Proposed resolution | Status |
| --- | --- | --- | --- |
| ISS-01 | Single AI provider: a project without opt-in can use no AI | Non-AI features stay available; AI actions disabled with reason | Resolved (SRS 1.0) |
| ISS-02 | Opt-in granularity | Two scopes (requirements & documents; source code), owner requests, admin approves after disclosure | Resolved (SRS 1.0) |
| ISS-03 | Agent runtime with self-hosted execution | Provider-neutral SRS; SDD to recommend Messages API agent loop in AI-SEP for v1, Managed Agents later (ADR) | Resolved (SRS 1.0) |
| ISS-04 | Sandbox network vs dependency downloads | No network by default; registry allowlist via egress proxy | Resolved (SRS 1.0) |
| ISS-05 | Mandatory stages and limited-scope status | Owner declares target scope; in-scope stages mandatory; DELIVERED_LIMITED_SCOPE end state | Resolved (SRS 1.0) |
| ISS-06 | Approval authority and ownership edge cases | Owner approves; admin override with justification; transfer by acceptance or admin reassign; FROZEN on owner deactivation | Resolved (SRS 1.0) |
| ISS-07 | Approval vs stage capability | Approval is a project-role act; Viewers never approve | Resolved (SRS 1.0) |
| ISS-08 | Revocation during a running job | CANCELLED_PERMISSION at next check (≤ 1 tool step or 30 s) | Resolved (SRS 1.0) |
| ISS-09 | Requirements Analyst outputs | Analysis, questionnaire, registers, baseline and CSV/XLSX/MD export; formatted SRS needs Architect or Documentation | Resolved (SRS 1.0) |
| ISS-10 | Multi-perspective analysis without capabilities | Checklist lenses producing questions only | Resolved (SRS 1.0) |
| ISS-11 | AI usability/manual testing | AI-HEURISTIC vs HUMAN-EXECUTED labels | Resolved (SRS 1.0) |
| ISS-12 | Parsing untrusted files | Parsing sandbox on execution host; UNSCANNED flag when ClamAV absent | Resolved (SRS 1.0) |
| ISS-13 | Read-only testers writing scripts | Test-assets area in AI-SEP, not the repository | Resolved (SRS 1.0) |
| ISS-14 | Budget exhausted mid-run | PAUSED_BUDGET at next step boundary | Resolved (SRS 1.0) |
| ISS-15 | Retention and deletion | Owner archives, admin hard-deletes; audit never deleted, retention configurable | Resolved (SRS 1.0) |
| ISS-16 | Commit identity | Bot author plus AI-SEP user/project/job trailers | Resolved (SRS 1.0) |

## Raised during implementation

| ID | Issue | Proposed resolution | Status |
| --- | --- | --- | --- |
| OPEN-M3-01 | The exact names of the 13 project-workspace sections of master spec §17.3 are not in the project folder | Built with the list in D-76; sponsor to confirm or send the §17.3 list, and the section list (one file, `frontend/src/features/projects/sections.ts`) will be aligned | Open — awaiting sponsor |
| OPEN-M6-01 | FR-DOC-005 asks for uploader and admin notification of infected files; the uploader gets the reason in the response and an audit record is written, but admin notifications need the notification module | Deliver admin notification from the `DOCUMENT_INFECTED` audit event in M17 | Closed in M17: administrators and the uploader receive an in-app notification (and an e-mail when opted in) from the `DOCUMENT_INFECTED` audit record (D-190; IntakeIT) |
| OPEN-M10-01 | A hard delete removes database rows and (since M10) repositories and working copies, but not other stored files (uploaded documents, run logs and reports in artifact storage) | Each module listens to `ProjectDeleted` and removes its files; to be added module by module, at the latest in the Phase 7 security review | Closed — Phase 6 (D-216): a hard delete now removes the project's files in every storage area; ProjectHardDeleteIT checks it |
| OPEN-M11-01 | The architecture artifact types are a working list of 14 (D-138); the master specification's exact list is not in the project folder | Sponsor to confirm or send the list; one enum (`ArchitectureArtifactType`) and the frontend labels change | Open — awaiting sponsor |
| OPEN-M17-01 | The exact 12 admin indicators of master spec §17.1 and 10 user panels of §17.2 are not in the project folder | Built with the working lists in D-189; sponsor to confirm or send §17.1/§17.2, and each indicator or panel (one class each) will be aligned | Open — awaiting sponsor |
| OPEN-M18-01 | AI-SEP's own licence text (`deployment/AI-SEP-LICENSE.txt`, shipped as `LICENSES/AI-SEP-LICENSE.txt`) is a proprietary template drafted during M18, not reviewed by a lawyer; the owner's legal name is a packaging parameter (`AISEP_LICENCE_OWNER`) | Owner and legal counsel to review or replace the text and give the licensor name before the first release that leaves the project team (Phase 7) | Closed 2026-12-17: the owner publishes AI-SEP as open source; licensed under Apache-2.0 (`LICENSE`, `NOTICE`, D-257) |
| OPEN-P6-01 | NFR-SCL-01 says execution hosts are scaled by configuration. v1 supports one execution host per installation, scaled up and moved by configuration (D-223); distributing runs over several hosts is not designed | Sponsor to confirm the v1 reading, or approve a design change (multi-host scheduling) for a later version | Open — awaiting sponsor |
| OPEN-P6-02 | FR-EXE-010 Gradle: the Java image installs Gradle only from a checksum-verified official distribution fetched on the build host (D-225). services.gradle.org is blocked from the build workspace, so a real Gradle install has not been exercised here | Run `GRADLE_VERSION=<9.1.0 or later> deployment/images/java/prepare-gradle.sh` and `build-images.sh` on a host that reaches services.gradle.org, or allowlist services.gradle.org for this workspace so it can be verified in Phase 6 | Open — needs network access |
| OPEN-P6-03 | SEC-50, SEC-52: Dependency-Check and Trivy need vulnerability databases (NVD API, ghcr.io Trivy DB) that the build workspace cannot reach. A supplementary scan against the GitHub Advisory Database plus npm audit ran and is clean after three dependency fixes (D-236); image scans could not run | Supply an NVD API key (or an NVD mirror) and an offline Trivy database (`TRIVY_CACHE_DIR`), or allowlist services.nvd.nist.gov and ghcr.io, then run Dependency-Check on the JAR and `deployment/images/scan-images.sh` | Open — needs database access |
| OPEN-P6-04 | FR-EXE-001: rootless Podman sandboxes have not run here. The test hosts are containers on a cgroup v1 kernel: no cgroup controllers can be delegated, and rootless networking (passt) cannot create a tap device. Rootful Podman is fully verified (D-243), and the rootless setup works (API rootless over mTLS, images loaded) | Run `setup.sh --engine podman` on a VM or physical host with cgroup v2, then SandboxIT with `AISEP_TEST_DOCKER_HOST` pointing at it | Open — needs a cgroup v2 host |
| OPEN-P6-05 | ADR-17 says the frontend's API client is generated from the OpenAPI document. It is hand-written (typed modules, `frontend/src/api/`), because the document only exists since S7 (D-246). A build-time contract test against the generated document now catches endpoint drift, but not field-level type drift | Sponsor to choose: (a) keep the hand-written modules with the contract test and amend ADR-17, or (b) generate types with openapi-typescript and migrate the modules in a later version | Open — awaiting sponsor |
