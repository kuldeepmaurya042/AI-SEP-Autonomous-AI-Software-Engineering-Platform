# ADR-05: Agent loop inside AI-SEP on the Messages API with client tools; Managed Agents as a later provider

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
Per-tool authorization in our code; GA API; content gate before every call; one retention regime

## Decision
Agent loop inside AI-SEP on the Messages API with client tools; Managed Agents as a later provider

## Alternatives rejected
Managed Agents now (beta, server-side transcripts, multi-agent in research preview)

## Consequences
AI-SEP owns context management and tool execution
