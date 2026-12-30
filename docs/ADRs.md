# Architecture decision records

## ADR-01 · Local process and rebuildable catalog

One Spring process serves the React assets and the API. The Java NIO engine and cryptographic operations live in `backup-core`. H2 runs in file mode with `WRITE_DELAY=0`, Flyway migrations and Hibernate schema validation. Spring Data JPA manages plan configuration. JDBC handles indexes and job state. Losing the catalog loses local settings, pins and audit records. Import protects all unknown snapshots by default.

## ADR-02 · Publication

A snapshot becomes visible when an atomic move publishes its authenticated manifest under `snapshots`. The engine stages each temporary block beside its final path and the encrypted manifest under `staging/<job-id>` on the same file system. For both, it calls `force(true)`, closes the channel and authenticates the object before publication. Failed writes can leave orphan blocks. The cleanup preview identifies reclaimable objects. The operation stops if `ATOMIC_MOVE` is unavailable.

## ADR-03 · Chunking

The default CDC profile uses Gear with a 64 KiB minimum, 1 MiB maximum and 18-bit mask. The API and benchmarks also support a 256 KiB FIXED profile. The profile is fixed at creation. A snapshot holds at most 100,000 entries and 64 MiB of JSON Lines. Each entry is limited to 8 MiB and 65,000 block references.

## ADR-04 · Key management

PBKDF2-HMAC-SHA256 uses 600,000 iterations to derive the key that wraps the master key. Bouncy Castle HKDF-SHA256 separates content identification from per-object encryption. AES-256-GCM authenticates both the header and payload. The engine keeps Zstandard level 3 output when compression saves at least 32 bytes. See the [threat model](../SECURITY.md).

## ADR-05 · Restore

The user chooses a new directory. Relative paths follow portable naming rules, including Windows reserved names. The application rejects reparse points using `GetFileAttributes` through JNA. It stages the result in a sibling directory and publishes it atomically after checking lengths and SHA-256. The user must control the destination's parent throughout the operation.

## ADR-06 · Concurrency and maintenance

A `FileLock` covers the open session. `Jobs` serializes vault operations. The executor has 1–4 workers, a queue of 16 tasks and a semaphore to limit simultaneous reads. Each `stage_entry` row stores a file with its ordered JSON block list, making staging atomic per file. Recovery rebuilds indexes from manifests. Collection marks live blocks in the rebuildable `gc_live` table. Each approval works once and expires in ten minutes.

## ADR-07 · Verification

Spring Batch reads a sorted set of distinct block IDs in pages of 100. A checkpoint fingerprints the manifests and the list. A new request for the same set can resume interrupted work. The second pass recomputes hashes for all selected files. The Java engine handles the backup pipeline.

## ADR-08 · Building from source and signing in locally

Maven Wrapper compiles Java and runs `npm ci` and `npm run build` to package the React assets. Start the JVM application through `Application.main` or `java -jar`. Core tests require only JDK 21 and Maven Wrapper. The generator in `lab/Demo.java` uses the Java standard library.

The one-time console code starts an HttpOnly, SameSite Strict session. The vault has a separate password. The API validates Host, Origin, the local address and CSRF tokens. The default listener is `127.0.0.1:8787`.

## ADR-09 · API organization

`PlanController`, `VaultController`, `JobController`, `SnapshotController` and `MaintenanceController` group operations by resource. `Security` handles sessions. `PlanService` validates sources, exclusions, intervals and plan versions. The `Plan` entity uses `@Version` to detect concurrent updates. A stale edit receives HTTP 409.

The API uses explicit Java response types for plan creation, job submission, pagination and cleanup previews. `ApiErrors` centralizes error responses. Lists read through JDBC retain the column names expected by the UI.

## ADR-10 · Rebuilding and browsing the catalog

On unlock, the application authenticates one manifest at a time and checks for referenced blocks outside the publication transaction. It builds replacement indexes in `pending_*` tables. A single transaction replaces the visible indexes and reconciles interrupted jobs. If it fails, the old index remains visible. The next rebuild clears the work tables before use. H2 needs space for both sets of indexes during the rebuild.

`BatchStage` flushes at 100 rows or 524,288 JSON characters. An oversized row is written individually. Binary path keys preserve the manifest's UTF-8 ordering. Opaque entry and comparison cursors encode the last returned key. Queries read at most one extra row to detect the next page. Comparison checks error paths separately to report `UNKNOWN`.

For each page, the application computes SHA-256 over the encrypted manifest stream and compares it with the digest saved at indexing. A mismatch blocks the read. Restore and verification authenticate the manifest directly from the vault.

## ADR-11 · Lost file system events

On `OVERFLOW`, the scheduler advances the affected plan's next due time to the present and saves it in H2. Already overdue plans keep their deadline. The first cycle with an unlocked vault and no active job runs a single full scan. Ordinary changes appear in the audit log and leave the chosen interval unchanged.
