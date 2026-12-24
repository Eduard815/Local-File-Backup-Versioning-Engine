# Local File Backup & Versioning Engine

A local Java 21 backup engine with encrypted, deduplicated storage and verified restores. The project explores two questions. How much data needs to be written after a small edit? What survives if the JVM stops between storing a block and updating the database?

**One byte inserted at the beginning of a 1 GiB test file** produced a median of **1 new block with content-defined chunking** and **4,097 with fixed 256 KiB blocks**. Both methods read the whole source. The [benchmark protocol and raw data](BENCHMARKS.md) cover five measured runs per configuration after warm-up.

**Ten forced JVM stops** exercised block writes, snapshot publication and cleanup. After each restart, the test restored every committed version and checked its contents. [Per-scenario results](docs/evidence/crash-recovery.csv)

## Run the Java engine tests

Use a JDK 21 with `JAVA_HOME` and `java` pointing to the same installation. Maven Wrapper downloads Maven and dependencies on first use. Run from the repository root.

```powershell
.\mvnw.cmd -pl backup-core test
```

This runs the storage, concurrency, integrity and crash recovery tests without Node.js, Spring Boot or an external database. On Linux, replace `.\mvnw.cmd` with `bash ./mvnw`.

## Build and run the complete application

The build uses Node.js 24 and npm to compile the React UI. Maven runs `npm ci` with the lockfile and packages the static resources in the Spring Boot JAR. The server runs on the JVM and binds to the loopback interface.

```powershell
.\mvnw.cmd clean verify
java lab/Demo.java
```

The optional demo creates a fresh temporary directory. It prints paths for the source, empty vault, catalog, restore destination and a SHA-256 reference file. For an isolated demo, copy the printed **VAULT_DATA** path into the first command below.

```powershell
$env:VAULT_DATA = '<catalog path printed by Demo.java>'
java -Xmx512m -jar backup-app/target/local-backup.jar
```

On Linux use `export VAULT_DATA='<catalog path>'`. The default catalog is under `~/.local-backup-engine`. Set `VAULT_PORT` to change the default port. Each catalog belongs to one vault. Keep the source, vault, data directory and restore destination separate.

**IntelliJ IDEA** — Import the root [pom.xml](pom.xml) as a Maven project. Select JDK 21 for the project and Maven runner. Run the Maven `clean verify` goals once to build the UI. Run [Application.main](backup-app/src/main/java/dev/localvault/app/Application.java) with the `backup-app` classpath and the same `VAULT_DATA` environment variable. Rebuild the UI through Maven after frontend changes.

## Reproduce a selective restore

Use the paths printed by `Demo.java` to restore one file from the first of two snapshots.

1. Open [127.0.0.1:8787](http://127.0.0.1:8787/) and sign in with the one-time **Local Vault bootstrap code** from the Java console. Keep the code private.
2. Create a vault using the empty directory listed under **Vault**. Choose a separate password of at least eight characters.
3. Open the backup plans page (second menu item). Name the plan, enter the **Source** path, save the plan and run it. Wait for **SUCCEEDED**.
4. Change only the file listed under **Edit after first backup**. Run the same plan again and wait for **SUCCEEDED**.
5. Open the snapshots page (fourth menu item). Select the older snapshot, list its files and compare it with the newer snapshot. The edited file should show **MODIFIED_CONTENT**.
6. Select only that file in the older snapshot. Open the restore page (fifth menu item), enter the **Restore to** path, preview the restore and confirm it.
7. Check that the destination contains only the selected file. Run `Get-FileHash -Algorithm SHA256 -LiteralPath '<restored file path>'` in PowerShell. The hash should match the file's original entry in `SHA256SUMS`.
8. Open the maintenance page (sixth menu item) and verify the vault. When verification finishes, stop the application with Ctrl+C. Unlock the vault again after each restart.

## Architecture

```text
React + TypeScript   ── HTTP / SSE ──>  Spring MVC + Security
                                               │
                                 Plans, Jobs, Spring Batch
                                     │                 │
                             H2 / Flyway         Java NIO engine
                             metadata only             │
                                               encrypted blocks
                                            and snapshot manifests
```

| Where to start | What to look for |
| --- | --- |
| [Chunker](backup-core/src/main/java/dev/localvault/core/Chunker.java) | Fixed boundaries and Gear content-defined boundaries, independent of input buffer size |
| [Engine](backup-core/src/main/java/dev/localvault/core/Engine.java) | Streaming reads, bounded executor, cancellation, selective restore and SHA-256 verification |
| [Vault](backup-core/src/main/java/dev/localvault/core/Vault.java) and [Crypto](backup-core/src/main/java/dev/localvault/core/Crypto.java) | HMAC block IDs, optional Zstandard compression, AES-GCM and authenticated manifests |
| [PlanService](backup-app/src/main/java/dev/localvault/app/PlanService.java) and [Catalog](backup-app/src/main/java/dev/localvault/app/Catalog.java) | JPA optimistic locking on plans, JDBC indexing, audit and rebuilding H2 from manifests |
| [BatchStage](backup-app/src/main/java/dev/localvault/app/BatchStage.java) and [SnapshotBrowser](backup-app/src/main/java/dev/localvault/app/SnapshotBrowser.java) | Batched writes, UTF-8 keyset pagination and ordered comparisons of two snapshots |
| [Verification](backup-app/src/main/java/dev/localvault/app/Verification.java) | Restartable Spring Batch verification in groups of 100 distinct blocks |
| [Maintenance](backup-core/src/main/java/dev/localvault/core/Maintenance.java) | Retention preview, protected snapshots and mark-and-sweep collection |
| [Benchmarks](backup-bench/src/main/java/dev/localvault/bench) | JMH microbenchmarks and file workloads with independent restore checks |

The [catalog integration tests](backup-app/src/test/java/dev/localvault/app/IndexIntegrationTest.java) stage 100,000 directory records, rebuild the index, and check page boundaries. A separate test forces a database failure during publication and verifies that the old index survives.

A snapshot commits when its authenticated manifest is published by atomic move. H2 is a rebuildable index for snapshots. It also holds local settings, plans and audit history that cannot be reconstructed from the vault. Unknown snapshots are protected on import. Scheduled plans require a running process and an unlocked vault.

## API and browser tests

After login, open [OpenAPI](http://127.0.0.1:8787/api/v1/openapi). Mutating requests use the session cookie and the `X-CSRF-TOKEN` value from `GET /api/v1/session`. Supply an `Idempotency-Key` for manual backups. Progress is streamed from `GET /api/v1/jobs/{id}/events`.

After the Maven build, run these commands from `web/`.

```sh
npm run typecheck
npm run lint
npm test
npx playwright install chromium
npm run e2e
```

Alternatively, set `BROWSER_EXE` to a local Chromium-based browser. [Playwright](web/e2e/console.spec.ts) starts the JAR on a random loopback port with temporary catalogs. It interrupts a progress stream, checks reconnection and verifies the restored bytes. The browser workflow and authenticated API requests together check for a successful response from each of the 34 operations in the OpenAPI definition. Negative cases include missing credentials, invalid CSRF and cleanup of a damaged vault.
