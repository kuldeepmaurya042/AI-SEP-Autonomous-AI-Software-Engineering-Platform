# ADR-17: React + MUI + TanStack Query, client generated from OpenAPI, SSE for live updates

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
D-32, D-33; MUI accessibility

## Decision
React + MUI + TanStack Query, client generated from OpenAPI, SSE for live updates

## Alternatives rejected
Mantine (smaller accessibility track record); WebSockets (bidirectional not needed)

## Consequences
API changes regenerate the client in the build
