# ADR-10: Parsing, OCR and PDF/diagram conversion run in sandboxes

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
ISS-12; parser exploits stay off the app server; copyleft tools stay out of the JAR

## Decision
Parsing, OCR and PDF/diagram conversion run in sandboxes

## Alternatives rejected
In-process Tika parsing and Java PDF renderers

## Consequences
Uploads and renders depend on the execution host being up
