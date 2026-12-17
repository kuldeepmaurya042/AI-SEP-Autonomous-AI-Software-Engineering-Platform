#!/usr/bin/env bash
# Assembles the AI-SEP delivery package (SDD 17.1, master spec §3.1) from a verified build:
#   ./mvnw -Prelease clean verify      (runs this script at the end), or after "./mvnw clean verify":
#   deployment/package.sh
# Output: target/release/AI-SEP-<version>.tar.gz and its .sha256, unpacking to AI-SEP/ with
#   ai-sep.jar, application.yml, README.md, VERSION, LICENSES/, docs/, deployment/
# Set AISEP_LICENCE_OWNER to put the owner's name into LICENSES/AI-SEP-LICENSE.txt.
set -euo pipefail
SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ROOT="$(cd "$SRC/.." && pwd)"
JAR="$SRC/target/ai-sep.jar"
REPORT="$SRC/target/licences/THIRD-PARTY-LICENSES.md"
[ -f "$JAR" ] || { echo "ERROR: $JAR missing: build first (./mvnw clean verify)" >&2; exit 1; }
[ -f "$REPORT" ] || { echo "ERROR: $REPORT missing: the licence report test did not run" >&2; exit 1; }
# SEC-51: the CycloneDX SBOM must be in the JAR. The CycloneDX plugin runs only when Maven is online.
unzip -l "$JAR" META-INF/sbom/application.cdx.json >/dev/null 2>&1 \
  || { echo "ERROR: the JAR has no SBOM (META-INF/sbom/application.cdx.json): build with Maven online" >&2; exit 1; }
VERSION="$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$SRC/pom.xml" | sed -n 2p)"
OWNER="${AISEP_LICENCE_OWNER:-the organization that installed it}"
OUTDIR="$SRC/target/release"
STAGE="$OUTDIR/stage/AI-SEP"
rm -rf "$OUTDIR/stage" && mkdir -p "$STAGE/deployment/service" "$STAGE/deployment/postgres" \
  "$STAGE/deployment/execution-host" "$STAGE/LICENSES" "$STAGE/docs"

cp "$JAR" "$STAGE/ai-sep.jar"
mkdir -p "$STAGE/sbom" && unzip -p "$JAR" META-INF/sbom/application.cdx.json > "$STAGE/sbom/ai-sep.cdx.json"
echo "$VERSION" > "$STAGE/VERSION"
cp "$SRC/deployment/application.yml" "$STAGE/application.yml"
cp "$SRC/deployment/README.md" "$STAGE/README.md"
for f in lib.sh install.sh start.sh stop.sh backup.sh restore.sh audit-archive.sh application.yml secrets.env.example; do
  cp "$SRC/deployment/$f" "$STAGE/deployment/$f"
done
cp "$SRC/deployment/service/ai-sep.service" "$SRC/deployment/service/ai-sep-backup.service" \
  "$SRC/deployment/service/ai-sep-backup.timer" "$STAGE/deployment/service/"
cp "$SRC/deployment/postgres/create-roles.sql" "$SRC/deployment/postgres/create-roles.sh" "$STAGE/deployment/postgres/"
cp "$SRC/deployment/execution-host/setup.sh" "$STAGE/deployment/execution-host/"
chmod 0755 "$STAGE"/deployment/*.sh "$STAGE"/deployment/*/*.sh

sed "s/@OWNER@/$OWNER/g; s/@YEAR@/$(date -u +%Y)/g" "$SRC/deployment/AI-SEP-LICENSE.txt" > "$STAGE/LICENSES/AI-SEP-LICENSE.txt"
cp "$REPORT" "$SRC/target/licences/THIRD-PARTY-LICENSES.csv" "$STAGE/LICENSES/"
cp "$SRC/LICENSES/document-rendering.md" "$STAGE/LICENSES/"
cp "$ROOT/LICENSE" "$STAGE/LICENSES/LICENSE-APACHE-2.0.txt"
cp "$ROOT/NOTICE" "$STAGE/LICENSES/NOTICE"
for doc in installation-guide.md backup-and-recovery.md administrator-manual.md user-manual.md api-reference.md release-notes.md; do
  cp "$ROOT/docs/manuals/$doc" "$STAGE/docs/"  # every manual ships; a missing one fails the package
done
# The OpenAPI document generated from the code (kept identical to it by OpenApiIT).
cp "$SRC/frontend/src/api/openapi.json" "$STAGE/docs/openapi.json"

TAR="$OUTDIR/AI-SEP-$VERSION.tar.gz"
tar -C "$OUTDIR/stage" --owner=0 --group=0 --sort=name -czf "$TAR" AI-SEP
( cd "$OUTDIR" && sha256sum "$(basename "$TAR")" > "$(basename "$TAR").sha256" )
rm -rf "$OUTDIR/stage"
echo "Package: $TAR ($(du -h "$TAR" | cut -f1))"
cat "$TAR.sha256"
