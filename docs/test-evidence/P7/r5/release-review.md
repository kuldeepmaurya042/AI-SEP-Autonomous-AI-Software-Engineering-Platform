# AI-SEP v1 — Release Review Record (Phase 7, R5)

Date: 2026-11-23. Release candidate: `AI-SEP-0.1.0-SNAPSHOT.tar.gz` built from the Phase 7 code (commit tagged `phase7-rc1`), SHA-256 `35ef4f205033e6b76b4c750816742215fd20e69a31a6e321a8b15fdd9027cce8`. The ZAP retest ran on a package built from the same code before the last documentation edits (release notes); this final package was installed and restored again (`drill-release-candidate.out`: DRILL PASSED). Reviewer: the implementing agent; **decision: the sponsor**.

## SRS 12 acceptance criteria

| # | Criterion | Evidence | Status |
| --- | --- | --- | --- |
| 1 | Every Must requirement implemented and verified per the RTM | RTM 361 rows: 353 Verified. 8 Must rows are not fully verified, each for an external cause, none for a missing implementation: FR-AI-020 and FR-SCM-016 (live tests need credentials, ASM-02; the tests report `NOT_LIVE_VERIFIED`), FR-TST-008 and NFR-CMP-01 (Firefox/WebKit downloads refused; Chromium verified), FR-EXE-001 (rootless Podman needs cgroup v2), SEC-50 and SEC-52 (NVD/Trivy data unreachable; supplementary scans clean), NFR-SCL-01 (sponsor reading, OPEN-P6-01) | **Met with exceptions** listed for the sponsor |
| 2 | Full test suite passes on a clean build | `mvn clean verify` 2026-11-23: 378 backend tests, 0 failures, 0 errors, 3 skipped (live tests, criterion 4); 94 frontend tests; 90.4% line coverage, gate met; release profile licence check passed (`r5/full-build-summary.txt`) | **Met** |
| 3 | SEC-03 passes for all 32 capability combinations | `CapabilityMatrixIT.every32CapabilityCombinationIsEnforcedOnEveryAgentEntryPath`: 32 combinations × every capability-bound agent × 6 entry paths (direct API, Orchestrator request, crafted plan, job retry, tool call, background resume), ≥ 960 checks, passed in the final build | **Met** |
| 4 | Integrations without credentials reported `NOT_LIVE_VERIFIED` in the release notes | `docs/manuals/release-notes.md`, Integration status: Anthropic, GitHub/GitLab, ClamAV, SonarQube `NOT_LIVE_VERIFIED`; SMTP TLS modes and NVD/Trivy data stated as not exercised | **Met** |
| 5 | Phase 7 deliverables exist | Review plan; threat model review (R1); ZAP reports and triage, authorization probe (R2); secret scan, TLS and headers, systemd analysis (R3); dependency and image scans (R4); release notes, this record, release candidate with SBOM and checksums (R5) | **Met** |
| 6 | No Critical/High vulnerability unresolved | ZAP: two High alerts at low/medium confidence analysed as false positives (Z-04 stored XSS in a CSV download, Z-05 boolean SQLi caused by state change); no Critical. Dependency advisory scan and npm audit: none. Findings fixed in Phase 7: D-249, D-250, D-251, D-252, D-254. Retest on the release candidate: `r2/retest/` | **Met**, within the limits of criterion 1 (SEC-50/52) |

## Release candidate checks

| Check | Result |
| --- | --- |
| Install and restore on clean hosts | `run-drill.sh` on the final package: DRILL PASSED, restore 56 s from packages to ready, files identical, audit chain intact, execution host available |
| Service confinement in the shipped unit | `systemd-analyze security`: 1.4; no seccomp denials in the journal |
| Firewall refusals | 400 `REQUEST_REJECTED` with HSTS (`r2/retest/firewall-check.txt`) |
| Package contents | JAR, UI, scripts, units, SBOM, licences, Installation Guide, Administrator Manual, User Manual, Backup and Recovery Manual, API Reference, OpenAPI document, release notes |

## Open items for the sponsor

| Item | Needed | Blocks release? (recommendation) |
| --- | --- | --- |
| **Release decision and version 1.0.0** | Sponsor approval | Yes: the checkpoint itself |
| OPEN-P6-01 NFR-SCL-01 reading (one execution host per installation) | Decision | No, if the single-host reading is confirmed |
| OPEN-P6-05 ADR-17 generated client | Decision | No |
| OPEN-P6-03 scans of record with NVD/Trivy data | Network access or a mirror | Recommended before production use |
| OPEN-P6-02 Gradle install, OPEN-P6-04 rootless Podman | Access / a cgroup v2 host | No |
| OPEN-M18-01 AI-SEP licence text | Owner's legal review | Before distribution to third parties |
| Live verification with real Anthropic, GitHub/GitLab credentials (ASM-02) | Credentials | No (reported `NOT_LIVE_VERIFIED`); recommended before production use |
| RSK-26 / RSK-27 drills on VMs, 50 GB restore | Infrastructure | No |

## Recommendation

The release candidate meets the SRS acceptance criteria with the exceptions above, all of which have an external cause or need a sponsor decision. Recommended: approve the release as AI-SEP 1.0.0, with live credential verification and scans of record (OPEN-P6-03) done in the target environment before production use.
