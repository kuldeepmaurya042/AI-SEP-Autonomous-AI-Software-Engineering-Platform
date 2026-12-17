-- AI-SEP database and roles on PostgreSQL 18 (SDD 7.1). Run once as a superuser, with the two
-- passwords from /etc/ai-sep/secrets.env passed as psql variables (create-roles.sh does this):
--   psql -v owner_password=... -v app_password=... -f create-roles.sql
-- aisep_owner owns the schema and runs the Flyway migrations; aisep_app is what the running
-- application uses: data access only, no DDL (granted by the first migration). Backups and
-- restores (backup.sh, restore.sh) connect as aisep_owner.
\set ON_ERROR_STOP on
SELECT current_setting('server_version_num')::int >= 180000 AS supported \gset
\if :supported
\else
  \echo 'PostgreSQL 18 or newer is required'
  \quit 3
\endif
CREATE ROLE aisep_owner LOGIN PASSWORD :'owner_password';
CREATE ROLE aisep_app LOGIN PASSWORD :'app_password';
CREATE DATABASE aisep OWNER aisep_owner ENCODING 'UTF8' LC_COLLATE 'C.UTF-8' LC_CTYPE 'C.UTF-8' TEMPLATE template0;
REVOKE ALL ON DATABASE aisep FROM PUBLIC;
GRANT CONNECT, TEMPORARY ON DATABASE aisep TO aisep_app;
\connect aisep
ALTER SCHEMA public OWNER TO aisep_owner;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO aisep_app;
