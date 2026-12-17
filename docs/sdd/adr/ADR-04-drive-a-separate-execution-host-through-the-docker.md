# ADR-04: Drive a separate execution host through the Docker API over mutual TLS (docker-java); Podman through a TLS proxy

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
D-01, D-04; no untrusted code on the app server

## Decision
Drive a separate execution host through the Docker API over mutual TLS (docker-java); Podman through a TLS proxy

## Alternatives rejected
SSH to the host (harder to stream and limit); Kubernetes (new runtime dependency)

## Consequences
Execution host setup script is part of delivery
