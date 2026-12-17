# AI-SEP Phase 7 — Security and Release Review Plan (AISEP-RP-007 v1.0)

Date: 2026-11-23. Authorized by the sponsor's "Please continue" on 2026-11-23, in answer to the request for Phase 7 approval (D-248). Input: AI-SEP 0.1.0-SNAPSHOT at tag `phase6`, the Phase 6 test summary report (AISEP-TSR-006), SRS v1.0 (acceptance criteria, section 12), SDD v1.0 (section 15 security, section 19 verification).

## 1. Objective and exit criteria

Phase 7 decides whether AI-SEP v1 can be released, against the SRS acceptance criteria:

1. Every Must requirement implemented and verified per the RTM, or its exception explained.
2. The full test suite passes on a clean build.
3. SEC-03 passes for all 32 capability combinations.
4. Integrations without credentials are reported `NOT_LIVE_VERIFIED` in the release notes, not claimed.
5. The Phase 7 deliverables exist (below).
6. No unresolved Critical or High vulnerability.

Phase 7 ends with a release review record listing each criterion with its evidence, and a release candidate package. **Changing the version to 1.0.0 and declaring the release is the sponsor's decision**, taken at the end of Phase 7 (final approval checkpoint); nothing is pushed or published anywhere (Q40).

## 2. Stages

| Stage | Work | Evidence |
| --- | --- | --- |
| R1 Threat model review | Walk the SDD STRIDE table (15.2) and the LLM-specific threats; for every control, name the code that implements it and the test that proves it; anything without a test gets one or becomes a finding | `docs/test-evidence/P7/r1/threat-model-review.md` |
| R2 Dynamic testing | OWASP ZAP 2.17 (the platform's own image) against AI-SEP installed from the release package on a clean drill host: baseline scan unauthenticated, then an authenticated active scan as administrator and as a project user; triage every alert | `r2/` |
| R3 Secure code and configuration review | Static review of authentication, session, CSRF, access enforcement, file handling, sandbox hardening, secret handling; secret scan of the whole Git history; file permissions and systemd hardening of the installed package; security headers and TLS of the running service | `r3/` |
| R4 Dependency and image scans | Retry Dependency-Check and Trivy with their databases (OPEN-P6-03); supplementary GitHub-advisory scan and npm audit of the release candidate; scan the sandbox images | `r4/` |
| R5 Release review | SRS acceptance checklist; SEC-03 32-combination evidence; release notes with `NOT_LIVE_VERIFIED` integrations and known limitations; open issues and risks for the sponsor; release candidate package with checksums and SBOM; sync to the project folder | `r5/`, `docs/release/` |

## 3. Severity and handling

Findings use CVSS-style severity (Critical, High, Medium, Low, Informational). Critical and High are fixed in Phase 7 and retested; Medium is fixed unless the fix would change the design, in which case it is explained with alternatives for the sponsor first; Low and Informational are fixed when cheap or recorded with a reason. Every finding and its decision goes into the decision log.

## 4. Constraints

- No external targets: ZAP scans only the drill host on the isolated drill network (D-167).
- Secrets never appear in evidence; tokens and passwords in logs are redacted.
- No push to any external repository (Q40). Production deployment is out of v1 scope.
