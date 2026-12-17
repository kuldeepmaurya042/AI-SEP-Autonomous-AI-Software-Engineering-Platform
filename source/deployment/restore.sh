#!/usr/bin/env bash
# Restores an AI-SEP backup made by backup.sh (SDD 16; NFR-REC-02). Run as root:
#   sudo /opt/ai-sep/deployment/restore.sh <backup-dir> [--with-config] [--yes] [--no-start]
# --with-config  also restores application.yml, secrets.env and TLS files (a clean host after install.sh)
# --yes          do not ask before replacing a database that already holds AI-SEP data
# The service is stopped, checksums are verified, the database is restored in one transaction
# (all or nothing), storage is replaced with the backup's copy, and the service is started again.
# The database roles must exist on the server (deployment/postgres/create-roles.sh) with the
# passwords of the secrets file in use.
set -euo pipefail
. "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/lib.sh"

SRC=""
WITH_CONFIG=false
YES=false
START_AFTER=true
while [ $# -gt 0 ]; do
  case "$1" in
    --with-config) WITH_CONFIG=true; shift ;;
    --yes) YES=true; shift ;;
    --no-start) START_AFTER=false; shift ;;
    -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
    -*) die "unknown option: $1" ;;
    *) SRC="$1"; shift ;;
  esac
done
require_root
[ -n "$SRC" ] || die "usage: restore.sh <backup-dir> [--with-config] [--yes] [--no-start]"
SRC="$(readlink -f "$SRC")"
[ -f "$SRC/MANIFEST" ] && [ -f "$SRC/db.dump" ] && [ -f "$SRC/SHA256SUMS" ] || die "$SRC is not an AI-SEP backup"
grep -q '^format=ai-sep-backup/1$' "$SRC/MANIFEST" || die "unsupported backup format"
command -v pg_restore >/dev/null || die "pg_restore not found (install postgresql-client-18)"
START=$(date +%s)

log "Verifying checksums of $SRC"
( cd "$SRC" && sha256sum --quiet --check SHA256SUMS ) || die "checksum verification failed: the backup is damaged"
log "Backup of $(sed -n 's/^application_version=//p' "$SRC/MANIFEST") taken $(sed -n 's/^database_dumped_at=//p' "$SRC/MANIFEST") on $(sed -n 's/^host=//p' "$SRC/MANIFEST")"

if service_active; then
  log "Stopping $AISEP_UNIT"
  systemctl stop "$AISEP_UNIT"
fi

if $WITH_CONFIG; then
  log "Restoring configuration into $AISEP_ETC"
  install -d -m 0750 -o root -g "$AISEP_USER" "$AISEP_ETC" "$AISEP_ETC/tls" "$AISEP_ETC/exec-tls"
  install -m 0640 -o root -g "$AISEP_USER" "$SRC/config/application.yml" "$AISEP_CONFIG"
  if [ -f "$SRC/config/secrets.env" ]; then
    install -m 0640 -o root -g "$AISEP_USER" "$SRC/config/secrets.env" "$AISEP_SECRETS"
  else
    log "WARNING: the backup holds no secrets; keep the current $AISEP_SECRETS (its master key must match the backup)"
  fi
  for d in tls exec-tls; do
    if [ -d "$SRC/config/$d" ]; then
      cp -rp "$SRC/config/$d/." "$AISEP_ETC/$d/"
      chown -R root:"$AISEP_USER" "$AISEP_ETC/$d"
      chmod -R g+rX,o-rwx "$AISEP_ETC/$d"
    fi
  done
fi
[ -r "$AISEP_CONFIG" ] && [ -r "$AISEP_SECRETS" ] || die "no configuration: use --with-config or install it first"

db_env
PGPASSWORD="$(secret AISEP_DB_OWNER_PASSWORD)"
export PGPASSWORD
TABLES="$(psql --no-password -Atc "SELECT count(*) FROM pg_tables WHERE schemaname = 'public'")" \
  || die "cannot connect to $PGDATABASE on $PGHOST:$PGPORT as aisep_owner"
if [ "$TABLES" -gt 0 ] && ! $YES; then
  read -r -p "Database $PGDATABASE on $PGHOST holds $TABLES tables. Replace it with the backup? [type yes] " answer
  [ "$answer" = yes ] || die "aborted"
fi
log "Restoring database $PGDATABASE on $PGHOST:$PGPORT"
pg_restore --no-password --dbname="$PGDATABASE" --clean --if-exists --no-owner --role=aisep_owner \
  --single-transaction --exit-on-error "$SRC/db.dump"
unset PGPASSWORD

STORAGE="$(storage_root)"
log "Restoring storage into $STORAGE"
install -d -m 0750 -o "$AISEP_USER" -g "$AISEP_USER" "$STORAGE"
rsync -a --delete --numeric-ids "$SRC/storage/" "$STORAGE/"
chown -R "$AISEP_USER:$AISEP_USER" "$STORAGE"

log "Restore of data finished in $(( $(date +%s) - START ))s"
if $START_AFTER; then
  "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/start.sh"
fi
log "Restore complete in $(( $(date +%s) - START ))s"
