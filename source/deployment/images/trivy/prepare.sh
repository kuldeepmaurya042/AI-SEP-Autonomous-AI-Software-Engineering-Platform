#!/usr/bin/env bash
# Downloads a Trivy release from GitHub and checks its SHA-256 against the release checksums file.
# Versions 0.69.4-0.69.6 were compromised in March 2026 and are refused.
# Optional: TRIVY_CACHE_DIR=<dir> with an offline vulnerability database (db/trivy.db, db/metadata.json
# and optionally java-db/) prepared by the administrator; without it, vulnerability scans report
# "not run" while configuration and secret scans work offline.
set -euo pipefail
cd "$(dirname "$0")"
TRIVY_VERSION="${TRIVY_VERSION:-0.76.2}"
case "$TRIVY_VERSION" in 0.69.4|0.69.5|0.69.6) echo "Trivy $TRIVY_VERSION is a known-compromised release" >&2; exit 1;; esac
base="https://github.com/aquasecurity/trivy/releases/download/v${TRIVY_VERSION}"
file="trivy_${TRIVY_VERSION}_Linux-64bit.tar.gz"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
curl -fsSL -o "$tmp/$file" "$base/$file"
curl -fsSL -o "$tmp/checksums.txt" "$base/trivy_${TRIVY_VERSION}_checksums.txt"
expected="$(grep " $file\$" "$tmp/checksums.txt" | awk '{print $1}')"
actual="$(sha256sum "$tmp/$file" | awk '{print $1}')"
[ -n "$expected" ] && [ "$expected" = "$actual" ] || { echo "Trivy checksum mismatch" >&2; exit 1; }
tar -xzf "$tmp/$file" -C "$tmp" trivy
cp "$tmp/trivy" ./trivy
rm -rf trivy-cache; mkdir -p trivy-cache
if [ -n "${TRIVY_CACHE_DIR:-}" ]; then cp -a "$TRIVY_CACHE_DIR/." trivy-cache/; fi
echo "Trivy $TRIVY_VERSION ($actual); vulnerability database: $([ -f trivy-cache/db/trivy.db ] && echo present || echo absent)"
