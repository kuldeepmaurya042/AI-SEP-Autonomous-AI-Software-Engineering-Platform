#!/usr/bin/env bash
# Phase 6 S6 operations drill on clean Ubuntu 26.04 hosts (containers with systemd), following the
# Installation Guide and the Backup and Recovery Manual:
#   1. PostgreSQL 18 on a separate server (db1) with TLS (verify-full) and WAL archiving.
#   2. AI-SEP installed from the OLD package on app1, data seeded over HTTPS, a base backup taken on db1.
#   3. Upgrade to the NEW package with install.sh --upgrade (pre-upgrade backup of the remote database),
#      the seeded data verified, the new migrations applied.
#   4. Point-in-time recovery (RPO 15 min): a marker user before T and one after T; the base backup and
#      the WAL archive restored on a clean db2 to T; the first marker is there, the second is not.
#   5. audit-archive.sh on the live system: records exported with checksums and removed, the hash chain
#      of the remaining records still verifies.
# Usage: ops-drill.sh <old AI-SEP.tar.gz> <new AI-SEP.tar.gz> <out-dir>
#   Sandboxes are not part of this drill; the application server is pointed at the build host's engine
#   (EXEC_HOST, EXEC_TLS_DIR) so that it starts healthy.
set -euo pipefail
OLD="$1"; NEW="$2"; OUT="$3"
HERE="$(cd "$(dirname "$0")" && pwd)"
IMAGE="${DRILL_IMAGE:-aisep-drill/clean-host:26.04}"
NET=aisep-drill
EXEC_HOST="${EXEC_HOST:-tcp://172.30.0.1:2377}"
EXEC_TLS_DIR="${EXEC_TLS_DIR:-$HOME/dockertls}"
mkdir -p "$OUT"; LOG="$OUT/ops-drill.log"; : > "$LOG"
say() { printf '\n=== %s\n' "$*" | tee -a "$LOG"; }
on() { local h="$1"; shift; echo "[$h] \$ $*" >> "$LOG"; docker exec "$h" bash -lc "$*" 2>&1 | tee -a "$LOG"; return "${PIPESTATUS[0]}"; }
host() {
  local name="$1" ip="$2"
  docker rm -f "$name" >/dev/null 2>&1 || true
  docker run -d --name "$name" --hostname "$name" --network "$NET" --ip "$ip" --privileged --cgroupns=private \
    --tmpfs /run --tmpfs /run/lock "$IMAGE" >/dev/null
  for _ in $(seq 1 30); do
    state="$(docker exec "$name" systemctl is-system-running 2>/dev/null || true)"
    [ "$state" = running ] || [ "$state" = degraded ] && break
    sleep 1
  done
  for h in app1:172.30.0.10 db1:172.30.0.30 db2:172.30.0.31; do docker exec "$name" bash -c "echo '${h#*:} ${h%%:*}' >> /etc/hosts"; done
}
cleanup() { docker rm -f app1 db1 db2 >/dev/null 2>&1 || true; }
[ "${DRILL_KEEP:-false}" = true ] || trap cleanup EXIT
docker network inspect "$NET" >/dev/null 2>&1 || docker network create --subnet 172.30.0.0/24 "$NET" >/dev/null
export NODE_TLS_REJECT_UNAUTHORIZED=0

say "Hosts: db1 and db2 (PostgreSQL servers), app1 (application server)"
host db1 172.30.0.30; host db2 172.30.0.31; host app1 172.30.0.10

# ------------------------------------------------------------------ 1. database server
say "db1: PostgreSQL 18 with TLS for the application server and WAL archiving (Backup and Recovery Manual 3)"
for db in db1 db2; do
  on "$db" 'apt-get update -q >/dev/null && DEBIAN_FRONTEND=noninteractive apt-get install -y -q postgresql-18 openssl >/dev/null && psql --version'
done
on db1 "openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 365 -subj /CN=db1 -addext subjectAltName=DNS:db1,IP:172.30.0.30 \
  -keyout /etc/postgresql/18/main/db1.key -out /etc/postgresql/18/main/db1.crt 2>/dev/null && chown postgres:postgres /etc/postgresql/18/main/db1.* && chmod 0600 /etc/postgresql/18/main/db1.key
install -d -o postgres -g postgres -m 0700 /var/lib/postgresql/wal-archive
cat > /etc/postgresql/18/main/conf.d/aisep.conf <<'CONF'
listen_addresses = '*'
ssl = on
ssl_cert_file = '/etc/postgresql/18/main/db1.crt'
ssl_key_file = '/etc/postgresql/18/main/db1.key'
wal_level = replica
archive_mode = on
archive_command = 'test ! -f /var/lib/postgresql/wal-archive/%f && cp %p /var/lib/postgresql/wal-archive/%f'
archive_timeout = 60
CONF
echo 'hostssl aisep aisep_owner,aisep_app 172.30.0.10/32 scram-sha-256' >> /etc/postgresql/18/main/pg_hba.conf
systemctl restart postgresql && runuser -u postgres -- psql -Atc 'show ssl; show archive_mode; show wal_level'"

# ------------------------------------------------------------------ 2. install the old package
OLDNAME="$(basename "$OLD")"; NEWNAME="$(basename "$NEW")"
say "app1: install $OLDNAME with the database on db1 (Installation Guide 3, 4: database on another host)"
docker cp "$OLD" app1:/root/ && docker cp "$OLD.sha256" app1:/root/
on app1 'apt-get update -q >/dev/null && DEBIAN_FRONTEND=noninteractive apt-get install -y -q openjdk-25-jre-headless postgresql-client-18 rsync curl openssl >/dev/null && java -version 2>&1 | head -1'
on app1 "cd /root && sha256sum -c $OLDNAME.sha256 && mkdir old && tar -C old -xzf $OLDNAME && cd old/AI-SEP && ./deployment/install.sh | tail -3"
# create-roles.sql runs on the database server with the two passwords from app1's secrets file.
docker cp app1:/root/old/AI-SEP/deployment/postgres/create-roles.sql "$OUT/create-roles.sql"
docker cp "$OUT/create-roles.sql" db1:/root/create-roles.sql && rm -f "$OUT/create-roles.sql" && docker exec db1 bash -c "install -m 0644 /root/create-roles.sql /var/lib/postgresql/create-roles.sql"
OWNER_PW="$(docker exec app1 bash -c '. /etc/ai-sep/secrets.env; printf %s "$AISEP_DB_OWNER_PASSWORD"')"
APP_PW="$(docker exec app1 bash -c '. /etc/ai-sep/secrets.env; printf %s "$AISEP_DB_PASSWORD"')"
docker exec -i db1 bash -c 'cd / && runuser -u postgres -- psql -X -q -v ON_ERROR_STOP=1 -f -' <<SQL
\set owner_password '$OWNER_PW'
\set app_password '$APP_PW'
\i /var/lib/postgresql/create-roles.sql
SQL
unset OWNER_PW APP_PW
docker cp db1:/etc/postgresql/18/main/db1.crt "$OUT/db-ca.crt" && docker cp "$OUT/db-ca.crt" app1:/etc/ai-sep/tls/db-ca.crt
on app1 "openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 365 -subj /CN=app1 -addext subjectAltName=DNS:app1,IP:172.30.0.10 -keyout /etc/ai-sep/tls/server.key -out /etc/ai-sep/tls/server.crt 2>/dev/null && chown root:aisep /etc/ai-sep/tls/* && chmod 0640 /etc/ai-sep/tls/*"
for f in ca.pem cert.pem key.pem; do docker cp "$EXEC_TLS_DIR/$f" "app1:/etc/ai-sep/exec-tls/$f"; done
on app1 "chown root:aisep /etc/ai-sep/exec-tls/*.pem && chmod 0640 /etc/ai-sep/exec-tls/*.pem
sed -i -e 's#https://ai-sep.example.com:8443#https://app1:8443#' -e 's#tcp://exec-host.example.com:2376#$EXEC_HOST#' -e 's#ai-sep@example.com#ai-sep@drill.example#g' \
  -e 's#jdbc:postgresql://localhost:5432/aisep?sslmode=prefer#jdbc:postgresql://db1:5432/aisep?sslmode=verify-full\&sslrootcert=/etc/ai-sep/tls/db-ca.crt#' /etc/ai-sep/application.yml
grep -nE 'url: jdbc|docker-host' /etc/ai-sep/application.yml && /opt/ai-sep/deployment/start.sh | tail -2"
on db1 "runuser -u postgres -- psql -Atc \"select usename, ssl, client_addr from pg_stat_ssl join pg_stat_activity using (pid) where datname='aisep' limit 3\""
TOKEN="$(docker exec app1 cat /var/lib/ai-sep/storage/bootstrap/token)"
say "Seed over HTTPS on the old version"
AISEP_URL=https://172.30.0.10:8443 DRILL_STATE="$OUT/state.json" AISEP_BOOTSTRAP_TOKEN="$TOKEN" DRILL_BULK_MB="${BULK_MB:-20}" \
  node "${OLD_CLIENT:-$HERE/drill-client.cjs}" seed 2>&1 | tee -a "$LOG"
OLDV="$(docker exec db1 runuser -u postgres -- psql -d aisep -Atc 'select max(version) from flyway_schema_history')"
say "Schema version on the old package: $OLDV"
say "db1: base backup for point-in-time recovery"
on db1 "runuser -u postgres -- pg_basebackup -D /var/lib/postgresql/base -Ft -z -X fetch -c fast && ls -l /var/lib/postgresql/base"

# ------------------------------------------------------------------ 3. upgrade
say "Upgrade app1 to $NEWNAME with install.sh --upgrade (Installation Guide 8)"
docker cp "$NEW" app1:/root/ && docker cp "$NEW.sha256" app1:/root/
on app1 "cd /root && sha256sum -c $NEWNAME.sha256 && mkdir new && tar -C new -xzf $NEWNAME && cd new/AI-SEP && ./deployment/install.sh --upgrade 2>&1 | tail -8"
on app1 "ls -d /var/backups/ai-sep/*pre-upgrade*; for i in \$(seq 1 120); do curl -sk -o /dev/null -w '%{http_code}' https://127.0.0.1:8443/actuator/health/readiness | grep -q 200 && break; sleep 1; done; curl -sk https://127.0.0.1:8443/api/v1/system/info"
NEWV="$(docker exec db1 runuser -u postgres -- psql -d aisep -Atc 'select max(version) from flyway_schema_history')"
FAILED="$(docker exec db1 runuser -u postgres -- psql -d aisep -Atc 'select count(*) from flyway_schema_history where not success')"
say "Schema version after the upgrade: $NEWV (was $OLDV); failed migrations: $FAILED"
[ "$NEWV" != "$OLDV" ] && [ "$FAILED" = 0 ] || { echo "UPGRADE FAILED"; exit 1; }
say "Verify the seeded data on the upgraded system"
AISEP_URL=https://172.30.0.10:8443 DRILL_STATE="$OUT/state.json" node "$HERE/drill-client.cjs" verify 2>&1 | tee -a "$LOG"

# ------------------------------------------------------------------ 4. point-in-time recovery
say "Point-in-time recovery: marker before T, T, marker after T"
mark() { on db1 "runuser -u postgres -- psql -d aisep -Atc \"create table if not exists pitr_marker (name text primary key, at timestamptz default now()); insert into pitr_marker(name) values ('$1') returning name\""; }
mark before
sleep 3
T="$(docker exec db1 runuser -u postgres -- psql -Atc "select now()")"
sleep 3
mark after
on db1 "runuser -u postgres -- psql -Atc 'select pg_switch_wal()'"
sleep 5
on db1 "ls /var/lib/postgresql/wal-archive | tail -3"
say "Recovery target T = $T; restore the base backup and the WAL archive on the clean server db2"
for f in base wal-archive; do docker cp "db1:/var/lib/postgresql/$f" "$OUT/$f"; docker cp "$OUT/$f" "db2:/var/lib/postgresql/$f"; rm -rf "$OUT/$f"; done
on db2 "systemctl stop postgresql && D=/var/lib/postgresql/18/main && rm -rf \$D/* && tar -C \$D -xzf /var/lib/postgresql/base/base.tar.gz && chown -R postgres:postgres \$D /var/lib/postgresql/wal-archive && chmod 0700 \$D
cat > /etc/postgresql/18/main/conf.d/recovery.conf <<CONF
restore_command = 'cp /var/lib/postgresql/wal-archive/%f %p'
recovery_target_time = '$T'
recovery_target_action = 'promote'
CONF
touch \$D/recovery.signal && chown postgres:postgres \$D/recovery.signal && systemctl start postgresql && sleep 5
for i in \$(seq 1 60); do [ \"\$(runuser -u postgres -- psql -Atc 'select pg_is_in_recovery()')\" = f ] && break; sleep 1; done
runuser -u postgres -- psql -d aisep -Atc \"select name from pitr_marker order by name\""
PITR="$(docker exec db2 runuser -u postgres -- psql -d aisep -Atc "select string_agg(name, ',' order by name) from pitr_marker")"
say "Markers after recovery to T: $PITR"
[ "$PITR" = "before" ] || { echo "PITR FAILED"; exit 1; }
COUNTS="$(docker exec db2 runuser -u postgres -- psql -d aisep -Atc "select (select count(*) from users)||' users, '||(select count(*) from projects)||' projects, '||(select count(*) from audit_log)||' audit records'")"
say "Recovered database on db2: $COUNTS"

# ------------------------------------------------------------------ 5. audit archive
say "audit-archive.sh on the live system (DATA-09)"
CUT="$(date -u -d '+1 day' +%F)"
on app1 "/opt/ai-sep/deployment/audit-archive.sh --before $CUT --yes 2>&1 | tail -6; ls /var/backups/ai-sep/ | tail -3"
on app1 "A=\$(ls -d /var/backups/ai-sep/audit-archives/audit-* | tail -1); cat \$A/MANIFEST; cd \$A && sha256sum -c SHA256SUMS"
if ! AISEP_URL=https://172.30.0.10:8443 DRILL_STATE="$OUT/state.json" DRILL_SHOTS="$OUT" node "$HERE/drill-client.cjs" chain 2>&1 | tee -a "$LOG"; then
  on app1 "journalctl -u ai-sep --no-pager -n 80" | tee -a "$LOG"
  exit 1
fi
on db1 "runuser -u postgres -- psql -d aisep -Atc \"select (select count(*) from audit_log)||' records remain; anchor at seq '||coalesce((select max(seq)::text from audit_chain_anchor),'none')\""
say "OPS DRILL PASSED"
