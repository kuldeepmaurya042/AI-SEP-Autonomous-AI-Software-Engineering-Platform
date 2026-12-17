#!/usr/bin/env bash
# Fetches what the document rendering image needs on the build host (the image build reaches no public
# registry): PlantUML (LGPL edition, checksum from Maven Central) and Mermaid CLI with its npm
# dependencies (its browser download is skipped; it uses the Chromium of aisep/playwright:1).
set -euo pipefail
cd "$(dirname "$0")"
PLANTUML_VERSION="${PLANTUML_VERSION:-1.2026.9}"
MMDC_VERSION="${MMDC_VERSION:-12.2.0}"
url="https://repo.maven.apache.org/maven2/net/sourceforge/plantuml/plantuml-lgpl/${PLANTUML_VERSION}/plantuml-lgpl-${PLANTUML_VERSION}.jar"
curl -fsSL -o plantuml.jar "$url"
expected="$(curl -fsSL "$url.sha1" | awk '{print $1}')"
actual="$(sha1sum plantuml.jar | awk '{print $1}')"
[ -n "$expected" ] && [ "$expected" = "$actual" ] || { echo "PlantUML checksum mismatch" >&2; rm -f plantuml.jar; exit 1; }
rm -rf mmdc && mkdir -p mmdc
(cd mmdc && npm init -y >/dev/null && PUPPETEER_SKIP_DOWNLOAD=1 npm install --no-audit --no-fund "@mermaid-js/mermaid-cli@$MMDC_VERSION" >/dev/null)
echo "PlantUML $PLANTUML_VERSION (sha1 $actual), Mermaid CLI $MMDC_VERSION"
