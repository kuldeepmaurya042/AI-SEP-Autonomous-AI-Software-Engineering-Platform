#!/usr/bin/env bash
# M18 install and restore drill (NFR-PRT-01, NFR-REC-01, NFR-REC-02). Uses three clean Ubuntu 26.04 LTS
# hosts, each a privileged container with systemd as PID 1 on a private network:
#   app1 (172.30.0.10)  application server + PostgreSQL 18, installed from the delivery package
#   exec1 (172.30.0.20) execution host, prepared with deployment/execution-host/setup.sh
#   app2 (172.30.0.11)  clean replacement host, recovered from app1's backup
# Every step on a host is the command from the Installation Guide or the Backup and Recovery Manual,
# run with "docker exec" as the operator would type it. Output: $OUT/transcript.log with timings.
# DRILL_MODE=system stops after the installation and runs the Phase 6 system journeys per role with
# axe on every main screen (e2e/system/journeys.cjs; needs AISEP_AXE=<axe.min.js>) instead of the
# backup and restore.
# Usage: run-drill.sh <AI-SEP-x.tar.gz> <out-dir>   (needs Docker, Node.js with Playwright, the image
#        aisep-drill/clean-host:26.04 and the sandbox image aisep/base:noble on this machine)
set -euo pipefail
PKG="$(readlink -f "$1")"
OUT="$(readlink -f "$2")"
HERE="$(cd "$(dirname "$0")" && pwd)"
IMAGE="${DRILL_IMAGE:-aisep-drill/clean-host:26.04}"
NET=aisep-drill
BULK_MB="${DRILL_BULK_MB:-400}"
mkdir -p "$OUT"
LOG="$OUT/transcript.log"
: > "$LOG"
T0=$(date +%s)
declare -A TIMES

say() { printf '\n[%s +%4ss] %s\n' "$(date -u +%H:%M:%S)" "$(( $(date +%s) - T0 ))" "$*" | tee -a "$LOG"; }
# Runs a command on a drill host, echoing it like a terminal session.
on() {
  local host="$1"; shift
  printf '%s# %s\n' "$host" "$*" | tee -a "$LOG"
  docker exec "$host" bash -lc "$*" 2>&1 | tee -a "$LOG"
  return "${PIPESTATUS[0]}"
}
timed() {
  local label="$1"; shift
  local s
  s=$(date +%s)
  "$@"
  TIMES[$label]=$(( $(date +%s) - s ))
  say "TIME $label: ${TIMES[$label]}s"
}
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
  say "Host $name ($ip): $(docker exec "$name" bash -c '. /etc/os-release; echo $PRETTY_NAME') with systemd $(docker exec "$name" systemctl is-system-running 2>/dev/null || true)"
}
cleanup() { docker rm -f app1 app2 exec1 >/dev/null 2>&1 || true; }
[ "${DRILL_KEEP:-false}" = true ] || trap cleanup EXIT

docker network inspect "$NET" >/dev/null 2>&1 || docker network create --subnet 172.30.0.0/24 "$NET" >/dev/null
PKGNAME="$(basename "$PKG")"
say "Package $PKGNAME, $(du -h "$PKG" | cut -f1), sha256 $(cut -d' ' -f1 "$PKG.sha256")"

# ---------------------------------------------------------------- hosts
host app1 172.30.0.10
host exec1 172.30.0.20
MODE="${DRILL_MODE:-drill}"
[ "$MODE" = drill ] && host app2 172.30.0.11
HOSTS="app1 exec1"; [ "$MODE" = drill ] && HOSTS="app1 exec1 app2"
for h in $HOSTS; do
  on "$h" 'command -v java psql pg_dump docker || echo "clean: no java, postgresql or docker installed"'
done

# ---------------------------------------------------------------- execution host (Installation Guide 5)
say "Execution host: setup.sh with the base sandbox image archive"
docker save aisep/base:noble -o "$OUT/base-image.tar"
docker cp "$PKG" exec1:/root/ && docker cp "$OUT/base-image.tar" exec1:/root/ && rm -f "$OUT/base-image.tar"
on exec1 "cd /root && tar -xzf $PKGNAME && apt-get update -q >/dev/null && apt-get install -y -q nftables >/dev/null && echo nftables installed"
timed exec-setup on exec1 'cd /root/AI-SEP && ./deployment/execution-host/setup.sh --app-server 172.30.0.10 --name exec1 --ip 172.30.0.20 --out /root/bundle --load-images /root/base-image.tar'
on exec1 'nft list table inet aisep_exec; ss -ltn | grep 2376; ls -l /root/bundle'
docker cp exec1:/root/bundle/aisep-exec-client.tar.gz "$OUT/aisep-exec-client.tar.gz"

# ---------------------------------------------------------------- application server (Installation Guide 3, 4, 6, 7)
say "Application server app1: packages, install.sh, database, configuration, start"
docker cp "$PKG" app1:/root/ && docker cp "$PKG.sha256" app1:/root/
timed app1-packages on app1 'apt-get update -q >/dev/null && DEBIAN_FRONTEND=noninteractive apt-get install -y -q openjdk-25-jre-headless postgresql-18 postgresql-client-18 rsync curl openssl >/dev/null && java -version 2>&1 | head -1 && psql --version'
timed app1-install on app1 "cd /root && sha256sum -c $PKGNAME.sha256 && tar -xzf $PKGNAME && cd AI-SEP && ./deployment/install.sh"
on app1 'systemctl is-active postgresql; /opt/ai-sep/deployment/postgres/create-roles.sh'
on app1 "ls -l /etc/ai-sep /opt/ai-sep; stat -c '%U:%G %a %n' /etc/ai-sep/secrets.env /var/lib/ai-sep/storage"
# TLS certificate for the web endpoint (here self-signed; normally from your CA), and the exec-host client bundle.
on app1 "openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 365 -subj /CN=app1 -addext subjectAltName=DNS:app1,IP:172.30.0.10 -keyout /etc/ai-sep/tls/server.key -out /etc/ai-sep/tls/server.crt 2>/dev/null && chown root:aisep /etc/ai-sep/tls/* && chmod 0640 /etc/ai-sep/tls/*"
docker cp "$OUT/aisep-exec-client.tar.gz" app1:/root/
on app1 'tar -C /etc/ai-sep/exec-tls -xzf /root/aisep-exec-client.tar.gz && chown root:aisep /etc/ai-sep/exec-tls/*.pem && chmod 0640 /etc/ai-sep/exec-tls/*.pem && rm /root/aisep-exec-client.tar.gz'
on app1 "sed -i -e 's#https://ai-sep.example.com:8443#https://app1:8443#' -e 's#tcp://exec-host.example.com:2376#tcp://exec1:2376#' -e 's#ai-sep@example.com#ai-sep@drill.example#g' /etc/ai-sep/application.yml && grep -nE 'public-base-url|docker-host|url: jdbc' /etc/ai-sep/application.yml"
if [ "$MODE" = perf ]; then
  # Performance runs: the AI provider is a WireMock simulator on app1 (loopback base URL; admin API on
  # 172.30.0.10:8099 for the driver), and all virtual users sign in from this one machine, so the
  # per-address sign-in limit is raised for the run (in production users come from many addresses).
  docker cp "${WIREMOCK_JAR:?set WIREMOCK_JAR}" app1:/opt/wiremock.jar
  on app1 "systemd-run --unit=sim --property=User=nobody java -Xmx512m -jar /opt/wiremock.jar --port 8099 --bind-address 0.0.0.0 --no-request-journal --async-response-enabled true --container-threads 64 >/dev/null && sleep 5 && curl -s -o /dev/null -w 'simulator %{http_code}\\n' http://127.0.0.1:8099/__admin/mappings"
  on app1 "sed -i -e 's#base-url: https://api.anthropic.com#base-url: http://127.0.0.1:8099#' -e 's#login-limit-per-ip: 20#login-limit-per-ip: 2000#' -e 's#login-limit-per-account: 10#login-limit-per-account: 100#' /etc/ai-sep/application.yml && sed -i 's#^AISEP_ANTHROPIC_API_KEY=.*#AISEP_ANTHROPIC_API_KEY=simulator-key-not-secret#' /etc/ai-sep/secrets.env && grep -nE 'base-url: http|login-limit' /etc/ai-sep/application.yml"
fi
timed app1-start on app1 '/opt/ai-sep/deployment/start.sh'
on app1 'systemctl status ai-sep --no-pager | head -5; systemd-analyze security ai-sep 2>/dev/null | tail -1 || true'
TOKEN="$(docker exec app1 cat /var/lib/ai-sep/storage/bootstrap/token)"

if [ "$MODE" = perf ]; then
  say "Performance and capacity (Phase 6 S4)"
  P="$HERE/../perf"; K6="${K6_BIN:?set K6_BIN}"
  export NODE_TLS_REJECT_UNAUTHORIZED=0 AISEP_URL=https://172.30.0.10:8443 SIM=http://172.30.0.10:8099 STATE="$OUT/state.json"
  timed perf-setup bash -c "AISEP_BOOTSTRAP_TOKEN='$TOKEN' node '$P/perf.cjs' setup 2>&1 | tee -a '$LOG'; exit \${PIPESTATUS[0]}"
  timed perf-api bash -c "'$K6' run --quiet -e AISEP_URL=\$AISEP_URL -e STATE=\$STATE -e DURATION=${PERF_API_DURATION:-5m} --summary-export '$OUT/k6-api.json' '$P/api-load.js' 2>&1 | tee -a '$LOG'; exit \${PIPESTATUS[0]}"
  timed perf-measure bash -c "node '$P/perf.cjs' measure 2>&1 | tee -a '$LOG'; exit \${PIPESTATUS[0]}"
  if [ "${CAP_DURATION:-0}" -gt 0 ]; then
    say "Capacity: ${CAP_DURATION}s with 100 users on 50 projects, 10 agent sessions and 4 builds"
    on app1 "runuser -u postgres -- psql -d aisep -Atc \"select count(*) from jobs where status='FAILED'\"" 
    ( DURATION="$CAP_DURATION" node "$P/perf.cjs" drive 2>&1 | tee -a "$LOG" ) &
    DRIVER=$!
    timed cap-api bash -c "'$K6' run --quiet -e AISEP_URL=\$AISEP_URL -e STATE=\$STATE -e DURATION=${CAP_DURATION}s --summary-export '$OUT/k6-cap.json' '$P/api-load.js' 2>&1 | tee -a '$LOG'; exit \${PIPESTATUS[0]}" || true
    wait "$DRIVER" || true
    on app1 "runuser -u postgres -- psql -d aisep -Atc \"select type, error_code, count(*) from jobs where status='FAILED' group by 1,2 order by 3 desc\""
    on app1 "journalctl -u ai-sep --no-pager | grep -c '\"level\":\"ERROR\"' || true"
  fi
  say "PERF RUN FINISHED"
  exit 0
fi
if [ "$MODE" = system ]; then
  say "System journeys per role over HTTPS, axe on every main screen (Phase 6 S3)"
  mkdir -p "$OUT/screens"
  timed journeys bash -c "AISEP_URL=https://172.30.0.10:8443 AISEP_BOOTSTRAP_TOKEN='$TOKEN' AISEP_AXE='$AISEP_AXE' AISEP_SHOTS='$OUT/screens' node '$HERE/../system/journeys.cjs' 2>&1 | tee -a '$LOG'; exit \${PIPESTATUS[0]}"
  say "SUMMARY"
  for k in exec-setup app1-packages app1-install app1-start journeys; do printf '  %-16s %6ss\n' "$k" "${TIMES[$k]:-}" | tee -a "$LOG"; done
  say "SYSTEM JOURNEYS PASSED"
  exit 0
fi

# ---------------------------------------------------------------- seed data through the UI and API
say "Seeding data over HTTPS: administrator with MFA, image, two projects with ${BULK_MB} MB of uploaded files"
timed seed bash -c "AISEP_URL=https://172.30.0.10:8443 DRILL_STATE='$OUT/state.json' AISEP_BOOTSTRAP_TOKEN='$TOKEN' DRILL_BULK_MB=$BULK_MB node '$HERE/drill-client.cjs' seed 2>&1 | tee -a '$LOG'; exit \${PIPESTATUS[0]}"
on app1 "du -sh /var/lib/ai-sep/storage; runuser -u postgres -- psql -d aisep -Atc 'select count(*) from audit_log'"

# ---------------------------------------------------------------- backup (Backup and Recovery Manual 2)
say "Backup on app1 while AI-SEP runs: the daily timer's unit, started now instead of waiting for 02:15"
on app1 'systemctl is-enabled ai-sep-backup.timer && systemctl list-timers ai-sep-backup.timer --no-pager | head -2'
timed backup on app1 'systemctl start ai-sep-backup.service && journalctl -u ai-sep-backup.service --no-pager -o cat | grep -E "Dumping|Copying|Backup complete"'
BACKUP="$(docker exec app1 bash -c 'ls -d /var/backups/ai-sep/ai-sep-* | tail -1')"
on app1 "cat $BACKUP/MANIFEST; du -sh $BACKUP; stat -c '%a %n' $BACKUP $BACKUP/config/secrets.env"
say "Disaster: app1 is lost. The backup is copied to the replacement host app2."
rm -rf "$OUT/backup-copy" && docker cp "app1:$BACKUP" "$OUT/backup-copy"
docker stop app1 >/dev/null
docker exec app2 mkdir -p /var/backups/ai-sep-incoming
docker cp "$OUT/backup-copy" "app2:/var/backups/ai-sep-incoming/$(basename "$BACKUP")"
rm -rf "$OUT/backup-copy"
RB="/var/backups/ai-sep-incoming/$(basename "$BACKUP")"

# ---------------------------------------------------------------- restore on a clean host (Backup and Recovery Manual 4.2)
say "Restore on clean host app2"
RS=$(date +%s)
docker cp "$PKG" app2:/root/ && docker cp "$PKG.sha256" app2:/root/
timed app2-packages on app2 'apt-get update -q >/dev/null && DEBIAN_FRONTEND=noninteractive apt-get install -y -q openjdk-25-jre-headless postgresql-18 postgresql-client-18 rsync curl openssl >/dev/null && echo packages installed'
timed app2-install on app2 "cd /root && sha256sum -c $PKGNAME.sha256 && tar -xzf $PKGNAME && cd AI-SEP && ./deployment/install.sh >/dev/null && echo installed"
on app2 "install -m 0640 -o root -g aisep $RB/config/secrets.env /etc/ai-sep/secrets.env && /opt/ai-sep/deployment/postgres/create-roles.sh"
say "Execution host: admit the replacement application server (setup.sh --app-server <new IP>)"
on exec1 'cd /root/AI-SEP && ./deployment/execution-host/setup.sh --app-server 172.30.0.11 --name exec1 --ip 172.30.0.20 --out /root/bundle >/dev/null && nft list table inet aisep_exec | grep saddr'
timed app2-restore on app2 "/opt/ai-sep/deployment/restore.sh $RB --with-config --yes"
TIMES[restore-total]=$(( $(date +%s) - RS ))
say "TIME restore-total (packages to ready): ${TIMES[restore-total]}s"

# ---------------------------------------------------------------- verify
say "Verifying the restored system over HTTPS"
timed verify bash -c "AISEP_URL=https://172.30.0.11:8443 DRILL_STATE='$OUT/state.json' node '$HERE/drill-client.cjs' verify 2>&1 | tee -a '$LOG'; exit \${PIPESTATUS[0]}"

say "Negative checks"
on app2 "/opt/ai-sep/deployment/install.sh 2>&1 | tail -1 || true"
on app2 "cp -r $RB /root/damaged && echo x >> /root/damaged/db.dump && /opt/ai-sep/deployment/restore.sh /root/damaged --yes 2>&1 | tail -2 || true; systemctl is-active ai-sep"
on exec1 "timeout 5 bash -c '</dev/tcp/172.30.0.20/2376' && echo port-open-from-exec1-loopback-path || true"
docker start app1 >/dev/null 2>&1 || true
sleep 3
on app1 "timeout 5 curl -s --cacert /etc/ai-sep/exec-tls/ca.pem --cert /etc/ai-sep/exec-tls/cert.pem --key /etc/ai-sep/exec-tls/key.pem https://exec1:2376/version >/dev/null && echo 'app1 still admitted (UNEXPECTED)' || echo 'app1 refused by the execution-host firewall after the move'"

say "SUMMARY"
for k in exec-setup app1-packages app1-install app1-start seed backup app2-packages app2-install app2-restore restore-total verify; do
  printf '  %-16s %6ss\n' "$k" "${TIMES[$k]:-}" | tee -a "$LOG"
done
say "DRILL PASSED"
