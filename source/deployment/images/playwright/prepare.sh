#!/usr/bin/env bash
# Fetches what the Playwright image needs on the build host: a Node.js 20+ build, Playwright and
# @playwright/test of one version, and the browsers that version uses.
#   NODE_DIR       Node.js installation to copy (default: the node on PATH)
#   PW_VERSION     Playwright version (default: the installed playwright CLI's version)
#   PW_BROWSERS_DIR existing PLAYWRIGHT_BROWSERS_PATH holding the browsers; otherwise they are
#                  downloaded with "playwright install" (needs the Playwright CDN)
#   PLAYWRIGHT_BROWSERS comma-separated browsers (default chromium,firefox,webkit)
set -euo pipefail
cd "$(dirname "$0")"
rm -rf node node_modules ms-playwright browsers.txt && mkdir -p node node_modules ms-playwright
NODE_DIR="${NODE_DIR:-$(dirname "$(dirname "$(command -v node)")")}"
cp -a "$NODE_DIR"/bin "$NODE_DIR"/lib "$NODE_DIR"/include node/ 2>/dev/null || true
# Only npm and corepack come from the Node.js installation; Playwright is installed below.
find node/lib/node_modules -mindepth 1 -maxdepth 1 ! -name npm ! -name corepack -exec rm -rf {} +
find node/bin -mindepth 1 -maxdepth 1 ! -name node ! -name npm ! -name npx ! -name corepack -exec rm -f {} +
PW_VERSION="${PW_VERSION:-$(npx --no-install playwright --version | awk '{print $2}')}"
work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT
(cd "$work" && npm init -y >/dev/null && npm install --no-audit --no-fund "playwright@$PW_VERSION" "@playwright/test@$PW_VERSION" >/dev/null)
cp -a "$work"/node_modules/. node_modules/
BROWSERS="${PLAYWRIGHT_BROWSERS:-chromium,firefox,webkit}"
if [ -n "${PW_BROWSERS_DIR:-}" ]; then
  have=()
  for b in ${BROWSERS//,/ }; do
    if ls -d "$PW_BROWSERS_DIR/$b"-* >/dev/null 2>&1; then
      cp -a "$PW_BROWSERS_DIR/$b"-* ms-playwright/; have+=("$b")
      [ "$b" = chromium ] && cp -a "$PW_BROWSERS_DIR"/chromium_headless_shell-* "$PW_BROWSERS_DIR"/ffmpeg-* ms-playwright/ 2>/dev/null || true
    else
      echo "WARNING: $b is not in $PW_BROWSERS_DIR; compatibility runs on $b will be Blocked" >&2
    fi
  done
  (IFS=,; echo "${have[*]}") > browsers.txt
  # Some hosts wrap browser binaries in scripts that exec "<binary>.real" by absolute path; restore the binaries.
  find ms-playwright -name '*.real' -type f | while read -r f; do mv -f "$f" "${f%.real}"; done
else
  PLAYWRIGHT_BROWSERS_PATH="$PWD/ms-playwright" node node_modules/playwright/cli.js install ${BROWSERS//,/ }
  echo "$BROWSERS" > browsers.txt
fi
echo "Playwright $PW_VERSION, browsers: $(cat browsers.txt)"
