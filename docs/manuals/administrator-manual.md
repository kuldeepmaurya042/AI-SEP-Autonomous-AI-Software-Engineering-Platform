# AI-SEP Administrator Manual

Version 0.1.0 (Phase 6). This manual is for administrators of an installed AI-SEP system: the people who hold the `ADMIN` role and the operators who run the servers. Installing and upgrading are in the *Installation and Deployment Guide*; backups and restores are in the *Backup and Recovery Manual*. Every behaviour described here is what the software does as built; where a decision record explains it, the record is named (D-nnn, in `docs/project-control/DECISION_LOG.md`).

## 1. Administration at a glance

Administrators see a second menu bar: **Dashboard, Users, Audit, Governance, AI, Execution, Security, Settings, Integrations, Templates**.

| You want to | Go to |
| --- | --- |
| See system health, running work, queues and spend | Dashboard (§2) |
| Create accounts, reset passwords or two-step verification, grant agent capabilities | Users (§3) |
| Approve cloud AI for a project, set approval checkpoints, edit disclosure text | Governance (§5) |
| Approve AI models, set prices and budgets, edit agent definitions | AI (§6) |
| Register sandbox images, allow dependency downloads, decide about unscanned uploads | Execution (§7) |
| Enforce two-step verification, rotate the master key, connect SonarQube | Security (§8) |
| Change runtime settings (password policy, limits, e-mail, retention, organization) | Settings (§9) |
| Check that external services answer | Integrations (§10) |
| Upload document templates | Templates (§11) |
| Search, export and verify the audit log; see archives | Audit (§12) |

An administrator is not automatically allowed to run AI agents. To run one, grant yourself the capability under Users (it is audited like any other grant).

Administration pages need, besides a signed-in administrator session, a second cookie that AI-SEP sets at sign-in for administrators only (`SameSite=Strict`, path `/api/v1/admin`). If you open an administration page from a link in another site or an e-mail, sign in again or reload from the AI-SEP address bar.

## 2. Dashboard

The administrator dashboard shows twelve indicators, refreshed every minute: **Users** (administrators, locked, deactivated, without two-step verification, signed in in the last 24 h), **Projects**, **Jobs** (running, paused, succeeded and failed in the last 24 h), **Agent sessions**, **Pending approvals**, **Opt-in requests**, **AI usage this month**, **Execution host**, **Security events (24 h)** (denied actions, failed sign-ins, lockouts), **Uploads (30 days)** (including infected uploads), **Notifications (24 h)** and **Artifact storage** (volume size and free space). Use it as the first stop when users report that work is not starting: many queued jobs of one class mean the concurrency limit for that class (§9) is reached; an unavailable execution host means builds, tests, scans and document rendering wait (§7).

## 3. Users and capabilities

### 3.1 Accounts

There is no self-registration. Only administrators create accounts (**Users**, create a user: username, e-mail, display name, role `USER` or `ADMIN`, and optionally **Require two-step verification**). For the first password choose **Show a temporary password** (shown once; the person must change it at first sign-in) or, when e-mail is configured (§9), **E-mail a set-password link** (valid for `aisep.security.invitation-token-ttl`, 72 h).

On a user's page you can:

- **Save changes** to name, e-mail and role.
- **Reset password**: issues a new temporary password, shown once, and ends the person's sessions.
- **Reset two-step verification**: removes the person's authenticator and recovery codes; they enrol again at the next sign-in.
- **Deactivate** / **Activate**: a deactivated account cannot sign in, and every job it requested stops at its next step (the rights are checked again at every step). Projects it owns are frozen until you assign a new owner (§4).
- **Lock** an account (the person is signed out at once and cannot sign in until unlocked) and **Unlock** it, also when it was locked after too many failed sign-ins (that lock ends by itself after the lock duration, §9).
- See the person's **Activity** (their audit records).

Accounts are never deleted, so that audit records keep their actor.

### 3.2 Agent capabilities

Five capabilities decide which AI agents a person may run: **Architect, Developer, Tester, Security Tester, Documentation**. The Orchestrator and the Requirements Analyst need none. Grant or revoke them on the user's page under **Agent capabilities**. A revocation takes effect at the next step of any running work: the job is stopped with "permission withdrawn". Only an active, unlocked administrator can grant a capability (D-232).

## 4. Projects as an administrator

Administrators can open every project read-only (each opening is audited) and, on a project's Overview:

- **Assign new Owner** (directly, without the recipient's acceptance), for example when the owner left;
- **Archive** and **Restore** a project;
- **Delete permanently** (hard delete): removes the project's data and files except its audit records, after you type a reason. This cannot be undone outside a restore from backup.
- On **Approvals**, give an **Administrator override** of a checkpoint, with a justification that is recorded.

Administrators cannot edit requirements, answer clarifications or run agents in a project they are not a member of.

## 5. Governance

**Cloud AI requests.** A project's content is sent to the AI provider only after its owner requested an opt-in and an administrator approved it (and only if the Anthropic API key is set, §13.1). The request lists what content the project wants to send. Approve or reject it here. **Revoke** stops AI work that uses this content at its next step.

**Approval policies.** Checkpoints switched on here apply to every project in both modes, so a fully autonomous project also stops at them; approval-based projects stop at every checkpoint anyway. Requirement baseline approval is always required.

**Disclosures.** The text a project owner must read and confirm when requesting cloud AI. Each change makes a new version; requests record the version they were made under.

## 6. AI administration

- **Models.** Only approved models can be used. Add a model by its provider identifier and **Check with provider** (AI-SEP asks the provider whether the model exists for your key). **Approve without check** is there for a provider outage; the check can be repeated later (**Check again**).
- **Prices.** Price per million input and output tokens for each model, with the date from which it applies. Spend and budgets are computed from these prices.
- **Budgets.** Monthly limits in USD per user and per project, with a warning threshold in percent. When a budget is reached, AI work pauses (`Paused: budget`) until the budget is raised or the month ends.
- **Agents.** Each agent role has versioned definitions: model, system prompt, allowed tools, maximum steps, maximum output tokens and turn timeout. **New version** creates a version; **Activate this version** makes it the one new sessions use. Running sessions keep the version they started with.
- **Usage.** AI requests, tokens and cost by period, grouped by project, user, model or agent.

**When the provider is unavailable.** AI-SEP retries a failing request with backoff (`aisep.ai.max-retries`, default 4, from 2 s to 60 s). If the provider is still unavailable after that, the session pauses with the cause "The AI provider is unavailable (…) after retries with backoff" and its job pauses too; nothing is lost. When the provider is back, the person who started the session resumes it (**Resume session** in the session, or **Resume** on the project's Overview for a delivery run); the interrupted turn is repeated (D-240, D-247). Errors that retrying cannot fix (an invalid request, a refused key) fail the session with the provider's reason.

## 7. Execution

All builds, tests, scans, document parsing and rendering run in sandboxes on the execution host, never on the application server.

- **Sandbox images.** Only registered images run. Register an image by name, image reference (it must already be on the execution host), purpose (`BUILD`, `TEST`, `RUNTIME`, `PROXY` or `TOOL`) and description; AI-SEP pins it to the digest the execution host reports. The document rendering image is registered the same way, under the name set in `aisep.documents.render-image` (default `render`). Deactivating an image stops new runs from using it; a run queued with it fails with that reason.
- **Dependency download allowlist.** Sandboxes have no network by default. A run that is allowed to download dependencies goes through the egress proxy, which admits only the hosts listed here (one per line).
- **Upload malware scanning.** With a ClamAV server configured (§9), every upload is scanned. Without one, uploads are refused (`SCANNER_NOT_ACKNOWLEDGED`) until an administrator explicitly accepts unscanned uploads here; that decision is recorded.

The page also shows the execution host's state. If the host is unreachable, new work queues and running work fails with an infrastructure cause; health stays up but reports the execution host as degraded. When the engine refuses a sandbox, the run shows the engine's own reason (for example, that the host cannot enforce CPU or memory limits) (D-241).

**Keeping sandbox images current.** Sandbox images are built on the execution host (`deployment/images/build-base.sh`, then `build-images.sh`); building applies every published Ubuntu update. Rebuild them monthly and after a security notice for a package they contain, then register the new versions here (D-251).

**Docker or Podman.** The execution host runs Docker Engine (default) or Podman, prepared by `deployment/execution-host/setup.sh --engine docker|podman [--podman-mode rootless|rootful]` (Installation Guide). With Podman, stunnel publishes the engine API with the same mutual TLS as Docker. Rootless Podman needs cgroup v2 with delegation of the cpu, memory and pids controllers (D-243). Either way, the application server reaches the host only on port 2376 with the client certificate from the setup script.

**Restarts.** If the application stops while sandboxes run, its jobs are reclaimed after their lease expires (`aisep.jobs.lease-duration`, 60 s) and run again; an earlier attempt's containers and network are removed first (D-242).

## 8. Security

### 8.1 Two-step verification

Choose the rule: **Optional for everyone**, **Required for administrators** or **Required for everyone**. People who must enrol and have not yet are asked to enrol at their next sign-in. Each person has recovery codes; if they lose both authenticator and codes, reset their two-step verification (§3.1).

### 8.2 Master key rotation

Stored credentials (Git tokens, the SMTP password, scanner tokens, two-step verification secrets) are encrypted with the master key ring `AISEP_MASTER_KEYS` in `/etc/ai-sep/secrets.env`. The key with the highest version number encrypts new values; every key in the ring can decrypt.

To rotate:

1. Generate a key: `openssl rand -base64 32`.
2. Add it to the ring with the next version, keeping the old one: `AISEP_MASTER_KEYS=v2:<new key>,v1:<old key>` (the order does not matter).
3. Restart: `sudo systemctl restart ai-sep`.
4. Open **Security > Key rotation**. It shows how many stored values are still on an older key, per store. Re-encrypt them; this runs while AI-SEP is in use and is audited (`CREDENTIALS_REENCRYPTED`).
5. When no value is left on an older key, remove the old key from the ring and restart again.
6. Take a backup: `backup.sh` saves `secrets.env` with the data. A backup can only be read with the keys that were in the ring when it was taken; keep old backups' secrets with them.

Never remove a key while values are still on it: those credentials become unreadable and must be entered again.

### 8.3 SonarQube

Server URL and a user token for static analysis in the security stage. The token is stored encrypted. Test it under Integrations.

## 9. Settings

**Settings** changes runtime values. A change is stored in the database, applies without a restart, and overrides the value in `application.yml`, which remains the default (**Remove stored value** returns to it). Each section has a version: if two administrators edit the same section, the second save is refused and asks to reload. Sections:

| Section | What it controls |
| --- | --- |
| Organization | The organization operating this installation, named in the licence notice (About) |
| Password policy | Minimum length, failed sign-ins before a lock, lock duration |
| Rate limits | Uploads per user and job starts per user per minute (defaults 30 and 60); over the limit the request gets 429. Sign-in limits are in `application.yml` (`login-limit-per-ip`, `login-limit-per-account`) |
| Concurrency limits | How many jobs of each class run at once (agent sessions, builds, test runs, security scans, document parsing, document rendering, Git operations, system tasks); others wait in the queue |
| Upload limits | Largest uploaded document, total document storage per project (cannot exceed `aisep.limits.upload-ceiling-mb`, fixed at startup) |
| Audit retention | Days before audit records are due for archiving; 0 keeps them indefinitely (§12.2) |
| Malware scanner (ClamAV) | clamd host and port |
| E-mail (SMTP) | Send e-mail on or off, SMTP host, port, connection security, username, password (stored encrypted), sender address, timeout; enables password reset by e-mail, set-password links and e-mail notifications |

Values that need a restart (ports, TLS, database, storage location, execution host address, AI provider address) live only in `application.yml` (§14).

## 10. Integrations

Lists the external services AI-SEP uses, whether each is configured, and the result of the last check: **Anthropic (Claude)**, **E-mail (SMTP)**, **Malware scanner (ClamAV)**, **SonarQube** and the **execution host**. **Test connection** checks the connection now; the result and who ran it are kept and audited.

## 11. Document templates

Generated documents are rendered from templates. **Upload a template** for one document type or for every type (the default), with its format and a note; each upload is a new version. **Preview** and **Download** a template, **Activate** the one to use and **Deactivate** one to stop using it. Templates are limited in size (`aisep.documents.max-template-megabytes`, 10 MB).

## 12. Audit

### 12.1 Audit log

Every security-relevant action is recorded: sign-ins and failures, account and capability changes, project and membership changes, approvals, cloud AI decisions, agent runs and tool calls, source control operations, downloads of release packages, configuration changes and more. Records are chained by hash; the application role can only add records, never change or delete them.

Filter by event type, actor, project and period, and page with **Newer**/**Older**. **Export CSV** exports the filtered records. **Verify hash chain** recomputes the chain and reports the first broken record, if any.

### 12.2 Retention and archiving

AI-SEP never deletes audit records itself. With a retention period set (§9), the Audit page shows how many records are past it. The operator archives them on the application server:

```bash
sudo /opt/ai-sep/deployment/audit-archive.sh --retention --yes        # records older than the retention period
sudo /opt/ai-sep/deployment/audit-archive.sh --before 2026-01-01 --yes  # records before a UTC date
```

The script exports the records to `/var/backups/ai-sep/audit-archives/audit-<first>-<last>-<timestamp>/` (`audit.csv`, `MANIFEST`, `SHA256SUMS`; another folder with `--dest`), then removes exactly those records as the schema owner and leaves a chain anchor, so **Verify hash chain** still succeeds for the remaining records. It refuses `--retention` while retention is 0 (indefinite). The archives are listed on the Audit page. **Copy each archive to long-term storage**: archived records are in no later backup. Check an archive with `cd <archive> && sha256sum -c SHA256SUMS`. The script needs `postgresql-client-18` and reads the database address, TLS mode and CA certificate from `application.yml` (D-244).

## 13. Operations

### 13.1 Secrets

`/etc/ai-sep/secrets.env` (mode 0640, owner root, group aisep) holds every secret; `application.yml` holds none. After changing it, restart the service.

| Variable | Purpose |
| --- | --- |
| `AISEP_DB_PASSWORD`, `AISEP_DB_OWNER_PASSWORD` | Passwords of the two database roles |
| `AISEP_MASTER_KEYS` | Master key ring (§8.2) |
| `AISEP_ANTHROPIC_API_KEY` | Anthropic API key; without it cloud AI is off for every project |
| `AISEP_SMTP_PASSWORD` | SMTP password, if not stored under Settings > E-mail |
| `AISEP_METRICS_TOKEN` | Bearer token for a metrics scraper (§13.3), at least 32 characters |

### 13.2 Service

```bash
sudo systemctl status ai-sep          # state
sudo journalctl -u ai-sep -f          # logs (JSON, one line per event, secrets masked)
sudo systemctl restart ai-sep         # restart; in-flight requests finish first (up to 30 s)
```

Every request carries a correlation ID (`X-Correlation-Id`), returned in error responses and written to the logs and audit records; ask users for it when they report an error.

### 13.3 Health and metrics

- `GET /actuator/health/liveness` and `/actuator/health/readiness`: open, for load balancers and `start.sh`. Readiness covers the database and storage; an unreachable execution host shows as `DEGRADED` but does not make the system unready.
- `GET /actuator/prometheus`: metrics for Prometheus (HTTP latency, job queue and durations, AI tokens and cost, JVM, connection pool). Readable by a signed-in administrator, or by a scraper with `Authorization: Bearer <AISEP_METRICS_TOKEN>`. Without the token set, only administrators can read it.

### 13.4 Outages AI-SEP reports

| Outage | What users see | What administrators get |
| --- | --- | --- |
| Execution host unreachable (checked every `aisep.execution.monitor-interval`, 30 s) | New sandbox work queues; running work fails with an infrastructure cause | Health `DEGRADED` (HTTP 200; readiness unaffected), a system alert when it becomes unreachable and when it is back (D-211) |
| Database unreachable | 503 `DATABASE_UNAVAILABLE` with `Retry-After: 30`, never connection details | Readiness fails, liveness stays up; requests and queued jobs continue after reconnection without a restart (D-213) |
| Storage full or read-only | Uploads and rendering fail with 503 `STORAGE_UNAVAILABLE`, telling the user an administrator must free space | Readiness is down until space is freed (D-214) |
| AI provider refuses the API key (401/403) | The step fails with the reason | A system alert to administrators (at most once per 30 minutes while it lasts), audited `AI_PROVIDER_CREDENTIALS_REFUSED`; replace `AISEP_ANTHROPIC_API_KEY` (D-212) |
| AI provider overloaded or failing (5xx, 429, timeouts) | Retries, then "Paused: AI provider unavailable" | Resume when it is back (§6) |

### 13.5 Cross-origin access

AI-SEP is same-origin only by default: it sends no CORS headers, so browsers block other sites from reading its API. To allow a specific web application, list its exact origins in `aisep.security.allowed-origins` (for example `https://portal.example.com`; wildcards and paths are refused at startup) and restart (D-208).

### 13.6 Concurrency and database contention

Under heavy load two transactions can deadlock in PostgreSQL. PostgreSQL then aborts one of them; AI-SEP runs that transaction again automatically, up to 3 attempts (D-239). Occasional "deadlock detected" lines in the PostgreSQL log are therefore expected and harmless; a request fails only if all attempts fail. Persistent deadlocks are worth reporting with the correlation IDs.

### 13.7 API documentation

The REST API's OpenAPI 3 document, generated from the code, is at `GET /api/v1/admin/openapi.json` for administrators, and ships in the release package as `docs/openapi.json`. See the *API Reference* (D-246).

## 14. Configuration reference

`/etc/ai-sep/application.yml` is the single configuration file; the installed copy documents every key with its default. The main groups:

| Group | Keys (defaults) | Restart needed |
| --- | --- | --- |
| Web server | `server.port` (8443), `server.ssl.*` with the PEM bundle `aisep-web` | Yes |
| Database | `spring.datasource.url` (`sslmode=verify-full&sslrootcert=…` for a database on another host), users `aisep_app` / `aisep_owner` | Yes |
| Storage | `aisep.storage.root` (`/var/lib/ai-sep/storage`) | Yes |
| Security | `aisep.security.public-base-url` (required), `secure-cookies` (true), `session-idle` (30m), `session-absolute` (12h), `max-failed-logins` (5), `lock-duration` (15m), `password-min-length` (12), `login-limit-per-ip` (20), `login-limit-per-account` (10), `rate-limit-window` (1m), `reset-token-ttl` (30m), `bootstrap-token-ttl` (60m), `invitation-token-ttl` (72h), `mfa-issuer`, `active-scan-minutes` (10), `max-report-megabytes` (50) | Yes, except those under Settings |
| Execution host | `aisep.execution.docker-host`, `tls-verify`, `tls-cert-path`, `api-version`; per sandbox `memory` (2GB), `cpus` (2), `pids` (512), `tmpfs` (512MB); `build-timeout` (20m), `test-timeout` (30m); log, report and workspace size limits; `reaper-interval` (5m) | Yes |
| AI provider | `aisep.ai.base-url`, `request-timeout` (10m), `max-retries` (4), `backoff-base` (2s), `backoff-max` (60s), `requests-per-minute` (50), `output-tokens-per-minute` (40000), `reservation-ttl` (30m) | Yes |
| Limits | `aisep.limits.*`: concurrency per class, `upload-file-mb` (50), `upload-project-mb` (500), `upload-ceiling-mb` (1024) | Runtime (Settings), except the ceiling |
| Jobs | `aisep.jobs.workers-enabled`, `poll-interval` (2s), `lease-duration` (60s), `heartbeat-interval` (15s), `retry-base-delay` (5s), `retry-max-delay` (5m) | Yes |
| Intake | `aisep.intake.clamav-host/port/timeout`, `ocr-min-confidence` (60), `parse-timeout` (10m), `parse-memory` (2GB), `max-fragments` (20000) | ClamAV at runtime |
| Source control | `aisep.scm.feature-branch-prefix` (`aisep/`), `protected-branches`, bot name and e-mail, import and upload size limits, `allow-insecure-http` (false), `git-timeout` (120s) | Yes |
| Other | `aisep.audit.retention-days` (0), `aisep.organization.legal-owner`, `aisep.documents.*`, `aisep.approval.destructive-ttl` (24h), `aisep.notification.retention` (P180D) | Retention and owner at runtime |

## 15. Troubleshooting

| Symptom | Check |
| --- | --- |
| Nobody can sign in after an upgrade | `journalctl -u ai-sep`: a failed database migration stops startup with its reason; restore the pre-upgrade backup if needed (Installation Guide 8) |
| "No administrator yet" in the log | First start: open `<public-base-url>/setup` with the token in `/var/lib/ai-sep/storage/bootstrap/token` |
| Builds and scans stay queued | Execution page and Integrations: is the execution host reachable? Concurrency limits for the class? |
| A run failed with "Execution host error" | The run detail shows the engine's reason; fix the host, then **Retry** on the run |
| AI sessions show "Paused: AI provider unavailable" | Provider outage; resume when it is back (§6) |
| AI sessions show "Paused: budget" | AI > Budgets |
| "Blocked: cloud AI not approved" | Governance > Cloud AI requests |
| Uploads refused | Execution > Upload malware scanning, or Settings > Upload limits (413 means a size or project quota) |
| Backup or archive fails with a TLS error | `sslrootcert` in the database URL must name a readable CA file (D-244) |
