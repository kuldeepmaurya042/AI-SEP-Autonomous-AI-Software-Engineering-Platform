#!/usr/bin/env bash
# Installs or upgrades AI-SEP on this host (SDD 17.1; NFR-PRT-01). Run as root from the unpacked
# delivery package:
#   sudo ./deployment/install.sh            first installation
#   sudo ./deployment/install.sh --upgrade  replace the application; takes a backup first, keeps configuration
# Creates the aisep system user and /opt/ai-sep, /etc/ai-sep, /var/lib/ai-sep, /var/backups/ai-sep,
# installs the systemd unit, and on first installation writes the configuration template and a
# secrets file with fresh random values. It never overwrites existing configuration or secrets.
set -euo pipefail
PKG="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=lib.sh
. "$PKG/deployment/lib.sh"

UPGRADE=false
SKIP_BACKUP=false
for arg in "$@"; do
  case "$arg" in
    --upgrade) UPGRADE=true ;;
    --skip-backup) SKIP_BACKUP=true ;;
    -h|--help) sed -n '2,9p' "$0"; exit 0 ;;
    *) die "unknown option: $arg" ;;
  esac
done

require_root
command -v systemctl >/dev/null || die "systemd is required (CON-10)"
[ -f "$PKG/ai-sep.jar" ] || die "ai-sep.jar not found in $PKG; run from the unpacked package"
require_java
for tool in curl openssl; do command -v "$tool" >/dev/null || die "$tool is required"; done

NEW_VERSION="$(cat "$PKG/VERSION")"

if $UPGRADE; then
  [ -f "$AISEP_HOME/ai-sep.jar" ] || die "no installation found in $AISEP_HOME; run without --upgrade"
  log "Upgrading AI-SEP $(installed_version) -> $NEW_VERSION"
  if service_active; then
    log "Stopping $AISEP_UNIT"
    systemctl stop "$AISEP_UNIT"
  fi
  if ! $SKIP_BACKUP; then
    log "Pre-upgrade backup (a failed migration is recovered by restoring it; SDD 17.3)"
    "$PKG/deployment/backup.sh" --label pre-upgrade-"$NEW_VERSION"
  fi
else
  [ -f "$AISEP_HOME/ai-sep.jar" ] && die "AI-SEP is already installed in $AISEP_HOME; use --upgrade"
  log "Installing AI-SEP $NEW_VERSION"
fi

# System user and directories.
if ! id "$AISEP_USER" >/dev/null 2>&1; then
  useradd --system --user-group --home-dir "$AISEP_VAR" --no-create-home --shell /usr/sbin/nologin "$AISEP_USER"
  log "Created system user $AISEP_USER"
fi
install -d -m 0755 -o root -g root "$AISEP_HOME" "$AISEP_HOME/deployment" "$AISEP_HOME/deployment/service" \
  "$AISEP_HOME/deployment/postgres" "$AISEP_HOME/deployment/execution-host"
install -d -m 0750 -o root -g "$AISEP_USER" "$AISEP_ETC" "$AISEP_ETC/tls" "$AISEP_ETC/exec-tls"
install -d -m 0750 -o "$AISEP_USER" -g "$AISEP_USER" "$AISEP_VAR" "$AISEP_VAR/storage"
install -d -m 0700 -o root -g root "$AISEP_BACKUPS"

# Application files: the JAR is replaced atomically; the previous one is kept for a manual roll-back.
if [ -f "$AISEP_HOME/ai-sep.jar" ]; then
  cp -p "$AISEP_HOME/ai-sep.jar" "$AISEP_HOME/ai-sep.jar.previous"
fi
install -m 0644 -o root -g root "$PKG/ai-sep.jar" "$AISEP_HOME/ai-sep.jar.new"
mv -f "$AISEP_HOME/ai-sep.jar.new" "$AISEP_HOME/ai-sep.jar"
install -m 0644 "$PKG/VERSION" "$AISEP_HOME/VERSION"
[ -f "$PKG/README.md" ] && install -m 0644 "$PKG/README.md" "$AISEP_HOME/README.md"
rm -rf "$AISEP_HOME/LICENSES" && cp -r "$PKG/LICENSES" "$AISEP_HOME/LICENSES" && chmod -R a+rX "$AISEP_HOME/LICENSES"
for f in lib.sh install.sh start.sh stop.sh backup.sh restore.sh audit-archive.sh; do
  install -m 0755 "$PKG/deployment/$f" "$AISEP_HOME/deployment/$f"
done
install -m 0644 "$PKG/deployment/application.yml" "$AISEP_HOME/deployment/application.yml"
install -m 0644 "$PKG/deployment/secrets.env.example" "$AISEP_HOME/deployment/secrets.env.example"
for u in ai-sep.service ai-sep-backup.service ai-sep-backup.timer; do
  install -m 0644 "$PKG/deployment/service/$u" "$AISEP_HOME/deployment/service/$u"
done
install -m 0644 "$PKG/deployment/postgres/create-roles.sql" "$AISEP_HOME/deployment/postgres/create-roles.sql"
install -m 0755 "$PKG/deployment/postgres/create-roles.sh" "$AISEP_HOME/deployment/postgres/create-roles.sh"
install -m 0755 "$PKG/deployment/execution-host/setup.sh" "$AISEP_HOME/deployment/execution-host/setup.sh"

# Configuration and secrets: written once, never overwritten.
if [ ! -f "$AISEP_CONFIG" ]; then
  install -m 0640 -o root -g "$AISEP_USER" "$PKG/deployment/application.yml" "$AISEP_CONFIG"
  log "Wrote $AISEP_CONFIG (edit the REQUIRED values)"
fi
if [ ! -f "$AISEP_SECRETS" ]; then
  umask 0027
  {
    sed -E '/^AISEP_(DB_PASSWORD|DB_OWNER_PASSWORD|MASTER_KEYS)=/d' "$PKG/deployment/secrets.env.example"
    echo "AISEP_DB_PASSWORD=$(openssl rand -hex 24)"
    echo "AISEP_DB_OWNER_PASSWORD=$(openssl rand -hex 24)"
    echo "AISEP_MASTER_KEYS=v1:$(openssl rand -base64 32)"
  } > "$AISEP_SECRETS"
  chown root:"$AISEP_USER" "$AISEP_SECRETS"
  chmod 0640 "$AISEP_SECRETS"
  log "Wrote $AISEP_SECRETS with new random database passwords and master key"
fi

# systemd unit.
install -m 0644 "$PKG/deployment/service/ai-sep.service" "/etc/systemd/system/$AISEP_UNIT"
install -m 0644 "$PKG/deployment/service/ai-sep-backup.service" /etc/systemd/system/ai-sep-backup.service
install -m 0644 "$PKG/deployment/service/ai-sep-backup.timer" /etc/systemd/system/ai-sep-backup.timer
systemctl daemon-reload
systemctl enable "$AISEP_UNIT" >/dev/null 2>&1
log "Installed and enabled $AISEP_UNIT"
# Daily backup (NFR-REC-01). It needs pg_dump 18; start.sh warns when it is missing.
systemctl enable --now ai-sep-backup.timer >/dev/null 2>&1
log "Enabled the daily backup timer ai-sep-backup.timer (02:15 host time; change with systemctl edit ai-sep-backup.timer)"

if $UPGRADE; then
  "$AISEP_HOME/deployment/start.sh"
  log "Upgrade to $NEW_VERSION complete"
  exit 0
fi

cat <<NEXT

AI-SEP $NEW_VERSION is installed but not started. Next steps (Installation Guide, section 4):
  1. Create the database roles on the PostgreSQL 18 server with the generated passwords:
       sudo $AISEP_HOME/deployment/postgres/create-roles.sh            (PostgreSQL on this host)
     or run deployment/postgres/create-roles.sql there with the two passwords from $AISEP_SECRETS.
  2. Edit $AISEP_CONFIG: database URL, public-base-url, execution host, TLS files.
  3. Put the HTTPS certificate and key in $AISEP_ETC/tls/ and the execution-host client
     certificates (ca.pem, cert.pem, key.pem) in $AISEP_ETC/exec-tls/ (readable by group $AISEP_USER).
  4. Optionally add AISEP_ANTHROPIC_API_KEY to $AISEP_SECRETS.
  5. Start:  sudo $AISEP_HOME/deployment/start.sh
  6. Create the first administrator at <public-base-url>/setup with the token in
       $AISEP_VAR/storage/bootstrap/token
NEXT
