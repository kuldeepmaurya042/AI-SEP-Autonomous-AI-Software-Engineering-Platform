#!/usr/bin/env bash
# Downloads the OWASP Dependency-Check CLI from Maven Central and checks its published SHA-256.
# The vulnerability data is built here, on the build host, from the NVD: set NVD_API_KEY (NVD API) or
# NVD_DATAFEED (URL of an NVD datafeed mirror, e.g. https://mirror.example/nvdcve-{0}.json.gz).
# Without either, the image has no data and Dependency-Check scans report "not run".
set -euo pipefail
cd "$(dirname "$0")"
DC_VERSION="${DC_VERSION:-13.0.0}"
url="https://repo.maven.apache.org/maven2/org/owasp/dependency-check-cli/${DC_VERSION}/dependency-check-cli-${DC_VERSION}-release.zip"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
curl -fsSL -o "$tmp/dc.zip" "$url"
expected="$(curl -fsSL "$url.sha256" | awk '{print $1}')"
actual="$(sha256sum "$tmp/dc.zip" | awk '{print $1}')"
[ -n "$expected" ] && [ "$expected" = "$actual" ] || { echo "Dependency-Check checksum mismatch" >&2; exit 1; }
rm -rf dependency-check data; unzip -q "$tmp/dc.zip" -d .; mkdir -p data
update=()
[ -n "${NVD_API_KEY:-}" ] && update+=(--nvdApiKey "$NVD_API_KEY")
[ -n "${NVD_DATAFEED:-}" ] && update+=(--nvdDatafeed "$NVD_DATAFEED")
if [ ${#update[@]} -gt 0 ]; then
  mkdir -p "$tmp/empty"
  ./dependency-check/bin/dependency-check.sh --updateonly --data "$PWD/data" --disableVersionCheck "${update[@]}"
fi
echo "Dependency-Check $DC_VERSION ($actual); data: $([ -f data/odc.mv.db ] && echo present || echo absent)"
