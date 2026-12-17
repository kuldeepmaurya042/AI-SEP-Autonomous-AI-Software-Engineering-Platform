# Phase 6 S4 — Performance and capacity on the installed package

**Setup (2026-11-16 to 2026-11-18).** `DRILL_MODE=perf e2e/drill/run-drill.sh` installed the release package on a clean Ubuntu 26.04 host (`app1`: systemd, PostgreSQL 18, HTTPS, 2 CPUs shared with the load generator). `e2e/perf/perf.cjs setup` then created the data through the API: the first administrator (with MFA), 100 users who each set their own password, 50 projects with 4 members each, approved requirement-document opt-ins and a document, and 4 baselined projects with a build command (`sleep 45`). The AI provider was a WireMock simulator of the Anthropic Messages API on app1's loopback (ASM-02: no real key). For the run the per-address sign-in limit was raised, because every virtual user signs in from the one load machine.

Sandboxes ran on the build host's Docker engine, reached with mutual TLS. The drill's own execution host is a container inside a container, on a cgroup v1 kernel, and cannot set CPU limits, so the engine refused every sandbox (D-241). On the build host's engine, the kernel enforced the limits on the sandboxes (`sandbox-inspect.txt`): CPU quota 2 CPUs, memory 2 GiB, 512 processes, read-only root, all capabilities dropped, `no-new-privileges`, user 10001, an internal per-run network, and correlation, run and project labels.

| Requirement | Target | Measured | Result |
| --- | --- | --- | --- |
| NFR-PERF-01 API latency, 100 concurrent users (k6, 5 min) | p95 ≤ 300 ms, p99 ≤ 1 s | reads p95 66 ms, p99 135 ms; writes p95 69 ms, p99 111 ms; 439 req/s, 0 errors (`k6-api.txt`) | Pass, after a fix (D-238): the first run measured p95 506 ms |
| NFR-PERF-02 page load at 20 Mbps (CDP throttling, cache off, 5 runs) | first load ≤ 2.5 s, navigation ≤ 1 s | first contentful paint 596–692 ms; navigation 168–200 ms | Pass |
| NFR-PERF-03 SSE event delay | p95 ≤ 2 s | p95 107 ms (job events timed against their server time) | Pass |
| NFR-PERF-04 job claimed after a slot frees (12 builds, limit 4) | p95 ≤ 5 s | p95 114 ms (8 waiting jobs: 9–114 ms); all 12 builds succeeded | Pass |
| NFR-PERF-05 50 MB upload accepted and queued | ≤ 10 s | 648–783 ms (3 uploads, 201, parse PENDING) | Pass |
| NFR-CAP-01 1 h: 100 users, 50 projects, 10 agent sessions, 4 builds | no errors attributable to AI-SEP | Run 1 found deadlocks (6 HTTP 500s, 1 failed job, 2 lost notifications), fixed (D-239). **Run 2:** 3,600 s; 10 sessions and 4 builds held throughout; 850 sessions completed, 296 builds succeeded, 1,160 jobs and none failed; k6 1,569,708 requests, all checks passed, reads p95 78 ms, writes p95 84 ms; no ERROR in the application log; 4 deadlocks retried successfully | Pass |

Files: `measure.json`, `measure.out`, `k6-api.*`, `capacity-run1/` (with the errors), `capacity-run2/` (clean), `sandbox-inspect.txt`.
