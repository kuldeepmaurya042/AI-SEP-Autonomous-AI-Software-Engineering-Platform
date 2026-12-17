# ADR-09: All Git work in the JAR with JGit; sandboxes get file snapshots; tokens never enter sandboxes

- **Status:** Accepted (AISEP-SDD-001 v1.0, approved 2026-10-31)
- **Deciders:** Project sponsor (approval), Chief Software Architect (proposal)

## Context and reasons
Strictest reading of FR-SCM-008/009; JGit runs no hooks

## Decision
All Git work in the JAR with JGit; sandboxes get file snapshots; tokens never enter sandboxes

## Alternatives rejected
Git CLI in sandboxes with an injected credential helper

## Consequences
Snapshot copy cost per run; dependency caches offset it
