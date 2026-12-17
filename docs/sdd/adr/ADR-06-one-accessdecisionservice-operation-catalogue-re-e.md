# ADR-06: One `AccessDecisionService` + `Operation` catalogue, re-evaluated at every step; jobs never snapshot capabilities

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
BR-04, BR-06, SEC-03

## Decision
One `AccessDecisionService` + `Operation` catalogue, re-evaluated at every step; jobs never snapshot capabilities

## Alternatives rejected
Spring method security annotations alone (cannot cover jobs and tool calls)

## Consequences
Every new feature must add an `Operation`; build test enforces it
