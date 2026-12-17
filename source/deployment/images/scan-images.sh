#!/usr/bin/env bash
# Scans the built sandbox images for known vulnerabilities with Trivy before they are registered
# (SEC-52, SDD 9.2). Run on the execution host after build-images.sh. Uses the aisep/trivy:1 image and
# its offline vulnerability database (trivy/prepare.sh with TRIVY_CACHE_DIR); Trivy never downloads a
# database here. Writes scans/<image>.json and scans/SUMMARY.txt, and exits 2 when an image has an
# unresolved Critical or High vulnerability, 3 when the database is missing (scan NOT RUN).
# Usage: scan-images.sh [image ...]   (default: every aisep/*:1 image)
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p scans
if [ "$(docker run --rm --entrypoint cat aisep/trivy:1 /etc/aisep-trivy-db)" != "present" ]; then
  echo "NOT RUN: aisep/trivy:1 has no vulnerability database; rebuild it with TRIVY_CACHE_DIR (trivy/prepare.sh)." | tee scans/SUMMARY.txt >&2
  exit 3
fi
images=("$@")
[ ${#images[@]} -gt 0 ] || mapfile -t images < <(docker images --format '{{.Repository}}:{{.Tag}}' | grep '^aisep/.*:1$' | sort)
: > scans/SUMMARY.txt
blocking=0
for image in "${images[@]}"; do
  name="${image#aisep/}"; name="${name%:1}"
  digest="$(docker image inspect "$image" --format '{{.Id}}')"
  docker save "$image" | docker run --rm -i --network none --entrypoint sh aisep/trivy:1 -c \
    'cat > /tmp/image.tar && trivy image --quiet --cache-dir /opt/trivy-cache --skip-db-update --skip-java-db-update --offline-scan --format json --input /tmp/image.tar' \
    > "scans/$name.json"
  counts="$(python3 - "scans/$name.json" <<'PY'
import json, sys, collections
c = collections.Counter(v.get("Severity", "UNKNOWN") for r in json.load(open(sys.argv[1])).get("Results", []) for v in r.get("Vulnerabilities") or [])
print(" ".join(f"{k}={c[k]}" for k in ("CRITICAL", "HIGH", "MEDIUM", "LOW", "UNKNOWN")))
PY
)"
  echo "$image $digest $counts" | tee -a scans/SUMMARY.txt
  case "$counts" in *"CRITICAL=0 HIGH=0"*) ;; *) blocking=1 ;; esac
done
[ "$blocking" -eq 0 ] || { echo "Images with Critical or High vulnerabilities: update their packages and rebuild before registering." >&2; exit 2; }
