#!/usr/bin/env bash
# Prepares a Linux host as the AI-SEP execution host (SDD 9.2, 17.1; SRS 2.3; FR-EXE-001): a container
# engine whose API listens only on TLS port 2376 with client certificates (mutual TLS), a firewall that
# admits that port only from the AI-SEP application server, and the client certificate bundle for the
# application server. Engines: Docker Engine (default), or Podman, whose Docker-compatible API socket has
# no TLS of its own and is published through stunnel with client-certificate verification. Podman runs
# rootless by default, as the system user aisep-exec (needs cgroup v2 with delegation for limits), or
# rootful with --podman-mode rootful.
# Run as root on the execution host (Ubuntu 24.04/26.04 LTS or Debian 12/13 with systemd and cgroup v2):
#   sudo ./setup.sh --app-server <IP or CIDR> [--name <DNS name>] [--ip <address>] [--out <dir>]
#                   [--no-firewall] [--load-images <docker-save.tar>]
#                   [--engine docker|podman] [--podman-mode rootless|rootful]
# Output: <dir>/aisep-exec-client.tar.gz holding ca.pem, cert.pem, key.pem; unpack it on the application
# server into /etc/ai-sep/exec-tls/ and set aisep.execution.docker-host to tcp://<name>:2376.
# Re-running keeps the existing CA and certificates (delete /etc/docker/aisep-tls to issue new ones).
# Sandbox images: build them on this host from the source repository (deployment/images/build-base.sh,
# then build-images.sh), or load an archive made with "docker save" (--load-images); then register
# them in AI-SEP under Administration > Execution.
set -euo pipefail

APP_SERVER=""
NAME="$(hostname -f 2>/dev/null || hostname)"
IP=""
OUT="$PWD"
FIREWALL=true
IMAGES=""
PORT=2376
TLS=/etc/docker/aisep-tls
ENGINE=docker
PODMAN_MODE=rootless
PODMAN_USER=aisep-exec
while [ $# -gt 0 ]; do
  case "$1" in
    --app-server) APP_SERVER="$2"; shift 2 ;;
    --name) NAME="$2"; shift 2 ;;
    --ip) IP="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    --no-firewall) FIREWALL=false; shift ;;
    --load-images) IMAGES="$2"; shift 2 ;;
    --engine) ENGINE="$2"; shift 2 ;;
    --podman-mode) PODMAN_MODE="$2"; shift 2 ;;
    -h|--help) sed -n '2,15p' "$0"; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done
log() { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
[ "$(id -u)" -eq 0 ] || die "run as root"
[ -n "$APP_SERVER" ] || die "--app-server <IP or CIDR of the AI-SEP application server> is required"
[[ "$APP_SERVER" =~ ^[0-9a-fA-F:.]+(/[0-9]+)?$ ]] || die "--app-server must be an IP address or CIDR"
command -v systemctl >/dev/null || die "systemd is required"
case "$ENGINE" in docker|podman) ;; *) die "--engine must be docker or podman" ;; esac
case "$PODMAN_MODE" in rootless|rootful) ;; *) die "--podman-mode must be rootless or rootful" ;; esac
[ "$ENGINE" = podman ] && TLS=/etc/aisep-exec/tls
[ "$(stat -fc %T /sys/fs/cgroup)" = cgroup2fs ] || log "WARNING: cgroup v2 is not mounted at /sys/fs/cgroup; sandbox limits need cgroup v2"
[ -z "$IP" ] && IP="$(ip -4 route get 1.1.1.1 2>/dev/null | awk '{for (i = 1; i < NF; i++) if ($i == "src") {print $(i + 1); exit}}')"

# 1. The engine and OpenSSL from the distribution.
if [ "$ENGINE" = podman ]; then
  if ! command -v podman >/dev/null || ! command -v stunnel4 >/dev/null; then
    log "Installing Podman and stunnel"
    export DEBIAN_FRONTEND=noninteractive
    apt-get update -q
    apt-get install -y -q --no-install-recommends podman stunnel4 uidmap passt dbus-user-session openssl ca-certificates iproute2 nftables
  fi
elif ! command -v dockerd >/dev/null; then
  log "Installing Docker Engine (docker.io)"
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -q
  apt-get install -y -q --no-install-recommends docker.io openssl ca-certificates iproute2 nftables
fi
command -v openssl >/dev/null || die "openssl is required"

# 2. Certificate authority, server certificate (this host) and client certificate (AI-SEP).
install -d -m 0700 "$TLS"
if [ ! -f "$TLS/ca.pem" ]; then
  log "Creating the execution-host certificate authority and certificates"
  (
    cd "$TLS"
    umask 077
    openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out ca-key.pem
    openssl req -x509 -new -key ca-key.pem -sha256 -days 3650 -subj "/CN=AI-SEP execution host CA" -out ca.pem \
      -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign"
    SAN="DNS:$NAME,DNS:localhost,IP:127.0.0.1"
    [ -n "$IP" ] && SAN="$SAN,IP:$IP"
    openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out server-key.pem
    openssl req -new -key server-key.pem -subj "/CN=$NAME" -out server.csr
    printf 'basicConstraints=CA:FALSE\nkeyUsage=critical,digitalSignature,keyAgreement\nextendedKeyUsage=serverAuth\nsubjectAltName=%s\n' "$SAN" > server.ext
    openssl x509 -req -in server.csr -CA ca.pem -CAkey ca-key.pem -CAcreateserial -days 825 -sha256 -extfile server.ext -out server-cert.pem
    openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out client-key.pem
    openssl req -new -key client-key.pem -subj "/CN=ai-sep-application" -out client.csr
    printf 'basicConstraints=CA:FALSE\nkeyUsage=critical,digitalSignature,keyAgreement\nextendedKeyUsage=clientAuth\n' > client.ext
    openssl x509 -req -in client.csr -CA ca.pem -CAkey ca-key.pem -CAcreateserial -days 825 -sha256 -extfile client.ext -out client-cert.pem
    rm -f server.csr client.csr server.ext client.ext
  )
  log "Server certificate for: $NAME${IP:+ / $IP}"
fi

# 3. The engine API: Docker daemon with TLS, or the Podman socket behind stunnel with TLS.
if [ "$ENGINE" = podman ]; then
  if [ "$PODMAN_MODE" = rootless ]; then
    if ! id "$PODMAN_USER" >/dev/null 2>&1; then
      log "Creating the system user $PODMAN_USER for rootless Podman"
      useradd --system --create-home --home-dir /var/lib/aisep-exec --shell /usr/sbin/nologin "$PODMAN_USER"
    fi
    PUID="$(id -u "$PODMAN_USER")"
    grep -q "^$PODMAN_USER:" /etc/subuid || echo "$PODMAN_USER:200000:65536" >> /etc/subuid
    grep -q "^$PODMAN_USER:" /etc/subgid || echo "$PODMAN_USER:200000:65536" >> /etc/subgid
    loginctl enable-linger "$PODMAN_USER"
    for _ in $(seq 1 30); do [ -d "/run/user/$PUID" ] && break; sleep 1; done
    # Resource limits for rootless containers need the cpu, memory and pids controllers delegated.
    install -d -m 0755 /etc/systemd/system/user@.service.d
    printf '[Service]\nDelegate=cpu cpuset io memory pids\n' > /etc/systemd/system/user@.service.d/aisep-delegate.conf
    systemctl daemon-reload
    systemctl restart "user@$PUID.service"
    runuser -u "$PODMAN_USER" -- env XDG_RUNTIME_DIR="/run/user/$PUID" systemctl --user enable --now podman.socket
    SOCKET="/run/user/$PUID/podman/podman.sock"
    TUNNEL_USER="$PODMAN_USER"
    pman() { (cd / && runuser -u "$PODMAN_USER" -- env XDG_RUNTIME_DIR="/run/user/$PUID" podman "$@"); }
  else
    systemctl enable --now podman.socket
    SOCKET=/run/podman/podman.sock
    TUNNEL_USER=root
    pman() { podman "$@"; }
  fi
  for _ in $(seq 1 30); do [ -S "$SOCKET" ] && break; sleep 1; done
  [ -S "$SOCKET" ] || die "the Podman API socket $SOCKET did not appear"
  # stunnel runs as the engine's user; it reads the server certificate and key, nothing else.
  chgrp "$TUNNEL_USER" "$TLS" && chmod 0750 "$TLS"
  chown "$TUNNEL_USER" "$TLS/server-key.pem" && chmod 0400 "$TLS/server-key.pem"
  chmod 0644 "$TLS/server-cert.pem" "$TLS/ca.pem"
  install -d -m 0755 /etc/stunnel
  cat > /etc/stunnel/aisep-podman.conf <<CONF
; Podman API over mutual TLS for the AI-SEP application server (SDD 9.2). Written by setup.sh.
foreground = yes
[podman-api]
accept = 0.0.0.0:$PORT
connect = $SOCKET
cert = $TLS/server-cert.pem
key = $TLS/server-key.pem
CAfile = $TLS/ca.pem
verifyChain = yes
requireCert = yes
sslVersionMin = TLSv1.2
CONF
  cat > /etc/systemd/system/aisep-podman-tls.service <<UNIT
[Unit]
Description=AI-SEP execution host: Podman API over mutual TLS (stunnel)
After=network-online.target
Wants=network-online.target

[Service]
User=$TUNNEL_USER
ExecStart=/usr/bin/stunnel4 /etc/stunnel/aisep-podman.conf
Restart=on-failure
NoNewPrivileges=yes

[Install]
WantedBy=multi-user.target
UNIT
  systemctl daemon-reload
  systemctl enable aisep-podman-tls.service >/dev/null
  systemctl restart aisep-podman-tls.service
  for _ in $(seq 1 30); do ss -ltn | grep -q ":$PORT " && break; sleep 1; done
  ss -ltn | grep -q ":$PORT " || die "stunnel did not start (journalctl -u aisep-podman-tls)"
else
install -d -m 0755 /etc/docker
if [ -f /etc/docker/daemon.json ] && ! grep -q aisep-tls /etc/docker/daemon.json; then
  cp -p /etc/docker/daemon.json "/etc/docker/daemon.json.before-aisep.$(date +%s)"
fi
cat > /etc/docker/daemon.json <<JSON
{
  "hosts": ["unix:///var/run/docker.sock", "tcp://0.0.0.0:$PORT"],
  "tls": true,
  "tlsverify": true,
  "tlscacert": "$TLS/ca.pem",
  "tlscert": "$TLS/server-cert.pem",
  "tlskey": "$TLS/server-key.pem",
  "no-new-privileges": true,
  "live-restore": true,
  "userland-proxy": false,
  "log-driver": "json-file",
  "log-opts": { "max-size": "10m", "max-file": "3" }
}
JSON
# The packaged unit passes -H fd://, which conflicts with "hosts" in daemon.json.
install -d -m 0755 /etc/systemd/system/docker.service.d
cat > /etc/systemd/system/docker.service.d/aisep.conf <<'UNIT'
[Service]
ExecStart=
ExecStart=/usr/bin/dockerd --containerd=/run/containerd/containerd.sock
UNIT
systemctl daemon-reload
systemctl enable docker >/dev/null 2>&1 || true
systemctl restart docker
for _ in $(seq 1 30); do docker info >/dev/null 2>&1 && break; sleep 1; done
docker info >/dev/null 2>&1 || die "Docker did not start (journalctl -u docker)"
fi

# 4. Firewall: the API port only from the application server (nftables, loaded at boot).
if $FIREWALL; then
  command -v nft >/dev/null || die "nft (nftables) is required for the firewall; or pass --no-firewall and filter port $PORT yourself"
  FAMILY=ip
  [[ "$APP_SERVER" == *:* ]] && FAMILY=ip6
  cat > /etc/nftables-aisep-exec.nft <<NFT
table inet aisep_exec
delete table inet aisep_exec
table inet aisep_exec {
  chain input {
    type filter hook input priority -10; policy accept;
    tcp dport $PORT iif "lo" accept
    tcp dport $PORT $FAMILY saddr $APP_SERVER accept
    tcp dport $PORT drop
  }
}
NFT
  cat > /etc/systemd/system/aisep-exec-firewall.service <<'UNIT'
[Unit]
Description=AI-SEP execution host firewall (Docker API only from the application server)
Before=docker.service
Wants=network-pre.target
After=network-pre.target

[Service]
Type=oneshot
RemainAfterExit=yes
ExecStart=/usr/sbin/nft -f /etc/nftables-aisep-exec.nft
ExecStop=/usr/sbin/nft delete table inet aisep_exec

[Install]
WantedBy=multi-user.target
UNIT
  systemctl daemon-reload
  systemctl enable --now aisep-exec-firewall.service >/dev/null
  systemctl restart aisep-exec-firewall.service
  log "Firewall: port $PORT accepted only from $APP_SERVER"
fi

# 5. Optional sandbox images from a "docker save" archive.
if [ -n "$IMAGES" ]; then
  [ -f "$IMAGES" ] || die "image archive $IMAGES not found"
  log "Loading sandbox images from $IMAGES"
  # Read by root and streamed in, so the archive need not be readable by the engine's user.
  if [ "$ENGINE" = podman ]; then pman load < "$IMAGES"; else docker load -i "$IMAGES"; fi
fi

# 6. Client bundle for the application server.
install -d -m 0700 "$OUT"
BUNDLE="$OUT/aisep-exec-client.tar.gz"
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
cp "$TLS/ca.pem" "$STAGE/ca.pem"
cp "$TLS/client-cert.pem" "$STAGE/cert.pem"
cp "$TLS/client-key.pem" "$STAGE/key.pem"
tar -C "$STAGE" -czf "$BUNDLE" ca.pem cert.pem key.pem
chmod 0600 "$BUNDLE"
if [ "$ENGINE" = podman ]; then
  pman version --format 'Podman {{.Server.Version}} ('"$PODMAN_MODE"'), API on port '"$PORT"' through stunnel'
else
  docker version --format 'Docker Engine {{.Server.Version}} (API {{.Server.APIVersion}})'
fi
log "Execution host ready on tcp://$NAME:$PORT"
cat <<NEXT
Client bundle: $BUNDLE (contains a private key: transfer it securely, then delete it here)
On the application server:
  sudo tar -C /etc/ai-sep/exec-tls -xzf aisep-exec-client.tar.gz
  sudo chown root:aisep /etc/ai-sep/exec-tls/*.pem && sudo chmod 0640 /etc/ai-sep/exec-tls/*.pem
  set aisep.execution.docker-host: tcp://$NAME:$PORT in /etc/ai-sep/application.yml and restart AI-SEP.
NEXT
