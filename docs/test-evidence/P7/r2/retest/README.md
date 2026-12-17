# Phase 7 R2 — Retest on the release candidate

Two retests, each on a freshly installed and restored release candidate (`run-drill.sh`: DRILL PASSED), with the same ZAP plans as the first scans (baseline; authenticated OpenAPI scan with real IDs, 246 URLs, about 11 minutes active).

**Retest 1** (with D-249..D-252): Z-06 (500 on broken multipart) and Z-07 (403 and missing HSTS on firewall refusals) no longer appear. Reading the application log after the scan found 42 `Unhandled exception` entries of two more classes (unparseable query strings, NUL characters reaching PostgreSQL), each a 500 to the client. Fixed (D-254).

**Retest 2** (final release candidate, files in this folder):

| Check | Result |
| --- | --- |
| `retest-baseline.*` | Same alerts as the first baseline: Z-01 (accepted), Z-02, Z-03, Z-08 |
| `retest-auth.*` | Only the known false positive Z-04 (probe strings in the CSV audit export and JSON) and informational alerts; no Buffer Overflow, no HSTS alert; the Z-05 false positive did not recur |
| Application log during both scans | **0 ERROR entries**; 17 NUL-character inputs refused with 400 and a warning (D-254) |
| `firewall-check.txt` | `;x=1`, `//`, CR/LF in the path: 400 `REQUEST_REJECTED` with HSTS |
| `authz-probe.txt` | User without rights: 2xx only for public and own data (own project list `total 0`, own transfers `[]`); all 125 GET operations otherwise 403/404 |
| systemd confinement of the shipped unit | 1.4 (`../../r3/systemd-security-rc.txt`), no seccomp denials |

No Critical or High finding is open.
