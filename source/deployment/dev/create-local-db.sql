-- AI-SEP — local development database (PostgreSQL 18 on Windows, macOS or Linux).
-- Run as the PostgreSQL superuser, choosing two passwords:
--   psql -U postgres -v app_password=... -v owner_password=... -f deployment/dev/create-local-db.sql
-- Same roles and grants as deployment/postgres/create-roles.sql, but with the "C" locale, which
-- exists on every platform (Windows has no C.UTF-8). The tables are created by AI-SEP at first start.
\set ON_ERROR_STOP on
SELECT current_setting('server_version_num')::int >= 180000 AS supported \gset
\if :supported
\else
  \echo 'PostgreSQL 18 or newer is required'
  \quit 3
\endif
CREATE ROLE aisep_owner LOGIN PASSWORD :'owner_password';
CREATE ROLE aisep_app LOGIN PASSWORD :'app_password';
CREATE DATABASE aisep OWNER aisep_owner ENCODING 'UTF8' LC_COLLATE 'C' LC_CTYPE 'C' TEMPLATE template0;
REVOKE ALL ON DATABASE aisep FROM PUBLIC;
GRANT CONNECT, TEMPORARY ON DATABASE aisep TO aisep_app;
\connect aisep
ALTER SCHEMA public OWNER TO aisep_owner;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO aisep_app;
