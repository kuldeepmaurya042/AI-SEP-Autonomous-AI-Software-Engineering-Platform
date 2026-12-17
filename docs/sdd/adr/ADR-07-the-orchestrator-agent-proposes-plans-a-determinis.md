# ADR-07: The Orchestrator agent proposes plans; a deterministic Java engine validates and runs them

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
A model must never skip checkpoints or widen scope

## Decision
The Orchestrator agent proposes plans; a deterministic Java engine validates and runs them

## Alternatives rejected
Letting the model drive delegation directly

## Consequences
Plans are data; checkpoints and limits are code
