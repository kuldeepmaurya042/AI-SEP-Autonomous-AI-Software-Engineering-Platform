#!/usr/bin/env bash
# Downloads a k6 release from GitHub and checks its SHA-256 against the release checksums file.
set -euo pipefail
cd "$(dirname "$0")"
K6_VERSION="${K6_VERSION:-v1.3.0}"
base="https://github.com/grafana/k6/releases/download/$K6_VERSION"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
curl -fsSL -o "$tmp/k6.tgz" "$base/k6-$K6_VERSION-linux-amd64.tar.gz"
curl -fsSL -o "$tmp/checksums.txt" "$base/k6-$K6_VERSION-checksums.txt"
expected="$(grep "k6-$K6_VERSION-linux-amd64.tar.gz" "$tmp/checksums.txt" | awk '{print $1}')"
actual="$(sha256sum "$tmp/k6.tgz" | awk '{print $1}')"
[ -n "$expected" ] && [ "$expected" = "$actual" ] || { echo "k6 checksum mismatch" >&2; exit 1; }
tar -xzf "$tmp/k6.tgz" -C "$tmp"
cp "$tmp/k6-$K6_VERSION-linux-amd64/k6" ./k6
echo "k6 $K6_VERSION ($actual)"
