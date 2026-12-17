# Phase 6 S5 — Reliability fault injection on the installed package

Same installation, data and simulator as S4.

**NFR-REL-01, restart recovery** (`e2e/perf/reliability.cjs kill`). With 10 jobs running (4 builds of 45 s, 6 agent sessions with 40 s model turns), the JAR was killed with `kill -9`. systemd restarted it, and it was ready 23 s later.
- **Run 1 (`kill-run1.out`): defect.** The six sessions resumed and completed. The four builds were reclaimed after their lease expired and ran again with the same run, but the first attempt's sandbox network and container were still on the execution host. The engine refused ("network … already exists"), and the containers were left over.
- **Fix (D-242).** A run that starts again first removes its earlier attempt's containers and network (SandboxIT.aRunStartedAgainAfterACrashReplacesItsEarlierAttempt).
- **Run 2 (`kill.out`): pass.** All 10 jobs resumed on their second attempt and succeeded, the last 96 s after the restart (limit 2 min). One sandbox run per job, no sandbox container left over. No pushes or pull requests are involved in these jobs; duplicate pushes and pull requests are prevented by idempotency keys (JobQueueIT, LocalRepositoryIT, RemoteProvidersIT).

**NFR-REL-02, provider outage** (`reliability.cjs outage`). The simulator answered 529 Overloaded for 600 s while 5 agent sessions ran.
- Each session retried 4 times with backoff (20 `agent.retry` events), then paused 27 s into the outage: session `PAUSED_PROVIDER`, job `PAUSED_BLOCKED`, cause "The AI provider is unavailable (OVERLOADED) after retries with backoff. Resume the session when the provider is back." Before the fix (D-240), a session failed in this case.
- They stayed paused for the rest of the outage. Once the provider was back they were resumed, and all 5 completed. No job was lost.
