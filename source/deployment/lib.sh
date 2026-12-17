#!/usr/bin/env bash
# Shared helpers for the AI-SEP operations scripts. Sourced, not run.
# Paths can be overridden by environment variables (used by the install drill and by operators with
# non-default layouts); the defaults are the layout of SDD 17.1.

AISEP_USER="${AISEP_USER:-aisep}"
AISEP_HOME="${AISEP_HOME:-/opt/ai-sep}"
AISEP_ETC="${AISEP_ETC:-/etc/ai-sep}"
AISEP_VAR="${AISEP_VAR:-/var/lib/ai-sep}"
AISEP_BACKUPS="${AISEP_BACKUPS:-/var/backups/ai-sep}"
AISEP_UNIT="${AISEP_UNIT:-ai-sep.service}"
AISEP_CONFIG="$AISEP_ETC/application.yml"
AISEP_SECRETS="$AISEP_ETC/secrets.env"
REQUIRED_JAVA=25

log() { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
require_root() { [ "$(id -u)" -eq 0 ] || die "run as root (sudo $0 $*)"; }

# Major version of the java on PATH (or $JAVA), or 0.
java_major() {
  local java="${JAVA:-java}" v
  command -v "$java" >/dev/null 2>&1 || { echo 0; return; }
  v="$("$java" -XshowSettings:properties -version 2>&1 | awk -F'= ' '/java.specification.version/ {print $2; exit}')"
  echo "${v:-0}"
}

require_java() {
  local major
  major="$(java_major)"
  [ "$major" = "$REQUIRED_JAVA" ] || die "Java $REQUIRED_JAVA runtime required (found: ${major/#0/none}). Install e.g. openjdk-25-jre-headless."
}

# Reads a value from secrets.env without sourcing it into the caller's environment.
secret() {
  local key="$1"
  [ -r "$AISEP_SECRETS" ] || die "cannot read $AISEP_SECRETS"
  sed -n "s/^${key}=//p" "$AISEP_SECRETS" | tail -1
}

# Value of a nested key in the YAML config: yaml_get aisep.storage.root
# Handles the block-mapping style of application.yml (indentation, comments, quotes); not flow style
# or multi-line values, which these scripts do not need. The application itself parses the file fully.
yaml_get() {
  awk -v path="$1" '
    function trim(s) { sub(/^[ \t]+/, "", s); sub(/[ \t]+$/, "", s); return s }
    BEGIN { n = split(path, want, "."); depth = 0 }
    /^[ \t]*(#|$)/ { next }
    {
      ind = match($0, /[^ ]/) - 1
      content = substr($0, ind + 1)
      if (content !~ /^[A-Za-z0-9_.-]+:/) next
      key = content; sub(/:.*/, "", key)
      val = content; sub(/^[^:]*:/, "", val); sub(/[ \t]+#.*$/, "", val); val = trim(val)
      while (depth > 0 && indent[depth] >= ind) depth--
      depth++; indent[depth] = ind; name[depth] = key
      if (depth == n) {
        ok = 1
        for (i = 1; i <= n; i++) if (name[i] != want[i]) { ok = 0; break }
        if (ok) { gsub(/^["\x27]|["\x27]$/, "", val); print val; exit }
      }
    }' "$AISEP_CONFIG"
}

# Kept for readability: yaml_value <section> <key> reads aisep.<section>.<key>.
yaml_value() { yaml_get "aisep.$1.$2"; }

# The JDBC URL of the datasource and its parts.
jdbc_url() { yaml_get spring.datasource.url; }
db_host() { jdbc_url | sed -E 's#^jdbc:postgresql://([^:/?]+).*#\1#'; }
db_port() { local p; p="$(jdbc_url | sed -nE 's#^jdbc:postgresql://[^:/?]+:([0-9]+).*#\1#p')"; echo "${p:-5432}"; }
db_name() { jdbc_url | sed -E 's#^jdbc:postgresql://[^/]+/([^?]+).*#\1#'; }
db_sslmode() { local m; m="$(jdbc_url | sed -nE 's#.*[?&]sslmode=([a-z-]+).*#\1#p')"; echo "${m:-prefer}"; }
# The CA of a database server checked with sslmode=verify-ca/verify-full (empty when not set).
db_sslrootcert() { jdbc_url | sed -nE 's#.*[?&]sslrootcert=([^&]+).*#\1#p'; }
# Exports the libpq connection settings of the configured database for the owner role.
db_env() {
  PGHOST="$(db_host)"; PGPORT="$(db_port)"; PGDATABASE="$(db_name)"; PGSSLMODE="$(db_sslmode)"
  export PGHOST PGPORT PGDATABASE PGSSLMODE PGUSER=aisep_owner
  local ca; ca="$(db_sslrootcert)"
  if [ -n "$ca" ]; then
    [ -r "$ca" ] || die "the database CA certificate $ca (sslrootcert in the database URL) is not readable"
    export PGSSLROOTCERT="$ca"
  fi
}

storage_root() {
  local r
  r="$(yaml_value storage root)"
  echo "${r:-$AISEP_VAR/storage}"
}

# Readiness URL from server.port and server.ssl.enabled (override with AISEP_HEALTH_URL).
health_url() {
  if [ -n "${AISEP_HEALTH_URL:-}" ]; then echo "$AISEP_HEALTH_URL"; return; fi
  local port scheme
  port="$(yaml_get server.port)"
  scheme=http
  [ "$(yaml_get server.ssl.enabled)" = "true" ] && scheme=https
  echo "$scheme://127.0.0.1:${port:-8080}/actuator/health/readiness"
}

service_active() { systemctl is-active --quiet "$AISEP_UNIT"; }

wait_ready() {
  local url timeout="${1:-240}" i
  url="$(health_url)"
  for ((i = 0; i < timeout; i += 3)); do
    if curl -fsk --max-time 3 "$url" 2>/dev/null | grep -q '"UP"'; then
      return 0
    fi
    service_active || { systemctl status "$AISEP_UNIT" --no-pager -n 30 >&2 || true; die "the service stopped during start-up (journalctl -u $AISEP_UNIT)"; }
    sleep 3
  done
  die "not ready after ${timeout}s at $url (journalctl -u $AISEP_UNIT)"
}

installed_version() { cat "$AISEP_HOME/VERSION" 2>/dev/null || echo unknown; }
