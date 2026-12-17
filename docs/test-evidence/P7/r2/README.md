# Phase 7 R2 — Dynamic testing with OWASP ZAP

**Target.** The release package (tag `phase6`) installed and restored on the clean drill host `app2` (Ubuntu 26.04, systemd, PostgreSQL 18, HTTPS on 8443), on the isolated drill network only. **Tool.** OWASP ZAP 2.17.0, the platform's own checksum-verified image `aisep/zap:1`, automation framework, headless and offline.

| Scan | Plan | Coverage | Report |
| --- | --- | --- | --- |
| 1. Unauthenticated: spider, passive, active | `zap-plan-baseline.yaml` | the web application and every URL the spider found (28) | `baseline.*` |
| 2. Authenticated as the drill administrator (owner of both projects), OpenAPI import, passive, active (all default rules) | as 3, with the plain document | 246 URLs; path parameters without values, so most project URLs were refused early | `auth-admin.*` |
| 3. As 2, with real IDs filled into the path parameters (project, user, document), so requests reach the application code | `zap-plan-authenticated.yaml` (session values read at run time, not stored) | 246 URLs, 10 min 50 s active scan | `auth-admin-ids.*` |
| 4. Authorization probe: a signed-in user with no role, no project and no capability requests all 125 GET operations with real IDs | `authz_probe.py` | 125 operations | `authz-probe.txt` |

The session for scans 2 and 3 was opened with password and TOTP and given to ZAP through replacer rules (cookies and CSRF header). The application log showed the scan's requests running as the administrator (audit records written by its actions).

## Findings and triage

| ID | ZAP alert (risk, confidence) | Where | Analysis | Decision |
| --- | --- | --- | --- | --- |
| Z-01 | CSP: `style-src 'unsafe-inline'` (Medium, High) | every page | SDD 15.3 design: MUI's styling engine injects style elements. `script-src 'self'` blocks script injection; inline styles alone cannot run code. Removing it needs nonce support through the whole UI stack | Accepted risk (design), recorded D-253 |
| Z-02 | Spring Actuator Information Leak (Medium, Medium) | `/actuator/health` | Returns only `status` and the group names `liveness`, `readiness`, by design for load balancers (Administrator Manual 13.3); no components, versions or details | False positive |
| Z-03 | Cookie without HttpOnly (Low, Medium) | `XSRF-TOKEN` | The double-submit CSRF token must be readable by the UI's script; it is Secure and SameSite=Lax, and grants nothing on its own | By design |
| Z-04 | Persistent XSS (High, **Low**) and XSS weakness in JSON (Low, Low) | `GET /api/v1/admin/audit/export`, `GET /api/v1/admin/disclosures` | ZAP's stored probe strings came back in a CSV download (`text/csv`, `Content-Disposition: attachment`, formula characters defused) and in JSON (`application/json`, `nosniff`). Neither is rendered as HTML; the UI renders text through React, which escapes it, and Markdown without raw HTML | False positive |
| Z-05 | SQL Injection (High, Medium) | `DELETE /api/v1/admin/users/{id}/capabilities/DEVELOPER`, field `reason` | The answer differs because the first request revoked the capability (`changed: true`) and the repeats found nothing to revoke (`changed: false`). `reason` is only stored as a bind parameter in the audit record. A search of the code for SQL text joined with variables found only whitelisted column names, fixed condition fragments and bind parameters | False positive |
| Z-06 | "Buffer Overflow" (Medium, Medium) | multipart upload endpoints | A broken multipart body made the server answer **500** and log an error with a stack trace. Not a memory-safety problem (Java), but a client error reported as an internal one | **Defect fixed** (D-252): 400 `INVALID_MULTIPART`; `RequestFirewallIT` |
| Z-07 | Strict-Transport-Security not set (Low, High) | responses to URLs with empty path segments (`//`) | Spring Security's firewall refuses these before the header filter; its default handler then dispatched to the framework's error page, which the access interceptor refused as undeclared: **403** instead of 400, and an ERROR log line per request (10,881 lines in 5 minutes of scanning) | **Defect fixed** (D-250): firewall refusals answer 400 Problem Details with HSTS, `nosniff` and `no-store`; the error dispatch passes the interceptor; `RequestFirewallIT` |
| Z-08 | Timestamp disclosure, suspicious comments, user agent fuzzer, modern web app, authentication request identified (Low/Informational) | minified JavaScript, login | Library code in the bundle, and expected behaviour | Informational |

**Authorization probe (scan 4).** The user with no rights got 2xx only from public endpoints (system info and about, setup status, password-reset availability) and from its own data (`/auth/me`, `/me/access`, own dashboard, notifications and preferences, own incoming ownership transfers: `[]`, own project list: `total 0`). Every project, administration and other user's resource answered 403 or 404. One 400 came from `/users/directory` without its required query parameter.

**Side effect seen.** The active scan's requests deactivated and changed the scanned test user (`zaptarget`) and published disclosure versions, as an administrator's API calls may; nothing outside the disposable drill host was touched.

## Result

No Critical or High vulnerability. Defects found and fixed: Z-06, Z-07 here, and two more input classes found in the application log during the first retest (D-254); one Medium accepted as a documented design choice (Z-01); the rest are false positives or informational. Retests on the release candidate: `retest/` (final retest: no new alerts, 0 errors in the application log).
