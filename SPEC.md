# Local File Backup & Versioning Engine

A Java engine for incremental backups and verified restores. Build the Spring Boot application from source and open its local web interface.

## Product overview

Manual copies and successive archives consume disk space. They make it difficult to verify previous versions or restore a single file. The goal is to recover an earlier document, project or directory without duplicating all its data.

### User workflow

- Start the application with Java 21. Open the local URL and enter the one-time code from the console. Choose an empty test directory and set a separate vault password.

- Create a backup plan with a source directory, exclusion rules, schedule and retention policy. Run the first backup manually.

- Review progress, errors, bytes read, blocks reused and storage used. Edit files and take more snapshots.

- Browse the history and compare two versions by path and hash. Select a file or subdirectory and restore it to a new destination.

- Verify the entire vault. Preview which snapshots will expire and which blocks can be deleted. Confirm each operation separately.

- If the H2 database is lost, open the existing vault with its password and rebuild the snapshot catalog.

### Implementation

Restic and Borg address similar needs. This project implements its own scanner, chunker, block store, manifests, restore logic, verification and garbage collection. It runs independently of both products. Java NIO, standard cryptographic libraries, Zstandard and H2 provide file access, encryption, compression and persistence.

### Operating boundaries

The application runs locally without cloud services or a message broker. It cannot recover files deleted before the first backup. Bidirectional sync, disk imaging, VSS, transactional backups of live databases, ransomware protection and enterprise certification are outside its scope.

## Functional requirements and limits

| ID / milestone | Minimum acceptance criteria |
| --- | --- |
| F01 · M1 | Create a password-protected vault with a unique ID and versioned formats. Reject unsafe paths. Import and rebuild follow in M3. |
| F02 · M1 | Configure one local root per plan, relative exclusions and manual backups. Skip symbolic links. |
| F03 · M1 | Split files into fixed blocks, compute SHA-256, deduplicate and store data. Include empty files and directories in the manifest. |
| F04 · M2 | Support content-defined chunking, incremental snapshots, compression and verified full or selective restores. |
| F05 · M2 | Show history, differences, paged entries, progress, errors and partial backups. Allow cancellation. |
| F06 · M3 | Recover after forced process exits, rebuild the catalog from manifests and verify the entire vault with Spring Batch. |
| F07 · M3 | Preview and confirm retention and mark-and-sweep collection. Allow safe retries. |
| F08 · M4 | Schedule backups, coalesce WatchService events, limit resource use and expose controls in the UI. |
| F09 · M4 | Secure local access with Spring Security. Test authentication, content protection, audit records and request rejection. |
| F10 · M5 | Rebuild from source and provide tests, documented benchmarks and a local demo. |

### Version 1.0 contract

One OS user runs one active process with one vault. Plans have distinct, non-overlapping sources. The engine saves accessible regular files, directories, Unicode paths and modification times where supported. Explicit exclusions are visible. It reads hard links as separate files. The format does not preserve hard-link relationships, ACLs, POSIX permissions, sparse allocation, alternate streams, symlinks or special files.

Storage format v1 encrypts data from the first backup. Final validation includes a clean build, automated tests, reproducible measurements and a local demo.

## Technologies and responsibilities

| Technology | Role |
| --- | --- |
| Java 21 LTS | Core engine, NIO.2, FileChannel, hashing, bounded concurrency and streaming I/O. |
| Spring Boot / Maven | Modules, dependency injection, configuration, REST and repeatable builds with Maven Wrapper. |
| Spring Data JPA and JDBC | Hibernate uses @Version for plans. JdbcTemplate handles indexes, operations, auditing and batch writes. |
| H2 embedded file mode + Flyway | Local catalog, job state and schema migrations. The vault is authoritative. H2 runs in the application process. |
| Spring Security + Validation | Local sessions, CSRF protection, request validation and authorization. |
| Spring Scheduling + SSE | Scheduled tasks and one-way progress updates to the browser. |
| Spring Batch | Block verification in batches with checkpoints and controlled restarts. The engine handles backups. |
| Java JCA/JCE + Bouncy Castle | AES-GCM, SHA-256, HMAC, SecureRandom, library HKDF and JCA PBKDF2. |
| zstd-jni | Bounded block compression. Store raw bytes when compression saves too little space. |
| React + TypeScript + Vite | Static UI served by Spring Boot. Node.js is needed only for development and builds. |
| JUnit 5, Playwright, JMH | File system, H2 and browser tests. JMH measures chunking in isolation. |
| Actuator, Micrometer, GitHub Actions | Local metrics and automated builds and tests on Windows and Ubuntu. |

### Runtime dependencies

The engine runs in a single process. H2 stores the local catalog. Tests use temporary directories. Java 21 and Maven Wrapper suffice for the core tests. Node.js and npm build the UI. The application requires no external services.

## Architecture and source layout

```text
Local browser (React build packaged in the JAR)
         | REST + SSE, same origin
Spring Boot: api / security / plans / jobs / scheduler
         | Java interfaces, local calls
backup-core: scan -> chunk -> digest -> compress -> encrypt
         |                               |
H2: index / job / audit         Vault: blocks + manifests
         ^                               |
         +--------- rebuild catalog -----+
Restore / Verify / Retention / GC share the same vault
```

### Maven modules and contracts

```text
local-backup-engine/
  backup-core/       domain, scan, chunk, store, crypto, manifest,
                     backup, restore, verify, retention
  backup-app/        api, security, jobs, persistence, batch, config
  backup-bench/      JMH, FIXED and CDC comparisons, memory
  web/               React, TypeScript, Vite, Playwright
  .github/workflows/ Windows and Ubuntu checks
  docs/              format, decisions, recovery, results
  lab/               Demo.java for synthetic data
  pom.xml  mvnw  mvnw.cmd  README.md  SPEC.md  TEST_MATRIX.md
```

| Java interface | Contract |
| --- | --- |
| Chunker | chunk(InputStream, Sink) streams blocks in order. |
| Vault | put stores blocks and readVerified checks them. The engine verifies existing blocks before reuse. |
| Manifest and Vault | commit publishes a snapshot atomically. read authenticates its manifest. |
| Engine.backup | Scans the source and reports errors and exclusions. |
| Engine.restore and verify | Check file length and SHA-256 independently of Spring. |
| Jobs and Catalog | Coordinate operations and rebuild snapshot history from manifests. |

The Java engine is independent of Spring, JPA and HTTP. Separate controllers expose each group of operations. The import, check and restore commands call the engine directly, even when the H2 catalog is missing.

## Vault layout and invariants

```text
vault/
  config.json          magic, vault UUID, format, chunker, key envelope
  vault.lock           OS lock, never delete to force access
  blobs/ab/cd/<64 hex>.blob   immutable objects
  snapshots/<uuid>.manifest   atomically published encrypted manifests
  staging/<job-id>/    temporary files and unpublished manifests
  trash/               retired manifests before pruning, GC metadata
```

H2 lives in the application data directory, separate from the vault. The vault configuration holds public parameters and a wrapped master key. It never stores the password. A snapshot is committed when a valid, authenticated manifest appears at its final UUID path. Job status and H2 records alone cannot establish that a snapshot exists.

### Manifest v1 contract

```text
header: formatVersion, vaultId, snapshotId, planId, createdAt,
        sourceLabel, sourceRootHint, scanStart, scanEnd, completeness,
        chunkerVersion, exclusionRules, errorSummary
entries (sorted by UTF-8 path bytes):
  relativePath, kind=FILE|DIR, sizeBytes, modifiedAt, fileSha256,
  chunks=[{id, length}, ...]  // reconstruction order
errors: relativePath, reasonCode, safeMessage
footer: fileCount, directoryCount, logicalBytes
```

The encrypted envelope contains a UTF-8 JSON Lines stream with separate record types for the header, entries, errors and footer. The parser limits line size, depth and entry count. Version 1 accepts at most 64 MiB of plaintext and 100,000 entries per snapshot. Authenticate the whole manifest before parsing. Release the bounded plaintext buffer before starting workers. Never write plaintext to a temporary file.

### Correctness invariants

- Committed snapshots are immutable. At commit, each reference points to a valid blob. Every file records its ordered blocks, total length and SHA-256.

- The vault shares immutable blocks. Collection cannot overlap a backup, restore or verification.

- A corrupt manifest is reported separately and blocks destructive operations.

- A lost snapshot index can be rebuilt from the configuration and manifests. Local settings and job history may be lost.

## Scanning and incremental storage

### Safe scanning and consistency

Walk the source with Files.walkFileTree without FOLLOW_LINKS. Read BasicFileAttributes with NOFOLLOW_LINKS and order entries deterministically. Keep source, vault, application data and restore paths separate. Check the real root, path containment and file identity. Reject links and special files. On Windows, use OS attributes to detect junctions and reparse points. Reject sources where these checks cannot run reliably.

Strict mode reads every file on each run. Compare fileKey, size and mtime before and after each read. Retry up to twice on change. Report unstable or inaccessible files as errors without reusing stale entries. A PARTIAL snapshot can restore its included files. Files may reflect different times. Edits that preserve metadata may go undetected. A scan cannot guarantee a consistent view of a live application.

### Fixed and content-defined chunking (CDC)

The baseline uses 256 KiB blocks. Gear CDC uses the published table of 256 deterministic unsigned 64-bit values. The minimum, target and maximum sizes are 64 KiB, about 256 KiB and 1 MiB. Each vault keeps its original table and parameters. M1 uses FIXED test vaults. M2 defaults to CDC and reads both profiles. Reset h at every boundary. Java long overflow implements arithmetic modulo 2^64. Read buffer size cannot affect the boundaries.

```text
h = 0; n = 0
for each unsigned byte x:
    h = (h << 1) + GEAR[x]; append(x); n++
    if n >= MAX or (n >= MIN and (h & MASK) == 0):
        emit(chunk); h = 0; n = 0
if n > 0: emit(lastChunk)
// MASK = (1L << 18) - 1. Measure the actual size distribution.
```

An empty file has zero blocks and the SHA-256 of an empty byte sequence. Stream the full file through SHA-256. A block ID is HMAC-SHA256(K_id, plaintext). Reuse is local to the vault. Authenticate and verify existing blocks before referencing them. If a block is corrupt, fail the backup and preserve the original object.

CDC can reuse blocks after insertions or deletions. Savings depend on the input. Storage grows incrementally, but the scanner still reads the entire source. A shortcut based only on size and mtime is outside the default mode.

## Compression, encryption and integrity

The design protects vault contents from readers without the password and detects changes to authenticated objects. Risks include malware running under the OS account, deletion of the entire vault, rollback to an old copy and password loss. H2 stores local paths and states in plaintext. File permissions control access to this metadata.

### Keys and envelopes

- SecureRandom generates a 32-byte master key and 32-byte salt. PBKDF2WithHmacSHA256 derives a 32-byte wrapping key using 600,000 iterations. AES-256-GCM wraps the master key with a random 12-byte nonce and 16-byte tag. AAD covers the format, vault UUID and KDF parameters. Validate config size and KDF limits before derivation.

- Library HKDF-SHA256 separates K_id from object keys. For each blob or manifest, derive an AES key from the master key, a fresh 32-byte salt and context containing the type, vaultId and objectId. Generate a new 12-byte nonce. Use fresh salt and nonce on every retry.

- The binary layout contains magic/version/type/id/codec/plainLength/cipherLength/salt/nonce/ciphertext+tag. The canonical header is AAD. Check limits before allocation, then recheck the blob ID and length after decoding. Validate the manifest UUID after authentication.

- Try Zstandard level 3 before encryption. Use RAW unless compression saves at least 32 bytes. Limit decompression to plainLength and MAX. Blobs hold up to 1 MiB of plaintext. Manifests use RAW with a separate 64 MiB ceiling.

- Keep passwords out of logs, command arguments, URLs and databases. Unlock in memory and lock after active jobs finish. Clear byte[] and char[] where possible. The JVM may retain copies. Restart requires manual unlocking. Version 1 has no password reset. Share recovery instructions without exposing the key.

### Required tests

Cover round trips, incorrect passwords, altered AAD, oversized headers, ciphertext corruption, fresh salts and nonces, cross-vault swaps, excessive decompression and file hash mismatches. Check HKDF against RFC 5869. Use established libraries for cryptography and compression. This educational format has no external audit. Keep independent copies of critical data.

## Backup, concurrency and commit

### Pipeline and resource limits

The vault accepts one main operation at a time. A ThreadPoolExecutor runs 1–4 workers, two by default, with a 16-file queue. CallerRunsPolicy slows scanning when the queue fills. A semaphore caps concurrent reads even when the scanning thread executes a task. Each file is read sequentially. Measure configurations with one, two and four workers separately.

Write file results to H2 staging tables in small batches. Exclude incomplete entries. Generate the manifest from sorted staging rows. Check counts, lengths and the authentication of referenced blobs before commit. Keep database transactions separate from file I/O.

### Publishing a blob

```text
lockStripe(id)
  if exists(finalPath): readVerified(id); return REUSED
  write encrypted object to temp sibling on same filesystem
  FileChannel.force(true); close; verify temp
  move temp -> final with ATOMIC_MOVE; no overwrite under lock
  best-effort force directory if OS supports it
unlockStripe(id)
```

Test atomic moves during vault creation. Reject file systems that cannot support them. Never fall back to copying and deleting. ATOMIC_MOVE alone cannot guarantee durability after power loss. Startup checks detect inconsistencies. External writers must stay out of the vault.

### Committing a snapshot

- Create a job and staging rows. On cancellation or a write failure before publication, leave the manifest unpublished. Cleanup can find unreferenced blocks later.

- Write the encrypted manifest to a temporary file, flush and close it, authenticate it fully and publish it atomically. Publication is the commit point. Cancellation is too late after this step.

- Update H2 in a transaction and mark the job SUCCEEDED or PARTIAL. If H2 fails after commit, the next rebuild discovers the manifest. The UI must account for the committed snapshot.

- Check for cancellation between files and blocks. Close channels, stop workers and clean only this job's staging area. Never delete blobs during backup.

## Persistence, jobs and crash recovery

| H2 table | Fields and constraints |
| --- | --- |
| backup_plan | id UUID, validated root, label, rules_json, schedule, enabled, retention and version. |
| job | id UUID, kind, plan_id, snapshot_id, state, phase, counters, error_code, idem, payload_digest. The (kind, idem) pair is unique. |
| snapshot_index | id UUID PK, plan_id, created_at UTC, completeness, health, logical_bytes, file_count, manifest_name, format_version. |
| entry_index | snapshot_id + relative_path PK, kind, size, mtime, sha256. Indexed for browsing with bounded path lengths. |
| stage_entry | The (job_id, path) pair identifies an entry. entry_json includes the ordered block list. |
| verify_input, verify_result, verify_checkpoint | Distinct blocks, per-block results and a fingerprint of the input set for restart. |
| BATCH_* | Standard Spring Batch schema for restartable verification with versioned migrations. |

### States and locking

```text
QUEUED -> RUNNING -> COMMITTING -> SUCCEEDED | PARTIAL
RUNNING -> FAILED | CANCELLED | INTERRUPTED
COMMITTING -> RECOVERING -> SUCCEEDED | PARTIAL | INTERRUPTED
Snapshot health: UNCHECKED | VERIFIED | DAMAGED | UNREADABLE
```

The process holds an exclusive FileLock for the entire open session. A second process cannot open the vault. Never remove the lock file to force access. An internal lock serializes vault jobs. H2 uses file mode with AUTO_SERVER disabled, Flyway, ddl-auto=validate and WRITE_DELAY=0. Jobs store an idempotency key and payload digest. A different payload under the same key returns 409.

### Startup and import reconciliation

After unlocking and acquiring exclusive access, check the configuration, authenticate final manifests and validate references. Mark missing data as damaged. Rebuild the index in a transaction without deleting backup files. Jobs interrupted before publication become INTERRUPTED. A retry scans again and reuses stored blobs. After publication, recover state from the manifest. Remove abandoned staging data only for known inactive jobs. A fresh H2 catalog starts with no job history.

## Restoring, comparing and verifying

### Restore to a new destination

- Select a snapshot and files or a subtree. Choose a new path outside all sources and the vault. Preview file and byte counts. Reject collisions, including case conflicts on Windows, absolute entry paths, .. segments, drive and UNC paths, reserved names, trailing dots or spaces and destination links. Version 1 has no in-place restore.

- Check the manifest and paths before writing. Create a private sibling staging directory on the destination file system. Check containment again. The local parent must remain under the user's control. Hostile concurrent directory moves are outside the threat model.

- Read blocks in order. Authenticate each block, enforce decompression limits and verify its ID and length. Stream output while computing SHA-256. Check the final size and hash. Restore empty directories and report any failure to apply modification times.

- After every selected file passes verification, publish the staging directory to a new name using ATOMIC_MOVE. Refuse the restore if atomic directory moves are unavailable. On failure, leave the destination untouched and clean only the staging area created for this operation.

### Snapshot comparison

Merge entries sorted by relativePath. Report ADDED, REMOVED, MODIFIED_CONTENT for different hashes, METADATA_ONLY or UNCHANGED. Matching hashes alone cannot identify renames. Use UNKNOWN for a path missing from an area affected by a PARTIAL scan. Compare only validated data.

### Full verification with Spring Batch

Page through a fixed set of distinct referenced blocks. The processor calls readVerified. The writer stores results idempotently in batches of 100. A second pass recomputes file hashes in memory. H2 JobRepository and checkpoints allow a restart only when the manifests and input digest match. Otherwise start a new check. Disable automatic startup and reconcile interrupted batch state explicitly. A bad block marks every dependent snapshot DAMAGED. Also test actual restores.

## Retention, garbage collection and scheduling

### Retention policy

Keep the newest 10 COMPLETE snapshots per plan by default and always retain at least one if available. Optionally add the latest complete snapshot for each of the last seven UTC days and four ISO weeks. Pinned snapshots cannot expire. PARTIAL snapshots require explicit removal. H2 stores pins locally. A fresh import protects snapshots pending review. Deletion requires confirmation.

### Expiration and mark-and-sweep collection

- Preview expiration with eligible IDs, rule details and a digest of the current set. Bind a single-use token to the plan, IDs and digest for ten minutes. Recompute the set before execution and reject stale approvals.

- Move a retired manifest to trash by atomic rename on the same volume. Its blocks remain until collection. Recovery is possible while all blocks exist. After a crash the file system identifies the active manifests.

- Preview cleanup under the exclusive lock. Authenticate every active manifest and mark distinct referenced IDs in H2. Stop before deletion if any manifest is corrupt, reference is missing or scan is incomplete. Estimate physical bytes and report staging separately.

- Recompute the mark set under lock. Sweep only correctly named, unmarked objects within the vault layout. Skip links. Preview all trash entries that would become unrecoverable and invalidate them durably before sweeping. Recover any snapshot that must be kept before cleanup. Record progress. After a crash, mark from scratch and repeat safely. Never delete source data.

### Scheduling and WatchService

Spring Scheduling checks due_at in UTC. Coalesce overdue backups and allow one active job. Avoid duplicate work on restart. Report missed or locked plans and run each overdue plan once after unlocking. WatchService supplies hints. OVERFLOW triggers a rescan. Scheduled full scans remain authoritative. Detection can be delayed and the application must be running to back up files.

## REST API, user interface and local security

| Endpoint /api/v1 | Contract |
| --- | --- |
| POST /vault/init · /vault/open | Validate the directory and receive the password in the body. Initialize an empty directory or import an existing vault without rewriting it. |
| POST /vault/lock, /vault/unlock | Reject locking during active jobs. Keep passwords out of logs and responses. |
| GET/POST /plans, PATCH /plans/{id} | Manage plans with root validation and optimistic locking. Deleting a plan preserves its snapshots. |
| POST /plans/{id}/backups | Require Idempotency-Key. Return 202 and jobId, or 409 when locked or busy. |
| GET /jobs/{id}, POST /jobs/{id}/cancel | Return state, phase, counters and safe errors. Support cooperative cancellation. |
| GET /jobs/{id}/events | Stream SSE with increasing IDs per process. Recover current state through REST after disconnects. |
| GET /snapshots, /snapshots/{id}/entries | Filter and page by cursor with limits of 1–100. Require an unlocked vault. |
| GET /snapshots/diff?from=&to= | Page differences and mark incomplete or unknown results explicitly. |
| POST /restores/preview · /restores, POST /verifications | Preview before restoring. Provide a snapshotId and destination. Verification returns 202. |
| POST /retention/preview, /retention/apply, /gc/preview, /gc/apply | Bind confirmation to a digest, revalidate and audit changes. |

The UI uses HTTP on 127.0.0.1. Spring Security checks the address, Host and Origin. The one-time code in the Java console establishes an HttpOnly, SameSite Strict session. Changes require CSRF protection. The API validates input and limits login attempts. The H2 console is disabled. After login, OpenAPI is available at /api/v1/openapi. The engine validates file paths independently.

### Screens

Spring Boot serves the React UI from the JAR. Sign in, unlock the vault and use Dashboard, Plans, Activity, Snapshots, Restore, Maintenance and Settings to track or cancel jobs, compare versions, preview restores, verify storage, clean up and review the audit log.

## Test data, safeguards and validation

Tests use temporary directories and a separate H2 catalog. The command java lab/Demo.java creates a fresh directory with UTF-8 text, a duplicate, an empty file, an empty directory, binary data and reference SHA-256 hashes. Benchmarks generate their own 100 MiB and 1 GiB datasets. All scenarios use synthetic data.

| Test case | Expected result |
| --- | --- |
| T01 Chunker | Exact round trip, identical boundaries across buffer sizes, golden vectors and size limits except for a short final block. |
| T02 Dedup/CDC | Identical files reuse block IDs without new blobs. Measure reuse after insertion against fixed blocks. |
| T03 Restore | Check the tree and SHA-256 independently. Include selection, empty files and rejection of an existing destination. |
| T04 Crypto | Reject a wrong password, modified blob, swapped manifest, invalid header, incorrect ID or length. |
| T05 File system | Handle access denial, changed files, links, junctions, traversal, case conflicts and full disks without out-of-scope reads or deletion. |
| T06 Crash | Stop after temporary writes, blob renames, around manifest commit, before index updates and during collection. Restart, verify and restore. |
| T07 Concurrency | Test identical blocks in two files, two vault instances, duplicate requests, cancellation and resource limits. |
| T08 Catalog | Remove the test H2 catalog and import the vault. Restore snapshots. Invalid manifests must block collection. |
| T09 Retention | Test pins, last complete snapshot, trash, stale previews and shared blocks. Restore after cleanup and interrupted sweeps. |
| T10 API / UI | Check authentication, CSRF, Host, Origin, invalid paths, idempotency and SSE reconnection. Run backup, diff, restore and verification in a browser. |
| T11 Source build | Maven Wrapper compiles and tests the project. Playwright launches the JAR and checks the SHA-256 of a selectively restored file. |

The recovery test stops child JVMs at ten checkpoints and restores committed data. An injected write failure simulates disk exhaustion. Testing with an actual full volume remains separate.

## Benchmarks, demonstration and performance criteria

### Reproducible experiments

| Experiment | Protocol and metrics |
| --- | --- |
| B1 · Dedupe | Test 100 MiB, 1 GiB and optionally 5 GiB. Take four snapshots covering the original, unchanged data, a local edit and a leading insertion. Compare full copies, 256 KiB fixed blocks and CDC. Use matching inputs and codecs. Restore each version. |
| B2 · Concurrency | Use 1, 2 and 4 workers on mixed data. Report MiB/s, elapsed time, peak heap and RSS, CPU, blocks written, I/O and cache conditions. |
| B3 · Restore | Restore the whole snapshot and a selection of 100 files. Report elapsed time and MiB/s. Every hash must match. |
| B4 · Crash and GC | Document ten forced stops, recovered commits, orphan bytes before and after pruning, and restored hashes. |
| B5 · JMH | Feed identical bytes to fixed and CDC chunkers. Record warm-up, forks and throughput separately from end-to-end runs. |

Record hardware, OS, JVM, heap limit, file system, codec, revision, seed, dataset size and composition. Use at least one warm-up and five measurements per configuration. Report median and range. Reserve p95 for adequate samples. Identify encryption overhead when comparing raw copies with encrypted and compressed runs.

### Metrics

logicalBytes sums FILE sizes across active snapshots. physicalBytes counts each referenced blob once, plus active manifests and configuration. Report total disk use, trash and orphans separately. Savings equal 1 − physicalBytes / logicalBytes, can be negative and are undefined at zero logical size. Reuse divides pre-existing plaintext bytes by all plaintext processed. Throughput divides bytes read by elapsed time. Report verification time separately.

Acceptance targets for the test machine include identical restored files, zero new blobs on an unchanged run, fewer new bytes with CDC after insertion, no lost committed references after a process crash and a 1 GiB backup and restore with -Xmx512m. These targets depend on the workload and environment.

### Local demonstration

Take two snapshots of the Demo.java directory. Compare them, restore the original report and check its SHA-256 against the reference. Review the CDC measurements and recovery test. Leave fault injection to automated tests in isolated directories.

## Milestones and acceptance criteria

| Milestone | Checks | Deliverables and acceptance criteria |
| --- | --- | --- |
| M0 · Foundation | Build | Maven modules, Java 21, Spring Boot, H2, Flyway and React. Check locking, atomic moves, encryption and Zstandard. |
| M1 · Vertical slice | SHA | Encrypted vault, fixed chunks, SHA/HMAC, scanner, manifest, manual backup, restore, H2 and authentication. Restore two snapshots with matching hashes. Reject incorrect passwords. |
| M2 · Core features | T01–05 | CDC, Zstd, bounded workers, comparison, browsing, selection, cancellation and UI. Check golden vectors, deduplication, the 1 GiB workload under a 512 MiB heap limit and partial results. |
| M3 · Reliability | T06–09 | Commit recovery, H2 import, Spring Batch, retention and collection. Force real process exits, restore after cleanup and block pruning on corrupt manifests. |
| M4 · API and UI | T10 | REST controllers, validation, scheduling, SSE progress, authentication, auditing and Java recovery. Test resumption after unlock. |
| M5 · Portfolio | T11 | Clean build, browser test against the JVM, JMH results and FIXED versus CDC. Document limits and reproduction steps. |

TEST_MATRIX.md records the actual results, platform and limitations. The milestones define checks against the implementation. Time spent implementing a feature is outside the acceptance criteria.

### Architecture decisions

docs/ADRs.md explains the rebuildable catalog, atomic publication, CDC, key derivation, new restore destinations, bounded concurrency, Spring Batch verification and local authentication.

### Possible extensions

Remote storage, multiple vaults, VSS snapshots and metadata-based read optimizations each introduce distinct costs and risks. Each requires separate experiments and tests.

## Running from source and presenting the project

### Starting the application

```text
# PowerShell from the project root with JDK 21 and Node.js 24
.\mvnw.cmd clean verify
java -Xmx512m -jar backup-app/target/local-backup.jar
# Open http://127.0.0.1:8787/ in a browser
# Core tests only, without the UI or Node.js
.\mvnw.cmd -pl backup-core test
# On Linux replace the Windows wrapper command with bash ./mvnw
```

In IntelliJ IDEA, import the root pom.xml and select JDK 21. After the first build, run dev.localvault.app.Application with the backup-app module resources. Maven builds the UI with npm ci and npm run build. The Java console prints the access code.

### Review checklist

README.md covers architecture, startup and a step-by-step demonstration. GitHub Actions defines Java, TypeScript and Playwright checks on Windows and Ubuntu. Local results apply to the tested platform. Keep sources, tests and measurements in version control. Exclude local tools, build output, recordings, raw logs, catalogs and test data.
