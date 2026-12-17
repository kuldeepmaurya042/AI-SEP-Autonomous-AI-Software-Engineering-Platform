# AI-SEP Installation and Deployment Guide

Version 0.1.0 (Phase 6). Every step below was executed in the M18 install and restore drill (`docs/test-evidence/M18/`) or the Phase 6 drills (`docs/test-evidence/P6/`: database on another host with `verify-full`, upgrade with `install.sh --upgrade`, Podman execution host), except where a step is marked *not exercised in the drill*. After installing, continue with the *Administrator Manual*.

## 1. What you install

| Element | Where | Notes |
| --- | --- | --- |
| AI-SEP application (`ai-sep.jar` and one `application.yml`) | Application server, under systemd | Java 25 runtime |
| PostgreSQL 18 | The application server or a database server | One database, `aisep`, with two roles |
| Execution host | A separate Linux host with Docker Engine | Runs all sandboxes; reached only from the application server, over mutual TLS |
| Optional services | Your network | SMTP (password reset, e-mail notifications), ClamAV `clamd` (upload scanning), Anthropic API, GitHub/GitLab |

## 2. Supported platform

- **Application server:** Linux x86_64 with systemd. The reference platform is Ubuntu 26.04 LTS, whose archive provides both `openjdk-25-jre-headless` and `postgresql-18`.
- **Ubuntu 24.04 LTS:** also supported.
  - Java: `openjdk-25-jre-headless` is in `noble-updates`.
  - PostgreSQL 18: comes from the PostgreSQL project's APT repository (apt.postgresql.org; follow its official instructions). *Not exercised in the drill.*
- **Execution host:** Linux x86_64 with systemd and cgroup v2. Docker Engine is installed by `setup.sh` from the distribution (`docker.io`).
- **Sizing:**

  | Host | Minimum | Recommended |
  | --- | --- | --- |
  | Application server | 4 vCPU, 8 GB RAM | — |
  | Execution host | 8 vCPU, 16 GB RAM, 200 GB disk for images and workspaces | More for parallel builds |

## 3. Install the application server

```bash
sudo apt-get update
sudo apt-get install -y openjdk-25-jre-headless postgresql-client-18 rsync curl openssl
tar -xzf AI-SEP-<version>.tar.gz
cd AI-SEP
sha256sum -c ../AI-SEP-<version>.tar.gz.sha256     # run in the folder holding the archive before unpacking
sudo ./deployment/install.sh
```

`install.sh` does the following:
- checks for systemd and Java 25;
- creates the system user `aisep`;
- creates these directories:

  | Directory | Holds |
  | --- | --- |
  | `/opt/ai-sep` | Application |
  | `/etc/ai-sep` | Configuration |
  | `/var/lib/ai-sep/storage` | Data files |
  | `/var/backups/ai-sep` | Backups |

- installs and enables `ai-sep.service` (it does not start it);
- writes `/etc/ai-sep/application.yml` and `/etc/ai-sep/secrets.env`. The secrets file gets new random passwords for both database roles and a new master encryption key (mode 0640, group `aisep`).

`install.sh` never overwrites existing configuration or secrets.

## 4. Create the database

The database runs on PostgreSQL 18. On the application server, install it with `sudo apt-get install -y postgresql-18`. Then create the database and roles with the passwords `install.sh` generated:

```bash
sudo /opt/ai-sep/deployment/postgres/create-roles.sh
```

For a database on another host:
1. Copy `deployment/postgres/create-roles.sql` to that host.
2. Run it as a superuser. Feed the two passwords from `/etc/ai-sep/secrets.env` on standard input, so they never appear in a process list:
   ```bash
   sudo -u postgres psql -X -v ON_ERROR_STOP=1 -f - <<'SQL'
   \set owner_password '<AISEP_DB_OWNER_PASSWORD>'
   \set app_password '<AISEP_DB_PASSWORD>'
   \i create-roles.sql
   SQL
   ```
3. Allow the application server in `pg_hba.conf`, using `scram-sha-256` (and `hostssl` when TLS is used).
4. Set `spring.datasource.url` to that host.

The role `aisep_owner` owns the schema and applies migrations at start-up. The role `aisep_app` is what the running application uses; it can read and write data but run no DDL.

## 5. Prepare the execution host

On the execution host, as root, with the application server's IP address:

```bash
sudo ./deployment/execution-host/setup.sh --app-server <app-server-IP> --name <exec-host DNS name>
```

The script does the following:
- installs Docker Engine;
- creates a CA, a server certificate and a client certificate;
- makes the Docker API listen on TLS port 2376 with client-certificate authentication;
- installs an nftables firewall that accepts port 2376 only from the application server;
- writes `aisep-exec-client.tar.gz`.

**Podman instead of Docker (FR-EXE-001).** Add `--engine podman`:

```bash
sudo ./deployment/execution-host/setup.sh --app-server <app-server-IP> --name <exec-host DNS name> --engine podman
```

Podman's Docker-compatible API has no TLS of its own, so the script publishes the API socket through stunnel on port 2376 and requires client certificates. The certificates, firewall and client bundle are the same as for Docker.

By default Podman runs rootless as the system user `aisep-exec`. The script creates the user and its subordinate IDs, enables lingering, delegates the cpu, memory and pids controllers, and starts the user's `podman.socket`. Rootless sandboxes need a host with cgroup v2 (the default on Ubuntu 24.04/26.04 and Debian 12/13). Use `--podman-mode rootful` to run the API as root instead.

Load images into the engine's own storage with `--load-images`. The archive is streamed in, so the engine's user does not need to be able to read it. Then register the images as usual. If Docker is also installed on the same host, it sets the kernel's forward policy to DROP. That blocks traffic between containers on Podman's internal networks, such as a sandbox and the egress proxy. Use a dedicated host for Podman.

Copy the client bundle securely to the application server. Delete it on the execution host afterwards. Then, on the application server:

```bash
sudo tar -C /etc/ai-sep/exec-tls -xzf aisep-exec-client.tar.gz
sudo chown root:aisep /etc/ai-sep/exec-tls/*.pem
sudo chmod 0640 /etc/ai-sep/exec-tls/*.pem
```

Next, get the sandbox images onto the execution host:
- **Build them there:** use the source repository's `deployment/images/build-base.sh`, then `SUITE=resolute build-base.sh` (the Node image's Ubuntu 26.04 base), then `GRADLE_VERSION=<9.1.0 or later> java/prepare-gradle.sh` (official Gradle distribution, checksum-verified), then `build-images.sh`.
- **Or load them:** pass an archive made with `docker save` via `setup.sh --load-images <file>`.

Once AI-SEP is running, register the images under **Administration > Execution**.

## 6. Configure

Edit `/etc/ai-sep/application.yml`. Every key is commented. The REQUIRED ones are:

| Key | Value |
| --- | --- |
| `spring.datasource.url` | `jdbc:postgresql://<host>:5432/aisep`. For a database on another host, enable TLS in PostgreSQL and add `?sslmode=verify-full&sslrootcert=/etc/ai-sep/tls/db-ca.crt`, so the connection is encrypted and the server is verified |
| `aisep.security.public-base-url` | The URL users open |
| `aisep.execution.docker-host` | `tcp://<exec host>:2376` |
| `server.ssl` and `spring.ssl.bundle.pem.aisep-web` | Certificate and key in PEM format. Put them in `/etc/ai-sep/tls/` (owner root, group `aisep`, mode 0640) |

To terminate TLS at a reverse proxy instead, set `server.ssl.enabled: false`, choose an HTTP port, and keep `aisep.security.secure-cookies: true`.

Optional settings in `/etc/ai-sep/secrets.env`: `AISEP_ANTHROPIC_API_KEY`, and `AISEP_SMTP_PASSWORD` together with the commented `spring.mail` block.

## 7. Start, first administrator, stop

```bash
sudo /opt/ai-sep/deployment/start.sh
```

`start.sh` checks these, in order:
- Java 25;
- the configuration;
- the secrets file's permissions and required values;
- the storage directory;
- the TLS files.

It then starts the service and waits for `/actuator/health/readiness` to report UP. On the first start, open `<public-base-url>/setup` and create the first administrator with the one-time token in `/var/lib/ai-sep/storage/bootstrap/token` (valid for 60 minutes after start). The setup sets up two-step verification for the administrator.

```bash
sudo /opt/ai-sep/deployment/stop.sh        # graceful; running jobs resume after the next start
journalctl -u ai-sep -f                    # JSON logs
```

## 8. Upgrade

```bash
tar -xzf AI-SEP-<new version>.tar.gz && cd AI-SEP
sudo ./deployment/install.sh --upgrade
```

The upgrade runs in this order:
1. Stops the service.
2. Takes a labelled backup (`pre-upgrade-<version>`), which retention never deletes.
3. Replaces the JAR, keeping the previous one as `ai-sep.jar.previous`.
4. Starts the service, which applies the new database migrations.

If a migration fails, AI-SEP does not start. Recover with `restore.sh` and the pre-upgrade backup (see the Backup and Recovery Manual), then reinstall the previous package.

## 9. Files and permissions

| Path | Owner / mode | Contents |
| --- | --- | --- |
| `/opt/ai-sep/` | root, 0755 | `ai-sep.jar`, `VERSION`, `LICENSES/`, `deployment/` (scripts) |
| `/etc/ai-sep/application.yml` | root:aisep 0640 | Configuration |
| `/etc/ai-sep/secrets.env` | root:aisep 0640 | Passwords and master key |
| `/etc/ai-sep/tls/`, `exec-tls/` | root:aisep 0750 | Web TLS; execution-host client certificates |
| `/var/lib/ai-sep/storage/` | aisep 0750 | Uploads, generated documents, evidence, Git working copies |
| `/var/backups/ai-sep/` | root 0700 | Backups |
| `/etc/systemd/system/ai-sep.service` | root 0644 | Service unit |
| `/etc/systemd/system/ai-sep-backup.service`, `.timer` | root 0644 | Daily backup (enabled by `install.sh`) |
