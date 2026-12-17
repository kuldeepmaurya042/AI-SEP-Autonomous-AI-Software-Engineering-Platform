#!/usr/bin/env bash
# Backs up AI-SEP: the database with pg_dump (custom format), then the artifact storage, then the
# configuration and secrets (SDD 16; NFR-REC-01; DATA-12). The database dump is taken first, so every
# file a database row refers to is already in storage when storage is copied. Safe while AI-SEP runs.
# Run as root:
#   sudo /opt/ai-sep/deployment/backup.sh [--label NAME] [--dest DIR] [--keep N] [--no-secrets]
# Result: <dest>/ai-sep-<UTC timestamp>[-label]/ with db.dump, storage/, config/, MANIFEST and SHA256SUMS.
# Needs pg_dump of PostgreSQL 18 (postgresql-client-18) on this host.
set -euo pipefail
. "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/lib.sh"

LABEL=""
DEST="$AISEP_BACKUPS"
KEEP="${AISEP_BACKUP_KEEP:-7}"
SECRETS=true
while [ $# -gt 0 ]; do
  case "$1" in
    --label) LABEL="-$2"; shift 2 ;;
    --dest) DEST="$2"; shift 2 ;;
    --keep) KEEP="$2"; shift 2 ;;
    --no-secrets) SECRETS=false; shift ;;
    -h|--help) sed -n '2,9p' "$0"; exit 0 ;;
    *) die "unknown option: $1" ;;
  esac
done
require_root
[[ "$KEEP" =~ ^[0-9]+$ ]] || die "--keep must be a number"
command -v pg_dump >/dev/null || die "pg_dump not found (install postgresql-client-18)"
command -v rsync >/dev/null || die "rsync not found"
PGDUMP_MAJOR="$(pg_dump --version | sed -E 's/.* ([0-9]+)(\.[0-9]+)*.*/\1/')"
[ "$PGDUMP_MAJOR" -ge 18 ] || die "pg_dump $PGDUMP_MAJOR is older than the PostgreSQL 18 server"

install -d -m 0700 "$DEST"
exec 9>"$DEST/.backup.lock"
flock -n 9 || die "another backup is running"

STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT="$DEST/ai-sep-$STAMP$LABEL"
WORK="$OUT.partial"
rm -rf "$WORK"
install -d -m 0700 "$WORK" "$WORK/config"
STORAGE="$(storage_root)"
START=$(date +%s)

db_env
PGPASSWORD="$(secret AISEP_DB_OWNER_PASSWORD)"
export PGPASSWORD
log "Dumping database $PGDATABASE on $PGHOST:$PGPORT"
DUMP_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
pg_dump --format=custom --compress=6 --no-password --file="$WORK/db.dump"
SERVER_VERSION="$(psql --no-password -Atc 'SHOW server_version' 2>/dev/null || echo unknown)"
unset PGPASSWORD

log "Copying storage $STORAGE"
STORAGE_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
rsync -a --numeric-ids "$STORAGE/" "$WORK/storage/"

cp -p "$AISEP_CONFIG" "$WORK/config/application.yml"
if $SECRETS; then
  cp -p "$AISEP_SECRETS" "$WORK/config/secrets.env"
  chmod 0600 "$WORK/config/secrets.env"
fi
[ -d "$AISEP_ETC/tls" ] && cp -rp "$AISEP_ETC/tls" "$WORK/config/tls"
[ -d "$AISEP_ETC/exec-tls" ] && cp -rp "$AISEP_ETC/exec-tls" "$WORK/config/exec-tls"

FILES="$(find "$WORK/storage" -type f | wc -l)"
BYTES="$(du -sb "$WORK/storage" | cut -f1)"
cat > "$WORK/MANIFEST" <<MANIFEST
format=ai-sep-backup/1
application_version=$(installed_version)
host=$(hostname)
database=$PGDATABASE
database_server_version=$SERVER_VERSION
pg_dump_version=$(pg_dump --version)
database_dumped_at=$DUMP_AT
storage_copied_at=$STORAGE_AT
storage_files=$FILES
storage_bytes=$BYTES
secrets_included=$SECRETS
MANIFEST
( cd "$WORK" && sha256sum db.dump MANIFEST > SHA256SUMS && find storage config -type f -print0 | sort -z | xargs -0 -r sha256sum >> SHA256SUMS )
mv "$WORK" "$OUT"
log "Backup complete: $OUT ($(du -sh "$OUT" | cut -f1), $FILES storage files, $(( $(date +%s) - START ))s)"

# Retention: keep the newest $KEEP unlabelled backups; labelled ones (e.g. pre-upgrade) are kept.
if [ "$KEEP" -gt 0 ]; then
  find "$DEST" -maxdepth 1 -type d -regextype posix-extended -regex '.*/ai-sep-[0-9]{8}T[0-9]{6}Z' -printf '%f\n' \
    | sort -r | tail -n +"$((KEEP + 1))" | while read -r old; do rm -rf "${DEST:?}/$old"; log "Removed old backup $old"; done
fi
echo "$OUT"
