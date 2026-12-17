# AI-SEP — Autonomous AI Software Engineering Platform

**AI-SEP (Autonomous AI Software Engineering Platform)** is an open-source, self-hosted platform that takes software from requirements to a tested, documented release with a team of AI agents, under human control. Teams upload or write their requirements; AI agents analyse them, ask clarifying questions, design the architecture, write the code, test it, review its security and write the documentation, while people approve each stage. Built with Java 25, Spring Boot 4, PostgreSQL 18, React and the Anthropic Claude API.

> Status: **release candidate 1 of version 1.0**, fully tested on the installed package (see [Verification](#verification)). Some integrations are not yet verified against the live services; see [Integration status](docs/manuals/release-notes.md#integration-status).

## What AI-SEP does

- **Requirements to release, end to end.** Requirements intake (Markdown, Word, PDF, Excel, PowerPoint, scans with OCR), clarification questionnaires, approved requirement baselines and change requests, architecture with ADRs, development plans, code in Git, tests and coverage, defects, security testing, generated documents (24 types: SRS, SDD, test plan, test report, security assessment, user manual and more), traceability matrix, release readiness and release packages.
- **Seven AI agents with clear roles:** Requirements Analyst, Orchestrator, Architect, Developer, Tester, Security Tester and Documentation agent. Each agent works with the rights of the person who started it, and only with the tools of its role.
- **Humans stay in control.** Approval-based or fully autonomous projects; approval checkpoints per stage; destructive operations (force-push, deleting branches or evidence, deploying outside the sandbox) always need an explicit human authorization; budgets, step limits and a fix-loop limit; nothing is sent to the AI provider until an administrator approves cloud AI for the project.
- **Safe code execution.** Builds, tests and scans run in hardened, network-isolated sandboxes (Docker or Podman) on a separate execution host, never on the application server.
- **Security and audit by design.** Two-step verification, deny-by-default access control checked at every step of every job, encrypted credentials with key rotation, an append-only hash-chained audit log, OWASP ZAP, SonarQube, Dependency-Check and Trivy integration.
- **Traceability.** Every requirement is traced to design, code, tests, results and defects.

## Architecture

A modular monolith (Spring Modulith) with a React user interface, PostgreSQL for all state, a job queue for long-running work, and an AI gateway to the Anthropic Messages API with retries, rate limits and budgets. Sandboxed work runs on an execution host reached over mutual TLS. Details: [Software Design Document](docs/sdd/AISEP-SDD-001_v1.0.md) and its [ADRs](docs/sdd/adr/).

| Layer | Technology |
| --- | --- |
| Backend | Java 25, Spring Boot 4.1, Spring Modulith, Spring Security, Spring JDBC, Flyway |
| Frontend | React 19, TypeScript, MUI 9, Vite, Vitest |
| Database | PostgreSQL 18 |
| AI | Anthropic Claude API (Messages, streaming, tool use) |
| Execution | Docker Engine or Podman over mutual TLS; OWASP ZAP, SonarQube, OWASP Dependency-Check, Trivy |

## Getting started

- **Try it from source** on Windows, macOS or Linux: [developer setup](docs/manuals/developer-setup.md) (JDK 25, Maven, Node.js 22 or newer, PostgreSQL 18).
- **Install it on a server** (Ubuntu 26.04 LTS): [Installation and Deployment Guide](docs/manuals/installation-guide.md). Build the release package with `mvn -Prelease verify` in `source/`.

```bash
cd source
mvn clean verify        # full build: backend and frontend tests, coverage gate, packaging
```

## Documentation

| Document | For |
| --- | --- |
| [User Manual](docs/manuals/user-manual.md) | People working in projects |
| [Administrator Manual](docs/manuals/administrator-manual.md) | Administrators and operators, with the configuration reference |
| [Installation and Deployment Guide](docs/manuals/installation-guide.md) | Installing, upgrading, execution host setup |
| [Backup and Recovery Manual](docs/manuals/backup-and-recovery.md) | Backups, point-in-time recovery, restore |
| [API Reference](docs/manuals/api-reference.md) | The REST API (OpenAPI 3.1 document generated from the code) |
| [Release notes](docs/manuals/release-notes.md) | What is in this version, integration status, known limitations |
| [Software Requirements Specification](docs/srs/AISEP-SRS-001_v1.0.md) | What AI-SEP must do (361 requirements) |
| [Software Design Document](docs/sdd/AISEP-SDD-001_v1.0.md) | How it is built |
| [Requirements Traceability Matrix](docs/traceability/RTM.csv) | Requirement → design → code → test → status |

## Verification

- 378 backend tests (unit, integration on PostgreSQL 18, sandbox, architecture and source rules) and 94 frontend tests; 90.4% line coverage.
- System tests on the installed package: performance, one-hour capacity run, crash and provider-outage recovery, backup, point-in-time recovery, upgrade, accessibility (WCAG 2.1 AA, 75 screens, 0 violations).
- Security review: threat model mapped to tests, OWASP ZAP scans with and without authentication, authorization probe, secret scan, dependency advisory scan.

Reports: [Phase 6 test summary](docs/test-evidence/P6/PHASE6_TEST_SUMMARY_REPORT.md), [Phase 7 security and release review](docs/test-evidence/P7/r5/release-review.md).

## Project history

AI-SEP was specified, designed, implemented and tested in phases, with every decision recorded: [decision log](docs/project-control/DECISION_LOG.md), [risk register](docs/project-control/RISK_REGISTER.md), [open issues](docs/project-control/OPEN_ISSUES.md), [implementation status](docs/project-control/IMPLEMENTATION_STATUS.md).

## Contributing and security

Contributions are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md). Please report vulnerabilities privately as described in [SECURITY.md](SECURITY.md), not in public issues.

## Licence

Copyright 2026 Kuldeep Maurya. Licensed under the [Apache License 2.0](LICENSE). Third-party components keep their own licences (generated list in the release package).

**Keywords:** AI software engineering platform, autonomous AI agents, multi-agent software development, AI code generation, requirements engineering, SDLC automation, AI-driven testing, DevSecOps, Claude API, Anthropic, Spring Boot, React, self-hosted, open source.
