# ADR-15: Audit: append-only grants + SHA-256 hash chain, serialized by an advisory lock

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
D-30

## Decision
Audit: append-only grants + SHA-256 hash chain, serialized by an advisory lock

## Alternatives rejected
Database triggers only; external log store

## Consequences
Audit writes are serialized (cheap at v1 volumes)
