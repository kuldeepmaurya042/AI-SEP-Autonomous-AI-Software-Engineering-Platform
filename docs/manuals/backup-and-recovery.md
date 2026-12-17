# AI-SEP Backup and Recovery Manual

Version 0.1.0 (Phase 6). The procedures below were executed in the M18 restore drill (`docs/test-evidence/M18/`) and the Phase 6 operations drills (`docs/test-evidence/P6/s6/`): backup and restore with the database on another host over `sslmode=verify-full`, point-in-time recovery, a 2.9 GB restore, and audit archiving (Administrator Manual 12.2).

## 1. What a backup holds

`/opt/ai-sep/deployment/backup.sh` writes `/var/backups/ai-sep/ai-sep-<UTC timestamp>[-label]/` with these contents:

| Item | Content |
| --- | --- |
| `db.dump` | The whole `aisep` database (`pg_dump` custom format, compressed), dumped as `aisep_owner` |
| `storage/` | A copy of the artifact storage (uploads, generated documents, evidence, Git working copies) |
| `config/` | `application.yml`, `secrets.env` (unless `--no-secrets`) and the TLS files |
| `MANIFEST` | Application and PostgreSQL versions, dump and copy times, file count and size |
| `SHA256SUMS` | Checksums of everything above; `restore.sh` verifies them first |

The order matters (DATA-12). The database is dumped first and storage copied second, so every file a database row refers to is already in storage when storage is copied. Files written after the dump are harmless extras. The backup runs while AI-SEP is up; `pg_dump` takes a consistent snapshot.

**The backup contains the master key and passwords** in `config/secrets.env`. Without the master key, stored credentials such as Git tokens cannot be decrypted after a restore. Keep backups encrypted and access-controlled. If you use `--no-secrets`, keep the secrets file somewhere else.

## 2. Taking backups (RPO ≤ 24 h)

```bash
sudo /opt/ai-sep/deployment/backup.sh                    # keeps the newest 7 unlabelled backups
sudo /opt/ai-sep/deployment/backup.sh --label before-change --dest /mnt/backup --keep 14
```

`install.sh` installs and enables a daily backup: `ai-sep-backup.timer` starts `ai-sep-backup.service` at 02:15 host time (with up to 15 minutes' random delay). A run missed while the host was off happens at the next boot. To check or adjust it:

```bash
systemctl list-timers ai-sep-backup.timer          # next and last run
journalctl -u ai-sep-backup.service                # output of the runs
systemctl start ai-sep-backup.service              # run one now
sudo systemctl edit ai-sep-backup.timer            # e.g. [Timer] OnCalendar= then OnCalendar=*-*-* 01:00:00
sudo systemctl edit ai-sep-backup.service          # e.g. [Service] Environment=AISEP_BACKUP_KEEP=14
```

A failed run leaves the unit in the `failed` state (`systemctl is-failed ai-sep-backup.service`); include it in your host monitoring.

Copy each backup to another site (for example `rsync` or `restic`), and monitor the timer's result.

Requirements: `pg_dump` from PostgreSQL 18 (`postgresql-client-18`) and `rsync` on the host that runs the script. It reads the database location from `application.yml` and the owner password from `secrets.env`.

## 3. Point-in-time recovery (RPO ≤ 15 min)

For a 15-minute recovery point, combine WAL archiving with periodic base backups. The steps follow PostgreSQL 18's documentation (chapter "Continuous Archiving and Point-in-Time Recovery") and were exercised in the Phase 6 operations drill on Ubuntu 26.04 with a database server separate from the application server (`docs/test-evidence/P6/s6/`): recovery to a target time on a clean server returned exactly the data committed before that time.

1. On the database server, add a file under `/etc/postgresql/18/main/conf.d/` with:
   ```
   wal_level = replica
   archive_mode = on
   archive_command = 'test ! -f /var/lib/postgresql/wal-archive/%f && cp %p /var/lib/postgresql/wal-archive/%f'
   archive_timeout = 300
   ```
   create the archive directory (owner `postgres`, mode 0700) and restart PostgreSQL. Copy the archive directory to another site continuously, or use `pgBackRest` or `barman` instead of `cp`.
2. Take a base backup daily, as `postgres`: `pg_basebackup -D <dir> -Ft -z -X fetch -c fast`.
3. Copy AI-SEP storage at least every 15 minutes, for example with `rsync` to the backup site.
4. To recover to a point in time T, on the restored or replacement database server:
   1. Stop PostgreSQL, empty the data directory (`/var/lib/postgresql/18/main`) and unpack the base backup into it (`tar -xzf base.tar.gz`); owner `postgres`, mode 0700.
   2. Make the WAL archive available on that server.
   3. Add to `conf.d`:
      ```
      restore_command = 'cp /var/lib/postgresql/wal-archive/%f %p'
      recovery_target_time = '<T, for example 2026-11-20 10:45:36+00>'
      recovery_target_action = 'promote'
      ```
   4. Create `recovery.signal` in the data directory (owner `postgres`) and start PostgreSQL. Wait until `select pg_is_in_recovery()` returns `f`; then remove the recovery settings from `conf.d`.
   5. Restore the storage copy taken closest after T.
   6. Start AI-SEP and check the audit chain (**Audit > Verify hash chain**).

## 4. Restoring

### 4.1 Same host (rolling back data)

```bash
sudo /opt/ai-sep/deployment/restore.sh /var/backups/ai-sep/ai-sep-<timestamp>
```

The script does the following:
- verifies the checksums;
- stops the service;
- asks before replacing a database that holds data (`--yes` skips the question);
- restores the database in a single transaction, so a failure leaves it unchanged;
- replaces storage with the backup's copy;
- starts AI-SEP and waits until it is ready.

### 4.2 Clean host (disaster recovery, NFR-REC-02)

1. Install the operating system packages and the same or a newer AI-SEP package (Installation Guide, section 3). Run `install.sh` but do not start the service.
2. Restore the secrets first; they hold the database passwords and the master key:
   ```bash
   sudo install -m 0640 -o root -g aisep <backup>/config/secrets.env /etc/ai-sep/secrets.env
   ```
3. Create the database and roles (Installation Guide, section 4). `create-roles.sh` reads the restored passwords.
4. Restore everything else and start:
   ```bash
   sudo /opt/ai-sep/deployment/restore.sh <backup> --with-config
   ```
5. Check the result:
   - sign in;
   - **Audit > Verify hash chain** reports the chain intact;
   - open a project and a generated document;
   - for a new host name, update `aisep.security.public-base-url`, the TLS certificate and the execution host's firewall (`setup.sh --app-server <new IP>`).

**Restore time:** the drills' timings are recorded in `docs/test-evidence/M18/` (about 400 MB, 58 s) and `docs/test-evidence/P6/s6/` (2.9 GB: 81 s from installing packages to ready, of which 15 s restoring the data). For larger datasets the time is dominated by `pg_restore` and the storage copy, both roughly linear in size. Measure your own restore once a quarter with a drill like the one in the test evidence.
