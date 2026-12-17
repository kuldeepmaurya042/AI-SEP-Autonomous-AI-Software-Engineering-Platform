#!/usr/bin/env bash
# Downloads the ZAP Linux release from GitHub and checks its SHA-256 against ZAP's own release index
# (ZapVersions.xml), then unpacks it here for the image build.
set -euo pipefail
cd "$(dirname "$0")"
ZAP_VERSION="${ZAP_VERSION:-2.17.0}"
file="ZAP_${ZAP_VERSION}_Linux.tar.gz"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
curl -fsSL -o "$tmp/$file" "https://github.com/zaproxy/zaproxy/releases/download/v${ZAP_VERSION}/$file"
curl -fsSL -o "$tmp/ZapVersions.xml" "https://raw.githubusercontent.com/zaproxy/zap-admin/master/ZapVersions.xml"
expected="$(grep -A2 "<file>$file</file>" "$tmp/ZapVersions.xml" | sed -n 's/.*<hash>SHA-256:\([0-9a-f]*\)<\/hash>.*/\1/p')"
actual="$(sha256sum "$tmp/$file" | awk '{print $1}')"
[ -n "$expected" ] && [ "$expected" = "$actual" ] || { echo "ZAP checksum mismatch ($actual vs ${expected:-none})" >&2; exit 1; }
rm -rf "ZAP_${ZAP_VERSION}"
tar -xzf "$tmp/$file" -C .
echo "ZAP $ZAP_VERSION ($actual)"
