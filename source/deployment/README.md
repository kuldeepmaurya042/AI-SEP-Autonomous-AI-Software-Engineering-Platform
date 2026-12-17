# AI-SEP delivery package

AI-SEP is one Spring Boot application (`ai-sep.jar`, with the web UI inside) and one configuration file. It runs under systemd on Linux and uses:
- one PostgreSQL 18 database;
- a separate execution host whose container engine runs every build, test and scan in sandboxes.

| Path | Contents |
| --- | --- |
| `ai-sep.jar` | The application: UI, database migrations, default templates, agent definitions |
| `application.yml` | The configuration template, fully commented; no secrets in it |
| `VERSION` | The application version |
| `deployment/install.sh` | Installs the application, or upgrades it with `--upgrade` (taking a backup first) |
| `deployment/start.sh`, `stop.sh` | Start (after checking prerequisites, waiting until ready) and stop |
| `deployment/backup.sh`, `restore.sh` | Backup and restore of the database, storage and configuration |
| `deployment/service/ai-sep.service` | The systemd unit (runs as user `aisep`, hardened) |
| `deployment/postgres/` | `create-roles.sql` and `create-roles.sh` for the database and its two roles |
| `deployment/execution-host/setup.sh` | Prepares the execution host: Docker with a mutual-TLS API, a firewall, the client certificates |
| `deployment/secrets.env.example` | The secrets the service reads from `/etc/ai-sep/secrets.env` |
| `LICENSES/` | The AI-SEP licence and the generated third-party licence report |
| `docs/` | Installation Guide; Backup and Recovery Manual |

## Quick start (Ubuntu 26.04 LTS application server)

```bash
sudo apt-get install -y openjdk-25-jre-headless postgresql-18 postgresql-client-18 rsync curl openssl
tar -xzf AI-SEP-<version>.tar.gz && cd AI-SEP
sudo ./deployment/install.sh
sudo /opt/ai-sep/deployment/postgres/create-roles.sh     # PostgreSQL on this host
sudoedit /etc/ai-sep/application.yml                      # REQUIRED values: URLs, execution host, TLS files
sudo /opt/ai-sep/deployment/start.sh
```

Then open `<public-base-url>/setup` and create the first administrator. Use the one-time token from `/var/lib/ai-sep/storage/bootstrap/token`.

These steps are a summary. Read `docs/installation-guide.md` before installing; it also covers:
- PostgreSQL on another host;
- TLS;
- execution-host setup;
- Ubuntu 24.04 hosts;
- upgrades.

Backups are covered in `docs/backup-and-recovery.md`.
