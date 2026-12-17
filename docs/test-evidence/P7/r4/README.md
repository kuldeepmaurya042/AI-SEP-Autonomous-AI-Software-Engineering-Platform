# Phase 7 R4 — Dependency and image scans

## Scanners of record (Dependency-Check, Trivy vulnerability data)

Retried on 2026-11-23. Their data sources are still refused by this workspace's egress proxy: `services.nvd.nist.gov` (NVD API), `ghcr.io` and `mirror.gcr.io` (Trivy DB), `jeremylong.github.io` / `dependency-check.github.io` (Dependency-Check hosted data), `api.osv.dev`, `security-metadata.canonical.com`. Both tools are built and run (their image scans for secrets and configuration, and Dependency-Check against fixture data, pass in the regression), but a vulnerability scan of record needs a host with that access or an internal mirror. **OPEN-P6-03 stays open**; the owner can allow these hosts for the workspace (claude.ai settings, Capabilities) or run `deployment/images/scan-images.sh` and Dependency-Check on a connected host.

## Supplementary scan of the release candidate (`advisory-scan-maven.md`, `npm-audit.json`)

`tools/advisory-scan/scan.sh` on the release candidate's CycloneDX SBOM: 200 Maven components matched against 36,731 reviewed, not withdrawn GitHub advisories (advisory database commit `d2a1f546…`): **no matches**. `npm audit` of the frontend's production dependencies: 0 at every severity.

## Sandbox images: pending Ubuntu security updates

| Image | Before (built 2026-11-03) | After R4 fix (D-251) |
| --- | --- | --- |
| `aisep/base:resolute` | 45 packages with updates from `resolute-security` | 0 |

Measured with `apt-get update && apt list --upgradable` inside the image. The derived images (`java`, `node`, `python`, `parse`, `render`, scanners) are rebuilt from the base by `build-images.sh` and install current package versions; the operator rebuilds them monthly (Administrator Manual 7).

## Result

No known vulnerability in the application's dependencies by the sources reachable here. Scans of record with NVD and Trivy data remain an external dependency (OPEN-P6-03).
