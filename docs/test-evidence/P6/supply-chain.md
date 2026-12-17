# Phase 6 — Supply-chain checks of AI-SEP itself (SEC-50, SEC-51, SEC-52)

Date: 2026-11-16. Build: Spring Boot 4.1.2, JDK 25, Maven online for the SBOM step.

## SEC-51 — SBOM

- The CycloneDX Maven plugin 2.9.3 (`makeBom`, CycloneDX 1.6) writes `META-INF/sbom/application.cdx.json` into the JAR; Spring Boot adds `Sbom-Location` and `Sbom-Format: CycloneDX` to the manifest.
- 194 Maven components (runtime scope; test scope excluded).
- `deployment/package.sh` refuses a JAR without the SBOM and copies it to `sbom/ai-sep.cdx.json` in the delivery package.
- Limitation: the plugin runs only when Maven is online (`requiresOnline`). An offline development build has no SBOM; the release build is online.

## SEC-50 — Dependency scanning

**Scanners of record (Dependency-Check, Trivy): not run.** Their vulnerability databases cannot be reached from this build workspace. The proxy refuses services.nvd.nist.gov, ghcr.io, mirror.gcr.io, public.ecr.aws and api.osv.dev, and no NVD API key or offline Trivy database has been supplied. This is recorded as OPEN-P6-03.

**Supplementary scan (run): GitHub Advisory Database + npm audit** (`tools/advisory-scan/scan.sh`):
- The SBOM was matched against 36,527 GitHub-reviewed advisories (database commit `21a34434e26277b093f785bd41748f8266cb43ee`) using Maven's own version ordering.
- First run, three matches:

| Severity | Component | Version | Advisory | Fixed in | Path |
| --- | --- | --- | --- | --- | --- |
| HIGH | com.google.guava:guava | 33.4.8-jre | GHSA-xxph-c9ww-hj94 (CVE-2026-102554) | 33.7.2 | docker-java-core 3.7.1 |
| MODERATE | io.opentelemetry:opentelemetry-api | 1.62.0 | GHSA-ccrj-gw8r-854m (CVE-2026-118259) | 1.67.0 | anthropic-java 3.3.0 |
| MODERATE | ognl:ognl | 3.3.4 | GHSA-crwc-vw2r-qr6m (CVE-2026-113730) | 3.4.13 | thymeleaf 3.1.5 (administrator document templates) |

- Fixes: Guava pinned to 33.8.0-jre, OpenTelemetry to 1.68.0, and Thymeleaf raised to 3.1.7 (built against OGNL 3.4.17; Thymeleaf 3.1.5 fails with OGNL 3.4: `NoSuchMethodError` on `OgnlContext.<init>`, seen in DocumentsIT). After the fixes DocumentsIT, DocumentRenderingTest, SandboxIT, ManualRunIT, ClaudeAIProviderContractTest, AiGatewayIT and LicenceReportTest pass, and the rescan has **no matches**.
- `npm audit --omit=dev` on the frontend: 0 vulnerabilities.

## SEC-52 — Sandbox images

- **Pinned by digest: verified.** `ImageRegistry.register` resolves the reference to its digest on the execution host and stores it. Runs create containers from the digest (`DockerExecutionEnvironment`). Unregistered images are unknown to the engine (SandboxIT.theEngineAcceptsOnlyMutualTlsAndOnlyRegisteredImagesAreKnown).
- **Scanned before registration: not run.** `deployment/images/scan-images.sh` scans every `aisep/*:1` image with Trivy, using its offline database (`docker save` piped into `trivy image --input`, no network, no database update). It writes `scans/<image>.json` and `SUMMARY.txt` and exits 2 on an unresolved Critical or High finding. Here it exits 3 (NOT RUN) because `aisep/trivy:1` has no vulnerability database (OPEN-P6-03).
