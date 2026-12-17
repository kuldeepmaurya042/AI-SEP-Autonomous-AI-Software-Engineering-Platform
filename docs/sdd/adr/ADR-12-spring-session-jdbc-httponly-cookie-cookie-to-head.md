# ADR-12: Spring Session JDBC, HttpOnly cookie, cookie-to-header CSRF

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
FR-AUTH-002/003, FR-USR-006 (revoke all sessions)

## Decision
Spring Session JDBC, HttpOnly cookie, cookie-to-header CSRF

## Alternatives rejected
JWT in browser storage (forbidden by spec §5)

## Consequences
Session table housekeeping job
