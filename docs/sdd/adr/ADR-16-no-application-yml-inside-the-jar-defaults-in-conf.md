# ADR-16: No `application.yml` inside the JAR; defaults in `@ConfigurationProperties`; one external file

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
D-44, CON-05

## Decision
No `application.yml` inside the JAR; defaults in `@ConfigurationProperties`; one external file

## Alternatives rejected
Packaged defaults file plus external override (two files)

## Consequences
Configuration reference generated from the property records
