# AI-SEP API Reference

Version 0.1.0 (Phase 6). AI-SEP's user interface uses this REST API, and so can your own tools. The authoritative, complete description is the **OpenAPI 3.1 document generated from the code**: `docs/openapi.json` in the release package, or `GET /api/v1/admin/openapi.json` on a running system (administrators only). Open it in any OpenAPI viewer or generate a client from it. This page explains the conventions the document cannot express, and lists the operations.

## 1. Conventions

**Base path and format.** Everything is under `/api/v1`, JSON in and out (UTF-8). Uploads are `multipart/form-data` with one `file` part. Timestamps are ISO 8601 in UTC. Unknown fields in a request body are refused (400), so a client cannot set fields the API does not offer.

**Signing in.** The API uses the same session as the browser; there are no API keys for users.

1. `GET /api/v1/system/info` (open) sets the `XSRF-TOKEN` cookie.
2. `POST /api/v1/auth/login` with `{"username": "...", "password": "..."}` (username or e-mail). The response says the session state: `FULL`, or a step still required (`MFA_PENDING`, `MFA_ENROLMENT_REQUIRED`, `PASSWORD_CHANGE_REQUIRED`). The session cookie is `AISEP_SESSION`.
3. With two-step verification: `POST /api/v1/auth/mfa/verify` with `{"code": "123456"}` (a TOTP code or a recovery code).
4. `GET /api/v1/auth/me` returns the signed-in user and session state. `POST /api/v1/auth/logout` ends the session.

Sign-in attempts are rate-limited per address and per account; over the limit the answer is 429 with `Retry-After`.

**CSRF.** Every request that changes state (POST, PUT, PATCH, DELETE) must send the value of the `XSRF-TOKEN` cookie in the `X-XSRF-TOKEN` header; otherwise it is refused with 403.

**Administration endpoints** (`/api/v1/admin/...`) need an administrator with a full session and the `AISEP_ADMIN` cookie set at sign-in (`SameSite=Strict`, path `/api/v1/admin`). A cookie-aware HTTP client keeps it automatically.

**Access.** Every endpoint declares the operation it performs; the server checks role, project membership, capability, project state, cloud AI opt-in and budget on every call. Denials are 401 (not signed in), 403 (not allowed, with a reason code) or 404 (a project you are not a member of, or an unknown ID: the API does not reveal whether it exists).

**Errors** are Problem Details (RFC 9457, `application/problem+json`): `type`, `title`, `status`, `detail`, a stable `code` (for example `STALE_VERSION`, `PROJECT_QUOTA`, `JOB_NOT_PAUSED`) and the `correlationId`. Never a stack trace.

**Correlation.** Send `X-Correlation-Id` to tag a request; otherwise the server makes one. It is returned in the response header and in errors, and written to the logs and audit records.

**Optimistic locking.** Versioned records (project, settings sections, requirements, test cases, suites, assets, defects and others) return an `ETag` with their version. Updates take `If-Match: "<version>"` or an `expectedVersion` field, as the operation documents; a stale version gets 409 `STALE_VERSION`. Reload and apply the change again.

**Idempotency.** The operations that start work require an `Idempotency-Key` header (a UUID): requirements analysis, planning, agent sessions, builds, test runs, suite runs, security scans and job retries. Repeating the request with the same key returns the first result instead of starting the work twice.

**Asynchronous work.** Starting work answers 202 with the IDs of what was created (for example `runId` and `jobId`). Follow it with `GET /api/v1/jobs/{jobId}`, the resource itself, or the event streams. `POST /api/v1/jobs/{jobId}/retry` (failed or cancelled jobs, as a new attempt), `/resume` (paused jobs) and `/cancel` are allowed to the job's requester.

**Event streams.** Server-sent events: `GET /api/v1/events/stream` (your notifications) and `GET /api/v1/projects/{id}/events/stream` (job progress and live agent output of a project).

**Pagination.** List endpoints that can grow take `page` (from 0) and `size` and return `{"items": [...], "page": n, "size": n, "total": n}`.

**Health and metrics** are outside `/api`: `/actuator/health/liveness`, `/actuator/health/readiness` (open) and `/actuator/prometheus` (Administrator Manual 13.3).

## 2. Example

```bash
B=https://ai-sep.example.com:8443
curl -sc jar -b jar $B/api/v1/system/info >/dev/null
X=$(awk '$6=="XSRF-TOKEN"{print $7}' jar)
curl -sc jar -b jar -H "X-XSRF-TOKEN: $X" -H 'Content-Type: application/json' \
     -d '{"username":"alice","password":"..."}' $B/api/v1/auth/login
curl -sc jar -b jar -H "X-XSRF-TOKEN: $X" -H 'Content-Type: application/json' \
     -d '{"code":"123456"}' $B/api/v1/auth/mfa/verify
curl -s -b jar "$B/api/v1/projects?size=20"
```

## 3. Operations

210 paths, 257 operations, generated from the OpenAPI document. Request and response bodies, parameters and schemas are in the document.

### `admin/ai`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/ai/agents` |
| POST | `/api/v1/admin/ai/agents/{role}/activate` |
| POST | `/api/v1/admin/ai/agents/{role}/rollback` |
| GET | `/api/v1/admin/ai/agents/{role}/versions` |
| POST | `/api/v1/admin/ai/agents/{role}/versions` |
| GET | `/api/v1/admin/ai/budgets` |
| PUT | `/api/v1/admin/ai/budgets/{scope}/{subjectId}` |
| DELETE | `/api/v1/admin/ai/budgets/{scope}/{subjectId}` |
| GET | `/api/v1/admin/ai/models` |
| POST | `/api/v1/admin/ai/models` |
| POST | `/api/v1/admin/ai/models/check` |
| PUT | `/api/v1/admin/ai/models/{modelId}` |
| POST | `/api/v1/admin/ai/models/{modelId}/validate` |
| GET | `/api/v1/admin/ai/prices` |
| POST | `/api/v1/admin/ai/prices` |
| GET | `/api/v1/admin/ai/status` |
| GET | `/api/v1/admin/ai/usage` |
| GET | `/api/v1/admin/ai/usage/export` |

### `admin/approval-policies`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/approval-policies` |
| PUT | `/api/v1/admin/approval-policies/{checkpoint}` |

### `admin/audit`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/audit` |
| GET | `/api/v1/admin/audit/export` |
| GET | `/api/v1/admin/audit/retention` |
| POST | `/api/v1/admin/audit/verify` |

### `admin/capabilities`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/capabilities` |

### `admin/disclosures`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/disclosures` |
| POST | `/api/v1/admin/disclosures` |

### `admin/document-templates`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/document-templates` |
| POST | `/api/v1/admin/document-templates` |
| POST | `/api/v1/admin/document-templates/{templateId}/activate` |
| POST | `/api/v1/admin/document-templates/{templateId}/deactivate` |
| GET | `/api/v1/admin/document-templates/{templateId}/{what}` |

### `admin/execution`

| Method | Path |
| --- | --- |
| PUT | `/api/v1/admin/execution/egress-allowlist` |
| GET | `/api/v1/admin/execution/status` |

### `admin/intake`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/intake/scanner` |
| PUT | `/api/v1/admin/intake/scanner` |

### `admin/integrations`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/integrations` |
| POST | `/api/v1/admin/integrations/{name}/test` |

### `admin/openapi.json`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/openapi.json` |

### `admin/optin-requests`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/optin-requests` |
| POST | `/api/v1/admin/optin-requests/{optInId}/approve` |
| POST | `/api/v1/admin/optin-requests/{optInId}/reject` |
| POST | `/api/v1/admin/optin-requests/{optInId}/revoke` |

### `admin/projects`

| Method | Path |
| --- | --- |
| POST | `/api/v1/admin/projects/{id}/owner` |

### `admin/sandbox-images`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/sandbox-images` |
| POST | `/api/v1/admin/sandbox-images` |
| POST | `/api/v1/admin/sandbox-images/{imageId}/activate` |
| POST | `/api/v1/admin/sandbox-images/{imageId}/deactivate` |

### `admin/security`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/security/key-rotation` |
| POST | `/api/v1/admin/security/key-rotation` |
| GET | `/api/v1/admin/security/mfa-enforcement` |
| PUT | `/api/v1/admin/security/mfa-enforcement` |
| GET | `/api/v1/admin/security/sonarqube` |
| PUT | `/api/v1/admin/security/sonarqube` |

### `admin/settings`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/settings` |
| PUT | `/api/v1/admin/settings/{section}` |

### `admin/users`

| Method | Path |
| --- | --- |
| GET | `/api/v1/admin/users` |
| POST | `/api/v1/admin/users` |
| GET | `/api/v1/admin/users/{id}` |
| PATCH | `/api/v1/admin/users/{id}` |
| POST | `/api/v1/admin/users/{id}/activate` |
| GET | `/api/v1/admin/users/{id}/activity` |
| GET | `/api/v1/admin/users/{id}/capabilities` |
| PUT | `/api/v1/admin/users/{id}/capabilities/{capability}` |
| DELETE | `/api/v1/admin/users/{id}/capabilities/{capability}` |
| POST | `/api/v1/admin/users/{id}/deactivate` |
| POST | `/api/v1/admin/users/{id}/lock` |
| POST | `/api/v1/admin/users/{id}/reset-mfa` |
| POST | `/api/v1/admin/users/{id}/reset-password` |
| POST | `/api/v1/admin/users/{id}/unlock` |

### `agent-sessions`

| Method | Path |
| --- | --- |
| GET | `/api/v1/agent-sessions/{sessionId}` |
| POST | `/api/v1/agent-sessions/{sessionId}/cancel` |
| GET | `/api/v1/agent-sessions/{sessionId}/messages` |
| GET | `/api/v1/agent-sessions/{sessionId}/tool-calls` |

### `approvals`

| Method | Path |
| --- | --- |
| POST | `/api/v1/approvals/{approvalId}/decision` |

### `auth`

| Method | Path |
| --- | --- |
| POST | `/api/v1/auth/login` |
| POST | `/api/v1/auth/logout` |
| GET | `/api/v1/auth/me` |
| POST | `/api/v1/auth/mfa/enrol/confirm` |
| POST | `/api/v1/auth/mfa/enrol/start` |
| POST | `/api/v1/auth/mfa/verify` |
| POST | `/api/v1/auth/password/change` |
| POST | `/api/v1/auth/password/reset` |
| GET | `/api/v1/auth/password/reset-available` |
| POST | `/api/v1/auth/password/reset-request` |

### `baselines`

| Method | Path |
| --- | --- |
| GET | `/api/v1/baselines/{baselineId}` |
| GET | `/api/v1/baselines/{baselineId}/export` |

### `dashboard`

| Method | Path |
| --- | --- |
| GET | `/api/v1/dashboard/admin` |
| GET | `/api/v1/dashboard/me` |

### `defects`

| Method | Path |
| --- | --- |
| GET | `/api/v1/defects/{defectId}` |
| PATCH | `/api/v1/defects/{defectId}` |
| POST | `/api/v1/defects/{defectId}/links` |
| POST | `/api/v1/defects/{defectId}/owner-request/decision` |
| POST | `/api/v1/defects/{defectId}/transitions` |

### `destructive-authorizations`

| Method | Path |
| --- | --- |
| POST | `/api/v1/destructive-authorizations/{authorizationId}/approve` |
| POST | `/api/v1/destructive-authorizations/{authorizationId}/reject` |

### `documents`

| Method | Path |
| --- | --- |
| GET | `/api/v1/documents/{docId}` |
| GET | `/api/v1/documents/{docId}/versions` |
| GET | `/api/v1/documents/{docId}/versions/{v}/fragments` |
| GET | `/api/v1/documents/{docId}/versions/{v}/original` |
| GET | `/api/v1/documents/{docId}/versions/{v}/text` |

### `events`

| Method | Path |
| --- | --- |
| GET | `/api/v1/events/stream` |

### `generated-documents`

| Method | Path |
| --- | --- |
| GET | `/api/v1/generated-documents/{documentId}` |
| POST | `/api/v1/generated-documents/{documentId}/submit` |
| GET | `/api/v1/generated-documents/{documentId}/versions/{versionNo}` |
| GET | `/api/v1/generated-documents/{documentId}/versions/{versionNo}/download` |

### `jobs`

| Method | Path |
| --- | --- |
| GET | `/api/v1/jobs/{jobId}` |
| POST | `/api/v1/jobs/{jobId}/cancel` |
| POST | `/api/v1/jobs/{jobId}/resume` |
| POST | `/api/v1/jobs/{jobId}/retry` |

### `me`

| Method | Path |
| --- | --- |
| GET | `/api/v1/me/access` |

### `notifications`

| Method | Path |
| --- | --- |
| GET | `/api/v1/notifications` |
| GET | `/api/v1/notifications/preferences` |
| PUT | `/api/v1/notifications/preferences` |
| POST | `/api/v1/notifications/read-all` |
| GET | `/api/v1/notifications/unread-count` |
| POST | `/api/v1/notifications/{id}/read` |

### `ownership-transfers`

| Method | Path |
| --- | --- |
| GET | `/api/v1/ownership-transfers/incoming` |
| POST | `/api/v1/ownership-transfers/{transferId}/accept` |
| POST | `/api/v1/ownership-transfers/{transferId}/decline` |

### `projects`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects` |
| POST | `/api/v1/projects` |
| GET | `/api/v1/projects/{id}` |
| PATCH | `/api/v1/projects/{id}` |
| DELETE | `/api/v1/projects/{id}` |

### `projects/{id}/agent-sessions`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/agent-sessions` |

### `projects/{id}/agents`

| Method | Path |
| --- | --- |
| POST | `/api/v1/projects/{id}/agents/{role}/sessions` |

### `projects/{id}/analysis`

| Method | Path |
| --- | --- |
| POST | `/api/v1/projects/{id}/analysis` |

### `projects/{id}/approvals`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/approvals` |

### `projects/{id}/architecture`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/architecture` |
| GET | `/api/v1/projects/{id}/architecture/artifacts/{type}/versions` |

### `projects/{id}/archive`

| Method | Path |
| --- | --- |
| POST | `/api/v1/projects/{id}/archive` |

### `projects/{id}/baseline-draft`

| Method | Path |
| --- | --- |
| POST | `/api/v1/projects/{id}/baseline-draft` |

### `projects/{id}/baselines`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/baselines` |

### `projects/{id}/builds`

| Method | Path |
| --- | --- |
| POST | `/api/v1/projects/{id}/builds` |

### `projects/{id}/change-requests`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/change-requests` |
| POST | `/api/v1/projects/{id}/change-requests` |

### `projects/{id}/coverage`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/coverage` |

### `projects/{id}/defects`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/defects` |
| POST | `/api/v1/projects/{id}/defects` |
| GET | `/api/v1/projects/{id}/defects/export` |

### `projects/{id}/delivery-summary`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/delivery-summary` |

### `projects/{id}/deployment-verifications`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/deployment-verifications` |
| POST | `/api/v1/projects/{id}/deployment-verifications` |

### `projects/{id}/destructive-authorizations`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/destructive-authorizations` |
| POST | `/api/v1/projects/{id}/destructive-authorizations` |

### `projects/{id}/document-narrative`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/document-narrative` |
| PUT | `/api/v1/projects/{id}/document-narrative` |

### `projects/{id}/document-types`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/document-types` |

### `projects/{id}/documents`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/documents` |
| POST | `/api/v1/projects/{id}/documents` |
| POST | `/api/v1/projects/{id}/documents/text` |

### `projects/{id}/events`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/events/stream` |

### `projects/{id}/execution`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/execution` |
| POST | `/api/v1/projects/{id}/execution/pause` |
| POST | `/api/v1/projects/{id}/execution/resume` |

### `projects/{id}/files`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/files` |
| GET | `/api/v1/projects/{id}/files/content` |

### `projects/{id}/generated-documents`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/generated-documents` |
| POST | `/api/v1/projects/{id}/generated-documents` |

### `projects/{id}/implementation-plan`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/implementation-plan` |

### `projects/{id}/members`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/members` |
| POST | `/api/v1/projects/{id}/members` |
| PATCH | `/api/v1/projects/{id}/members/{userId}` |
| DELETE | `/api/v1/projects/{id}/members/{userId}` |

### `projects/{id}/optins`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/optins` |
| POST | `/api/v1/projects/{id}/optins/{scope}/request` |

### `projects/{id}/ownership-transfers`

| Method | Path |
| --- | --- |
| POST | `/api/v1/projects/{id}/ownership-transfers` |

### `projects/{id}/plan`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/plan` |

### `projects/{id}/plans`

| Method | Path |
| --- | --- |
| POST | `/api/v1/projects/{id}/plans` |

### `projects/{id}/preflight`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/preflight` |
| POST | `/api/v1/projects/{id}/preflight/confirm` |

### `projects/{id}/questionnaire`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/questionnaire` |

### `projects/{id}/registers`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/registers` |
| POST | `/api/v1/projects/{id}/registers` |
| GET | `/api/v1/projects/{id}/registers/{type}` |

### `projects/{id}/release-deviations`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/release-deviations` |
| POST | `/api/v1/projects/{id}/release-deviations` |

### `projects/{id}/release-readiness`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/release-readiness` |

### `projects/{id}/releases`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/releases` |
| POST | `/api/v1/projects/{id}/releases` |

### `projects/{id}/repository`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/repository` |
| PUT | `/api/v1/projects/{id}/repository` |
| GET | `/api/v1/projects/{id}/repository/archive` |
| GET | `/api/v1/projects/{id}/repository/branches` |
| POST | `/api/v1/projects/{id}/repository/branches` |
| DELETE | `/api/v1/projects/{id}/repository/branches` |
| GET | `/api/v1/projects/{id}/repository/commits` |
| PUT | `/api/v1/projects/{id}/repository/connection` |
| POST | `/api/v1/projects/{id}/repository/import` |
| GET | `/api/v1/projects/{id}/repository/operations` |
| GET | `/api/v1/projects/{id}/repository/pull-requests` |
| POST | `/api/v1/projects/{id}/repository/push` |
| GET | `/api/v1/projects/{id}/repository/status` |
| POST | `/api/v1/projects/{id}/repository/sync` |
| POST | `/api/v1/projects/{id}/repository/validate` |

### `projects/{id}/requirements`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/requirements` |
| POST | `/api/v1/projects/{id}/requirements` |

### `projects/{id}/restore`

| Method | Path |
| --- | --- |
| POST | `/api/v1/projects/{id}/restore` |

### `projects/{id}/rtm`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/rtm` |

### `projects/{id}/runs`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/runs` |

### `projects/{id}/security`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/security/findings` |
| GET | `/api/v1/projects/{id}/security/report` |
| POST | `/api/v1/projects/{id}/security/review-findings` |
| GET | `/api/v1/projects/{id}/security/scans` |
| POST | `/api/v1/projects/{id}/security/scans` |
| GET | `/api/v1/projects/{id}/security/scopes` |
| POST | `/api/v1/projects/{id}/security/scopes` |
| GET | `/api/v1/projects/{id}/security/threat-model` |
| POST | `/api/v1/projects/{id}/security/threat-model` |

### `projects/{id}/settings`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/settings` |
| PUT | `/api/v1/projects/{id}/settings` |

### `projects/{id}/stage-status`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/stage-status` |

### `projects/{id}/test-assets`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/test-assets` |
| GET | `/api/v1/projects/{id}/test-assets/content` |
| PUT | `/api/v1/projects/{id}/test-assets/content` |
| DELETE | `/api/v1/projects/{id}/test-assets/content` |
| GET | `/api/v1/projects/{id}/test-assets/history` |

### `projects/{id}/test-cases`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/test-cases` |
| POST | `/api/v1/projects/{id}/test-cases` |

### `projects/{id}/test-plans`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/test-plans` |
| POST | `/api/v1/projects/{id}/test-plans` |

### `projects/{id}/test-report`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/test-report` |

### `projects/{id}/test-runs`

| Method | Path |
| --- | --- |
| POST | `/api/v1/projects/{id}/test-runs` |

### `projects/{id}/test-suite-runs`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/test-suite-runs` |
| GET | `/api/v1/projects/{id}/test-suite-runs/{runId}` |

### `projects/{id}/test-suites`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/test-suites` |
| POST | `/api/v1/projects/{id}/test-suites` |
| PUT | `/api/v1/projects/{id}/test-suites/{key}` |
| POST | `/api/v1/projects/{id}/test-suites/{key}/runs` |

### `projects/{id}/trace-links`

| Method | Path |
| --- | --- |
| GET | `/api/v1/projects/{id}/trace-links` |
| POST | `/api/v1/projects/{id}/trace-links` |

### `questions`

| Method | Path |
| --- | --- |
| PUT | `/api/v1/questions/{questionId}/answer` |

### `release-deviations`

| Method | Path |
| --- | --- |
| POST | `/api/v1/release-deviations/{deviationId}/withdraw` |

### `releases`

| Method | Path |
| --- | --- |
| GET | `/api/v1/releases/{releaseId}` |
| GET | `/api/v1/releases/{releaseId}/package` |

### `requirements`

| Method | Path |
| --- | --- |
| GET | `/api/v1/requirements/{reqId}` |
| PATCH | `/api/v1/requirements/{reqId}` |
| GET | `/api/v1/requirements/{reqId}/versions` |

### `runs`

| Method | Path |
| --- | --- |
| GET | `/api/v1/runs/{runId}` |
| GET | `/api/v1/runs/{runId}/log` |

### `security`

| Method | Path |
| --- | --- |
| GET | `/api/v1/security/findings/{findingId}` |
| POST | `/api/v1/security/findings/{findingId}/confirm` |
| POST | `/api/v1/security/findings/{findingId}/defect` |
| POST | `/api/v1/security/findings/{findingId}/owner-request/decision` |
| POST | `/api/v1/security/findings/{findingId}/transitions` |
| POST | `/api/v1/security/scopes/{scopeId}/confirm` |

### `setup`

| Method | Path |
| --- | --- |
| POST | `/api/v1/setup` |
| GET | `/api/v1/setup/status` |

### `system`

| Method | Path |
| --- | --- |
| GET | `/api/v1/system/about` |
| GET | `/api/v1/system/info` |

### `test-cases`

| Method | Path |
| --- | --- |
| GET | `/api/v1/test-cases/{caseId}` |
| PUT | `/api/v1/test-cases/{caseId}` |
| POST | `/api/v1/test-cases/{caseId}/executions` |
| POST | `/api/v1/test-cases/{caseId}/retire` |

### `trace-links`

| Method | Path |
| --- | --- |
| DELETE | `/api/v1/trace-links/{linkId}` |

### `users`

| Method | Path |
| --- | --- |
| GET | `/api/v1/users/directory` |
