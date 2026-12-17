#!/usr/bin/env bash
# Creates the AI-SEP database and roles on a PostgreSQL 18 server on THIS host, using the passwords
# from /etc/ai-sep/secrets.env (written by install.sh). Run as root: sudo ./create-roles.sh
# For a database on another host, copy create-roles.sql there and run it with the two passwords
# (see the Installation Guide); set the database URL in /etc/ai-sep/application.yml.
set -euo pipefail
. "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/../lib.sh"
require_root
command -v psql >/dev/null || die "psql not found (install postgresql-18 or postgresql-client-18)"
SQL="$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/create-roles.sql"
OWNER="$(secret AISEP_DB_OWNER_PASSWORD)"
APP="$(secret AISEP_DB_PASSWORD)"
[ -n "$OWNER" ] && [ -n "$APP" ] || die "database passwords are empty in $AISEP_SECRETS"
# Passwords go to psql on its standard input, never on a command line visible in the process list.
runuser -u postgres -- psql -X -q -v ON_ERROR_STOP=1 -f - <<SQLIN
\set owner_password '$OWNER'
\set app_password '$APP'
\i $SQL
SQLIN
log "Created database aisep with roles aisep_owner and aisep_app"
