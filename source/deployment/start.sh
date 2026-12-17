#!/usr/bin/env bash
# Starts AI-SEP under systemd after checking the prerequisites, then waits until it reports ready
# (SDD 17.1). Run as root: sudo /opt/ai-sep/deployment/start.sh
set -euo pipefail
. "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/lib.sh"
require_root
require_java
[ -r "$AISEP_CONFIG" ] || die "configuration $AISEP_CONFIG is missing"
[ -r "$AISEP_SECRETS" ] || die "secrets file $AISEP_SECRETS is missing"
[ "$(stat -c %a "$AISEP_SECRETS")" = 640 ] || [ "$(stat -c %a "$AISEP_SECRETS")" = 600 ] \
  || die "$AISEP_SECRETS must not be readable by others (chmod 0640)"
for key in AISEP_DB_PASSWORD AISEP_DB_OWNER_PASSWORD AISEP_MASTER_KEYS; do
  [ -n "$(secret "$key")" ] || die "$key is empty in $AISEP_SECRETS"
done
[[ "$(secret AISEP_MASTER_KEYS)" =~ ^v[0-9]+: ]] || die "AISEP_MASTER_KEYS must look like v1:<base64>"
grep -v '^[[:space:]]*#' "$AISEP_CONFIG" | grep -q 'example\.com' && log "WARNING: $AISEP_CONFIG still contains example.com values"
STORAGE="$(storage_root)"
runuser -u "$AISEP_USER" -- test -w "$STORAGE" || die "storage $STORAGE is not writable by $AISEP_USER"
if [[ "$(health_url)" == https:* ]]; then
  while IFS= read -r f; do
    runuser -u "$AISEP_USER" -- test -r "$f" || die "TLS file $f is missing or not readable by $AISEP_USER"
  done < <(grep -E '^[ ]+(certificate|private-key):' "$AISEP_CONFIG" | grep -oE 'file:[^ #]+' | sed 's/^file://')
fi
CERTS="$(yaml_value execution tls-cert-path)"
if [ -n "$CERTS" ]; then
  for f in ca.pem cert.pem key.pem; do
    runuser -u "$AISEP_USER" -- test -r "$CERTS/$f" || log "WARNING: $CERTS/$f is not readable: sandboxes will be unavailable"
  done
fi
command -v pg_dump >/dev/null || log "WARNING: pg_dump not found: the daily backup (ai-sep-backup.timer) will fail; install postgresql-client-18"
systemctl is-enabled --quiet ai-sep-backup.timer 2>/dev/null || log "WARNING: ai-sep-backup.timer is not enabled: no scheduled backups (NFR-REC-01)"
if service_active; then
  log "$AISEP_UNIT is already running"
else
  log "Starting $AISEP_UNIT (version $(installed_version))"
  systemctl start "$AISEP_UNIT"
fi
wait_ready "${AISEP_START_TIMEOUT:-300}"
log "AI-SEP is ready: $(health_url)"
if [ -f "$STORAGE/bootstrap/token" ]; then
  log "No administrator yet: open <public-base-url>/setup with the token in $STORAGE/bootstrap/token"
fi
