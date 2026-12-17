#!/usr/bin/env bash
# Stops AI-SEP. In-flight requests finish (graceful shutdown); running jobs are released and resume
# after the next start (FR-ORC-010). Run as root: sudo /opt/ai-sep/deployment/stop.sh
set -euo pipefail
. "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/lib.sh"
require_root
if service_active; then
  log "Stopping $AISEP_UNIT"
  systemctl stop "$AISEP_UNIT"
  log "Stopped"
else
  log "$AISEP_UNIT is not running"
fi
