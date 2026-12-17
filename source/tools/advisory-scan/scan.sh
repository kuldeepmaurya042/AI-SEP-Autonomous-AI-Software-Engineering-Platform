#!/usr/bin/env bash
# Supplementary dependency scan of AI-SEP (SEC-50, D-236): matches the CycloneDX SBOM of the JAR
# against the GitHub Advisory Database (reviewed advisories) and runs npm audit on the frontend's
# production dependencies. Needs github.com and registry.npmjs.org. Dependency-Check and Trivy remain
# the scanners of record when their databases are available (deployment/images).
# Usage: tools/advisory-scan/scan.sh [report-dir]   (after an online build: target/classes/META-INF/sbom)
set -euo pipefail
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT="${1:-$SRC/target/advisory-scan}"
SBOM="$SRC/target/classes/META-INF/sbom/application.cdx.json"
[ -f "$SBOM" ] || { echo "ERROR: $SBOM missing: build with Maven online first" >&2; exit 1; }
mkdir -p "$OUT"
DB="$OUT/advisory-database"
if [ ! -d "$DB/.git" ]; then
  git clone -q --depth 1 --filter=blob:none --sparse https://github.com/github/advisory-database "$DB"
  git -C "$DB" sparse-checkout set advisories/github-reviewed
else
  git -C "$DB" pull -q --depth 1
fi
echo "advisory database commit $(git -C "$DB" rev-parse HEAD)" > "$OUT/database.txt"
R="${MAVEN_REPO:-$HOME/.m2/repository}"
(cd "$SRC" && mvn -q -o dependency:get -Dartifact=org.apache.maven:maven-artifact:3.9.11 >/dev/null 2>&1 \
  || mvn -q dependency:get -Dartifact=org.apache.maven:maven-artifact:3.9.11 >/dev/null)
CP="$R/org/apache/maven/maven-artifact/3.9.11/maven-artifact-3.9.11.jar"
for a in tools/jackson/core/jackson-databind tools/jackson/core/jackson-core com/fasterxml/jackson/core/jackson-annotations; do
  CP="$CP:$(ls "$R/$a"/*/*.jar | grep -v -e sources -e javadoc | sort -V | tail -1)"
done
status=0
java -cp "$CP" "$SRC/tools/advisory-scan/AdvisoryScan.java" "$SBOM" "$DB/advisories/github-reviewed" "$OUT/maven.md" || status=$?
(cd "$SRC/frontend" && npm audit --omit=dev --json > "$OUT/npm-audit.json") || status=2
python3 - "$OUT/npm-audit.json" <<'PY'
import json, sys
print("npm audit (production dependencies):", json.load(open(sys.argv[1])).get("metadata", {}).get("vulnerabilities"))
PY
exit $status
