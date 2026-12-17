# ADR-01: Modular monolith: one Maven project, 24 Spring Modulith modules, one JAR

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
CON-05, D-44; module rules verified by tests

## Decision
Modular monolith: one Maven project, 24 Spring Modulith modules, one JAR

## Alternatives rejected
Multi-module Maven build (more ceremony, same JAR); microservices (forbidden)

## Consequences
Boundaries rely on tests, not the compiler; Modulith verification runs every build
