# AI-SEP — Phase 1 specification analysis (record)

Date: 2026-10-31. Status: complete; all questions answered by the sponsor the same day (see `../project-control/DECISION_LOG.md`).

## Summary of the analysis delivered

- **Understanding:** self-hosted platform where an admin grants five agent capabilities (Architect, Developer, Tester, Security Tester, Documentation) per user; an Orchestrator runs permitted work through clarification, design, development, testing, security, documentation and release, in Autonomous or Approval-Based mode, against GitHub, GitLab or local Git. One Spring Boot 4 / Java 25 JAR, React UI bundled, PostgreSQL, one external `application.yml`.
- **Contradictions found:** single JAR vs sandboxed execution (C1); external security/processing tools (C2); autonomous flow vs missing capabilities (C3); clarification vs capability gating (C4); Orchestrator without a flag (C5); private projects vs project_members (C6); project roles vs two user types (C7).
- **Ambiguities found:** destructive operations, deployment scope, AI manual/usability testing, tester environments, password reset, templates, scale, cost source, tenancy, audit immutability (A1–A10).
- **Verified facts used:** Claude Managed Agents is beta (`managed-agents-2026-04-01` header), multi-agent/outcomes/memory are research preview, create endpoints limited to 60 requests/min per organization, not ZDR/HIPAA-eligible, supports cloud or self-hosted environments; Spring Boot 4.1 GA June 2026, 4.0 OSS support ends 2026-12-31.
- **Questionnaire:** 41 questions (Q1–Q11 architecture-blocking, Q12–Q30 SRS, Q31–Q41 defaults). All answered; see D-01 to D-41, plus clarifications D-42 to D-51.

## Sources

- https://platform.claude.com/docs/en/managed-agents/overview
- https://www.herodevs.com/blog-posts/spring-boot-versions-eol-dates-and-latest-releases-april-2026
- https://www.issoh.co.jp/tech/details/5172/
