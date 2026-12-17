# AI-SEP Release Notes — version 1.0 (release candidate)

Release candidate of 2026-11-23, built from the code at the end of Phase 7 (security and release review). Package version string: `0.1.0-SNAPSHOT` until the sponsor approves the release; the approved release is rebuilt unchanged as `1.0.0`.

## What AI-SEP is

A self-hosted platform that turns requirements into delivered software with AI agents: Requirements Analyst, Orchestrator, Architect, Developer, Tester, Security Tester and Documentation agent. Every agent works under the rights of the person who started it; every step is authorized again, audited and, in approval-based projects, stops at human checkpoints. Builds, tests and scans run in hardened sandboxes on a separate execution host.

## Contents of the package

`ai-sep.jar` (Java 25, Spring Boot 4.1), the React user interface inside it, the deployment scripts (install, upgrade, backup, restore, audit archive, execution host setup), systemd units, the SBOM (`sbom/ai-sep.cdx.json`), third-party licences, and the manuals: Installation and Deployment Guide, Administrator Manual, User Manual, Backup and Recovery Manual, API Reference with the OpenAPI document, and these notes.

## Requirements

Application server: Ubuntu 26.04 LTS or 24.04 LTS (24.04 not exercised in the drills), OpenJDK 25, PostgreSQL 18 (same host or another host with TLS `verify-full`). Execution host: Docker Engine, or Podman 4.9+ (rootful, or rootless on a cgroup v2 host). Optional: Anthropic API key, SMTP server, ClamAV, SonarQube, GitHub App or GitLab token.

## Integration status

Integrations that could not be verified against the real service in this build environment are reported as `NOT_LIVE_VERIFIED` (SRS BR-32). They are implemented and tested against simulators or recorded responses, and each has a live test that runs when credentials are configured.

| Integration | Status | Verified against |
| --- | --- | --- |
| Anthropic Claude API (Messages, streaming, tools) | `NOT_LIVE_VERIFIED` | WireMock simulator and recorded streams (contract tests incl. 429, overload, 5xx, timeouts, malformed streams, refusals); live test `AnthropicLiveIT` runs with `AISEP_ANTHROPIC_API_KEY` (FR-AI-020) |
| GitHub (App) and GitLab (token) | `NOT_LIVE_VERIFIED` | Recorded-format REST responses and a local smart-HTTP Git server; live test `ScmLiveIT` runs with test credentials (FR-SCM-016) |
| ClamAV | `NOT_LIVE_VERIFIED` | clamd protocol stand-in (FR-DOC-005, RSK-15) |
| SonarQube | `NOT_LIVE_VERIFIED` | Test connection and issue import against a WireMock simulation of the SonarQube Web API |
| SMTP | Verified with plain SMTP against a local SMTP test server (protocol-level); STARTTLS and implicit TLS not exercised | SEC-60 |
| Dependency-Check and Trivy vulnerability data | Tools run; vulnerability databases unreachable from the build environment, so scans of record need a host with NVD and Trivy DB access or a mirror (OPEN-P6-03) | Supplementary GitHub-advisory scan of the SBOM and npm audit: no findings |
| OWASP ZAP | Verified live (baseline and authenticated active scans, also against AI-SEP itself in Phase 7) | — |
| Docker Engine execution host | Verified live, mutual TLS | — |
| Podman execution host | Verified live rootful behind stunnel; rootless needs cgroup v2 (OPEN-P6-04) | — |
| PostgreSQL 18, remote with `verify-full` | Verified live, incl. backup, PITR and restore | — |

## Verification summary

- Phase 6 system testing on the installed package: 361 requirements in the RTM, 353 verified, the rest partly verified or blocked by the external causes above; performance, capacity, reliability, recovery and accessibility targets met (Phase 6 test summary report).
- Phase 7 security review: threat model controls all mapped to tests; OWASP ZAP scans with and without authentication; authorization probe; secret scan of the whole history; TLS and header check; systemd confinement; dependency advisory scan. No Critical or High vulnerability open. See `docs/test-evidence/P7/`.

## Changes in Phase 7

- Requests refused by the HTTP firewall answer 400 Problem Details instead of 403 and no longer write an error line each (D-250).
- Malformed multipart uploads, unparseable query strings and NUL characters in input answer 400 instead of 500 (D-252, D-254).
- Tighter systemd confinement of the service: system call filter, kernel log and process protection (D-249).
- Sandbox base images apply all published Ubuntu updates when built (D-251).

## Known limitations

- One execution host per installation (NFR-SCL-01 reading awaiting the sponsor, OPEN-P6-01).
- Browser compatibility verified on Chromium only; Firefox and WebKit could not be downloaded in the build environment (RSK-18).
- The Content-Security-Policy allows inline styles for the UI's styling engine (D-253, RSK-30).
- The frontend's API modules are hand-written, checked against the OpenAPI document by a contract test (OPEN-P6-05).
- Restore of 50 GB within 2 hours is extrapolated from a measured 2.9 GB restore (RSK-27); drills ran on systemd containers, not VMs (RSK-26).
- AI-SEP is open source under the Apache License 2.0 (`LICENSE`, `NOTICE`).

## Upgrading

From any earlier build: `install.sh --upgrade` after a backup (Installation Guide 8). Database migrations run at start; the upgrade from the m18 build was verified with data intact.
