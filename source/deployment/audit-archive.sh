#!/usr/bin/env bash
# Archives audit records older than the retention period (DATA-09). AI-SEP itself never deletes audit
# records; this operator procedure exports them to a checksummed archive, then removes exactly the
# exported records as the schema owner and leaves a chain anchor (sequence number and hash of the last
# archived record), so "Verify hash chain" still succeeds for the records that remain (FR-AUD-003).
# Run as root:
#   sudo /opt/ai-sep/deployment/audit-archive.sh --retention          # cut-off from Settings > Audit retention
#   sudo /opt/ai-sep/deployment/audit-archive.sh --before 2025-01-01  # records before this UTC date
#        [--dest DIR] [--yes]
# Result: <dest>/audit-<first>-<last>-<UTC timestamp>/ with audit.csv, MANIFEST and SHA256SUMS. Copy it
# to long-term storage: the archived records exist nowhere else afterwards (not in later backups).
# Needs psql of PostgreSQL 18 (postgresql-client-18) on this host.
set -euo pipefail
. "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/lib.sh"

MODE=""
BEFORE=""
DEST="$AISEP_BACKUPS/audit-archives"
YES=false
while [ $# -gt 0 ]; do
  case "$1" in
    --retention) MODE=retention; shift ;;
    --before) MODE=before; BEFORE="$2"; shift 2 ;;
    --dest) DEST="$2"; shift 2 ;;
    --yes) YES=true; shift ;;
    -h|--help) sed -n '2,13p' "$0"; exit 0 ;;
    *) die "unknown option: $1" ;;
  esac
done
require_root
[ -n "$MODE" ] || die "give --retention or --before YYYY-MM-DD"
command -v psql >/dev/null || die "psql not found (install postgresql-client-18)"

db_env
PGPASSWORD="$(secret AISEP_DB_OWNER_PASSWORD)"
export PGPASSWORD
q() { psql -X -v ON_ERROR_STOP=1 -Atq "$@"; }

if [ "$MODE" = retention ]; then
  DAYS="$(q -c "SELECT value ->> 'retentionDays' FROM platform_settings WHERE key = 'runtime.audit'")"
  [ -n "$DAYS" ] || DAYS="$(yaml_get aisep.audit.retention-days)"
  DAYS="${DAYS:-0}"
  [[ "$DAYS" =~ ^[0-9]+$ ]] || die "retention days '$DAYS' is not a number"
  [ "$DAYS" -gt 0 ] || die "the audit retention is indefinite (0 days); nothing is archived"
  CUTOFF="$(q -c "SELECT to_char((now() - make_interval(days => $DAYS)) AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"')")"
else
  [[ "$BEFORE" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || die "--before needs a date like 2025-01-01"
  CUTOFF="${BEFORE}T00:00:00Z"
fi

# Archive a contiguous prefix of the chain: every record before the first one at or after the cut-off.
RANGE="$(q -F ' ' -c "
  WITH stop AS (SELECT min(seq) AS s FROM audit_log WHERE occurred_at >= TIMESTAMPTZ '$CUTOFF')
  SELECT min(seq), max(seq), count(*) FROM audit_log, stop WHERE stop.s IS NULL OR seq < stop.s")"
read -r FIRST LAST COUNT <<<"$RANGE"
if [ -z "$FIRST" ] || [ "${COUNT:-0}" -eq 0 ]; then
  log "No audit records before $CUTOFF; nothing to archive"
  exit 0
fi
read -r LAST_HASH OLDEST NEWEST <<<"$(q -F ' ' -c "
  SELECT encode(hash, 'hex'),
         to_char((SELECT min(occurred_at) FROM audit_log WHERE seq BETWEEN $FIRST AND $LAST) AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"'),
         to_char(occurred_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"')
    FROM audit_log WHERE seq = $LAST")"

log "Audit records $FIRST..$LAST ($COUNT records, $OLDEST .. $NEWEST) are older than $CUTOFF"
if ! $YES; then
  read -r -p "Export them to $DEST and remove them from the database? Type yes: " answer
  [ "$answer" = yes ] || die "cancelled"
fi

STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
NAME="audit-$FIRST-$LAST-$STAMP"
install -d -m 0700 "$DEST"
OUT="$DEST/$NAME"
WORK="$OUT.partial"
rm -rf "$WORK" && install -d -m 0700 "$WORK"

q -c "\\copy (SELECT seq, occurred_at, actor_id, actor_type, event_type, project_id, target_json, outcome, correlation_id,
              encode(prev_hash, 'hex') AS prev_hash, encode(hash, 'hex') AS hash
         FROM audit_log WHERE seq BETWEEN $FIRST AND $LAST ORDER BY seq) TO '$WORK/audit.csv' WITH (FORMAT csv, HEADER)"
EXPORTED=$(( $(wc -l < "$WORK/audit.csv") - 1 ))
# A target can span lines inside quotes; count records by their leading sequence number instead when they differ.
if [ "$EXPORTED" -ne "$COUNT" ]; then
  EXPORTED="$(grep -cE '^[0-9]+,' "$WORK/audit.csv" || true)"
fi
[ "$EXPORTED" -eq "$COUNT" ] || die "exported $EXPORTED records, expected $COUNT; nothing was removed (see $WORK)"
grep -q "^$LAST,.*,$LAST_HASH\$" "$WORK/audit.csv" || die "the last exported record does not carry hash $LAST_HASH; nothing was removed"
ARCHIVE_SHA="$(sha256sum "$WORK/audit.csv" | cut -d' ' -f1)"
cat > "$WORK/MANIFEST" <<MANIFEST
format=ai-sep-audit-archive/1
application_version=$(installed_version)
database=$PGDATABASE
cutoff=$CUTOFF
first_seq=$FIRST
last_seq=$LAST
records=$COUNT
oldest_at=$OLDEST
newest_at=$NEWEST
last_hash=$LAST_HASH
archive_sha256=$ARCHIVE_SHA
created_at=$STAMP
created_on=$(hostname)
MANIFEST
(cd "$WORK" && sha256sum audit.csv MANIFEST > SHA256SUMS)
mv "$WORK" "$OUT"

# Remove exactly the exported records and write the anchor, in one transaction. The table lock keeps
# AI-SEP from appending while the append-only trigger is briefly disabled; nothing changes on failure.
q <<SQL
BEGIN;
LOCK TABLE audit_log IN ACCESS EXCLUSIVE MODE;
SELECT encode(hash, 'hex') = '$LAST_HASH' AS same FROM audit_log WHERE seq = $LAST \\gset
\\if :same
\\else
  \\echo 'The last record changed since the export; nothing was removed.'
  ROLLBACK;
  \\quit 3
\\endif
ALTER TABLE audit_log DISABLE TRIGGER audit_log_append_only;
WITH removed AS (DELETE FROM audit_log WHERE seq BETWEEN $FIRST AND $LAST RETURNING 1)
SELECT count(*) = $COUNT AS complete FROM removed \\gset
ALTER TABLE audit_log ENABLE TRIGGER audit_log_append_only;
\\if :complete
\\else
  \\echo 'The number of removed records does not match the archive; nothing was removed.'
  ROLLBACK;
  \\quit 3
\\endif
INSERT INTO audit_chain_anchor (seq, hash, first_seq, records, oldest_at, newest_at, archive_name, archive_sha256, archived_at)
VALUES ($LAST, decode('$LAST_HASH', 'hex'), $FIRST, $COUNT, TIMESTAMPTZ '$OLDEST', TIMESTAMPTZ '$NEWEST', '$NAME', '$ARCHIVE_SHA', now());
COMMIT;
SQL
unset PGPASSWORD
log "Archived $COUNT audit records to $OUT and removed them from the database"
log "Keep $OUT in long-term storage; then run Administration > Audit > Verify hash chain"
echo "$OUT"
