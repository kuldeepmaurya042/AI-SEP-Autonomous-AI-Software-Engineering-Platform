# Running AI-SEP from source on a workstation

For trying AI-SEP or developing it on your own machine (Windows, macOS or Linux), straight from the source folder or an IDE. This is **not** an installation: production runs on Ubuntu as described in the *Installation and Deployment Guide*.

## 1. What you need

- **JDK 25** and **Maven 3.9+**. Node.js is downloaded by the build.
- **PostgreSQL 18**, on this machine or reachable from it (on Windows, the EDB installer from postgresql.org).
- Optional: a Linux **execution host** prepared with `deployment/execution-host/setup.sh`. Without one AI-SEP runs, but builds, tests, scans and document parsing and rendering wait in the queue, and the dashboard shows the execution host as unavailable.

## 2. Create the database (once)

Choose two passwords and run as the PostgreSQL superuser, from the `source` folder:

```
psql -U postgres -v app_password=<app password> -v owner_password=<owner password> -f deployment/dev/create-local-db.sql
```

This creates the roles `aisep_app` (used by the application) and `aisep_owner` (owns the schema and runs the migrations) and the database `aisep`. AI-SEP creates the tables at its first start.

## 3. Set three environment variables

| Variable | Value |
| --- | --- |
| `AISEP_DB_PASSWORD` | the app password from step 2 |
| `AISEP_DB_OWNER_PASSWORD` | the owner password from step 2 |
| `AISEP_MASTER_KEYS` | `v1:` followed by 32 random bytes in base64: `"v1:" + (openssl rand -base64 32)`, or in PowerShell `$b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); "v1:" + [Convert]::ToBase64String($b)` (a cryptographic random generator; not `Get-Random`) |

Optional: `AISEP_ANTHROPIC_API_KEY` for cloud AI. Keep these values out of files in the repository.

In IntelliJ IDEA or Eclipse, put them in the run configuration's environment variables. In PowerShell: `$env:AISEP_DB_PASSWORD = "..."` and so on, in the window you start AI-SEP from.

## 4. Build and start

From the `source` folder:

```
mvn clean package -DskipTests
java -jar target/ai-sep.jar --spring.config.location=file:deployment/dev/application-local.yml
```

In an IDE: main class `com.aisep.AisepApplication`, working directory the `source` folder, program argument `--spring.config.location=file:deployment/dev/application-local.yml`, and the environment variables from step 3. Build once with Maven first (`mvn clean package -DskipTests`) so the user interface is in `target/classes`.

`deployment/dev/application-local.yml` sets plain HTTP on port 8080, cookies without the Secure flag (necessary over HTTP), storage under `local-data/` in the working directory, and the database on `localhost:5432`. Edit it for another database address or port.

**Without `--spring.config.location`** AI-SEP has no database address and stops with "Failed to configure a DataSource: 'url' attribute is not specified". That is expected: on a server the address comes from `/etc/ai-sep/application.yml`.

## 5. First sign-in

At the first start AI-SEP writes a one-time setup token to `local-data/storage/bootstrap/token` and also prints it in the log ("No administrator exists. First-run setup token …"). Open `http://localhost:8080/setup`, enter the token and create the first administrator. Then continue with the *Administrator Manual*.

## 6. Troubleshooting

| Message | Cause |
| --- | --- |
| `Failed to configure a DataSource: 'url' attribute is not specified` | The program argument `--spring.config.location=…` is missing |
| `password authentication failed for user "aisep_owner"` / `"aisep_app"` | `AISEP_DB_OWNER_PASSWORD` / `AISEP_DB_PASSWORD` not set in the environment AI-SEP was started from, or different from step 2 |
| `Required secret AISEP_MASTER_KEYS is not usable` | Step 3: not set, or not in the form `v1:<base64 of 32 bytes>` |
| `ConflictingBeanDefinitionException` | Old source files or compiled classes left over: run `mvn clean` and compare the folder with the repository (D-255) |
| Signed in, but every action says "not signed in" | Opened over HTTP with `secure-cookies: true`; use the local configuration file |
