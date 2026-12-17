# ADR-08: PostgreSQL job queue: `SKIP LOCKED`, leases, `LISTEN/NOTIFY`, step journal

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
D-34; durable, transactional with business data

## Decision
PostgreSQL job queue: `SKIP LOCKED`, leases, `LISTEN/NOTIFY`, step journal

## Alternatives rejected
External broker (forbidden for v1); in-memory executors (lose work on restart)

## Consequences
Queue throughput bounded by DB; ample for D-12 load
