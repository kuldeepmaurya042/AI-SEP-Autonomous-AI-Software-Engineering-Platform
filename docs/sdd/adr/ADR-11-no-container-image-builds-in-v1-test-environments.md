# ADR-11: No container image builds in v1; test environments use runtime profiles

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
Image builds need privileged builders; runtime profiles cover Java, Node, Python, static and common databases

## Decision
No container image builds in v1; test environments use runtime profiles

## Alternatives rejected
Rootless BuildKit in a sandbox (revisit in v1.x)

## Consequences
Custom-Dockerfile projects are tested via the closest profile, stated in reports
