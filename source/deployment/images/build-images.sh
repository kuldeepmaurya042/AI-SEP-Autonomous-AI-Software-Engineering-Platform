#!/usr/bin/env bash
# Builds the tool images from aisep/base:noble and aisep/base:resolute (run build-base.sh, then
# SUITE=resolute build-base.sh, first). Builds use the host
# network so APT reaches the Ubuntu mirror the same way the host does; set APT_PROXY to force a proxy.
# Usage: build-images.sh [image ...]   (default: all)
set -euo pipefail
cd "$(dirname "$0")"
args=(--network host)
[ -n "${APT_PROXY:-}" ] && args+=(--build-arg "http_proxy=${APT_PROXY}")
# Optional HTTPS Ubuntu mirror (APT_MIRROR), reached through HTTPS_PROXY, trusting APT_CA_FILE; the
# mirror and CA are used only while packages install and are not left in the images. The same CA is
# trusted by npm while the Node image installs pnpm (for TLS-inspecting proxies).
[ -n "${APT_MIRROR:-}" ] && args+=(--build-arg "APT_MIRROR=${APT_MIRROR}")
[ -n "${HTTPS_PROXY:-}" ] && [ -n "${APT_MIRROR:-}" ] && args+=(--build-arg "https_proxy=${HTTPS_PROXY}")
[ -n "${APT_CA_FILE:-}" ] && args+=(--secret "id=aptca,src=${APT_CA_FILE}")
# Gradle for the Java image: run java/prepare-gradle.sh first (GRADLE_VERSION=9.1.0 or later).
gradle_zip="$(ls java/gradle/gradle-*-bin.zip 2>/dev/null | head -1 || true)"
if [ -n "$gradle_zip" ]; then
  gradle_label="$(basename "$gradle_zip" -bin.zip)"
else
  gradle_label=absent
  echo "WARNING: java/gradle has no Gradle distribution; aisep/java:1 will build Maven projects only." >&2
  echo "         Run GRADLE_VERSION=<9.1.0 or later> java/prepare-gradle.sh and rebuild to add Gradle." >&2
fi
for image in ${IMAGES:-java node python egress-proxy}; do
  extra=()
  [ "$image" = java ] && extra+=(--build-arg "GRADLE_LABEL=$gradle_label")
  docker build "${args[@]}" "${extra[@]}" -t "aisep/${image}:1" "$image"
  docker image inspect "aisep/${image}:1" --format "aisep/${image}:1 {{.Id}}"
done
# Parsing image: resolve Tika on the build host, then build on top of aisep/java.
if command -v mvn >/dev/null; then
  (cd parse && mvn -B -q dependency:copy-dependencies -DoutputDirectory=lib)
  docker build "${args[@]}" -t aisep/parse:1 parse
  docker image inspect aisep/parse:1 --format "aisep/parse:1 {{.Id}}"
fi
# Test runner images (M12): Playwright and k6 need files fetched on the build host first.
if [ -x playwright/prepare.sh ] && [ -f playwright/browsers.txt ]; then
  docker build "${args[@]}" -t aisep/playwright:1 playwright
  docker image inspect aisep/playwright:1 --format "aisep/playwright:1 {{.Id}}"
fi
if [ -f k6/k6 ]; then
  docker build "${args[@]}" -t aisep/k6:1 k6
  docker image inspect aisep/k6:1 --format "aisep/k6:1 {{.Id}}"
fi
# Security scanner images (M14): ZAP, Trivy and Dependency-Check need files fetched on the build host first.
if compgen -G "zap/ZAP_*" >/dev/null; then
  docker build "${args[@]}" -t aisep/zap:1 zap
  docker image inspect aisep/zap:1 --format "aisep/zap:1 {{.Id}}"
fi
if [ -f trivy/trivy ]; then
  docker build "${args[@]}" -t aisep/trivy:1 trivy
  docker image inspect aisep/trivy:1 --format "aisep/trivy:1 {{.Id}}"
fi
if [ -d depcheck/dependency-check ]; then
  docker build "${args[@]}" --build-arg "DATA_LABEL=${DC_DATA_LABEL:-NVD}" -t aisep/depcheck:1 depcheck
  docker image inspect aisep/depcheck:1 --format "aisep/depcheck:1 {{.Id}}"
fi
# Document rendering image (M15): run render/prepare.sh on the build host first (PlantUML LGPL, Mermaid CLI).
# Register it in Execution settings as name "render", purpose TOOL (setting aisep.documents.render-image).
if [ -f render/plantuml.jar ] && [ -d render/mmdc ]; then
  docker build "${args[@]}" -t aisep/render:1 render
  docker image inspect aisep/render:1 --format "aisep/render:1 {{.Id}}"
fi
