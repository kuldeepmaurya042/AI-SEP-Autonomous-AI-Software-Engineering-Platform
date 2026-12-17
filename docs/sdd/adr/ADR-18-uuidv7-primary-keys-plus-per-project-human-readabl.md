# ADR-18: UUIDv7 primary keys plus per-project human-readable keys

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
Index-friendly, non-guessable IDs; readable references in documents

## Decision
UUIDv7 primary keys plus per-project human-readable keys

## Alternatives rejected
Sequential IDs (enumerable); UUIDv4 (index fragmentation)

## Consequences
Two identifiers per business entity
