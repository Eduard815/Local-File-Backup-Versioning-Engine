# Local benchmarks

The comparative series and JMH ran on December 12–13, 2026, before the manifest publication changes. The December 14 checks appear separately. The machine ran Windows 11 x64 on NTFS with an Intel Core i7-13620H, Microsoft OpenJDK 21.0.13 and a 512 MiB heap limit. These measurements came from local sources before Git tracking. Other tasks were running and the file system cache stayed enabled. Results describe this environment.

## 100 MiB workload

Seed 20261210 generates a random 104,857,600-byte binary file, 100 UTF-8 text files, an empty file and an empty directory. Each configuration has one warm-up (run 0) and five measured runs. Two-worker runs cover the initial copy, an unchanged version, an eight-byte edit in the middle and a one-byte insertion at the start. Both profiles use the same encryption and Zstandard policy. The one- and four-worker configurations measure initial CDC backups.

All 60 rows in the [raw results](docs/evidence/100m.csv) passed full-tree comparison against independent hashes, selective restore of 100 files and engine verification. The table excludes ten warm-up rows. Times are medians in seconds. Throughput divides bytes read by backup duration, with the observed range in parentheses. Raw copy measures file transfer. Backup includes hashing, encrypted storage and verification before commit. The benchmark stages entries in memory and excludes H2 and HTTP.

| Profile | Workers | Revision | New blocks | Raw copy | Backup | Restore | Select 100 | Verify | MiB/s |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| FIXED | 2 | initial | 500 | 0.08 | 7.76 | 0.83 | 0.19 | 0.69 | 12.90 (8.91–13.50) |
| FIXED | 2 | unchanged | 0 | 0.08 | 1.94 | 0.90 | 0.18 | 0.72 | 51.75 (42.41–61.71) |
| FIXED | 2 | edit | 1 | 0.09 | 1.74 | 0.81 | 0.18 | 0.72 | 57.42 (52.14–59.87) |
| FIXED | 2 | insertion | 401 | 0.09 | 7.57 | 0.81 | 0.20 | 0.75 | 13.23 (7.11–13.38) |
| CDC | 1 | initial | 400 | 0.08 | 7.63 | 0.71 | 0.18 | 0.61 | 13.13 (13.01–14.27) |
| CDC | 2 | initial | 400 | 0.10 | 6.05 | 0.73 | 0.18 | 0.56 | 16.55 (7.97–18.81) |
| CDC | 2 | unchanged | 0 | 0.10 | 1.62 | 0.77 | 0.19 | 0.60 | 61.94 (60.13–67.64) |
| CDC | 2 | edit | 1 | 0.08 | 1.63 | 0.78 | 0.20 | 0.58 | 61.62 (54.20–66.21) |
| CDC | 2 | insertion | 1 | 0.08 | 1.62 | 0.73 | 0.17 | 0.59 | 61.77 (53.48–66.12) |
| CDC | 4 | initial | 400 | 0.09 | 6.19 | 0.72 | 0.19 | 0.60 | 16.17 (13.36–17.14) |

After insertion, CDC reused 104,873,002 of 105,009,921 bytes. FIXED reused 152,320 bytes. Unchanged versions wrote zero new blocks. The cpuBackupSec column records CPU time for each backup.

## 1 GiB workload

The same protocol used 1,073,741,824 random binary bytes and 152,320 bytes of text. All 60 full restores and 60 selections of 100 files passed verification. The table excludes warm-ups. Times are in seconds. The final column shows median throughput and the observed range. [1 GiB results](docs/evidence/1g-series.csv)

| Profile | Workers | Revision | New blocks | Raw copy | Backup | Restore | Select 100 | Verify | MiB/s |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| FIXED | 2 | initial | 4196 | 7.61 | 53.84 | 2.66 | 0.04 | 2.38 | 19.02 (18.82–19.23) |
| FIXED | 2 | unchanged | 0 | 9.29 | 6.78 | 2.65 | 0.04 | 2.38 | 151.11 (108.97–151.48) |
| FIXED | 2 | edit | 1 | 2.02 | 6.78 | 5.90 | 0.04 | 2.37 | 151.07 (150.76–151.72) |
| FIXED | 2 | insertion | 4097 | 8.03 | 53.99 | 5.81 | 0.04 | 2.36 | 18.97 (18.96–19.26) |
| CDC | 1 | initial | 3317 | 8.49 | 44.40 | 6.04 | 0.04 | 2.24 | 23.07 (22.79–23.18) |
| CDC | 2 | initial | 3317 | 10.17 | 44.95 | 5.80 | 0.04 | 2.25 | 22.78 (22.70–23.17) |
| CDC | 2 | unchanged | 0 | 5.53 | 6.96 | 2.54 | 0.04 | 2.27 | 147.24 (146.42–148.36) |
| CDC | 2 | edit | 1 | 7.17 | 6.95 | 2.54 | 0.04 | 2.25 | 147.28 (122.58–148.63) |
| CDC | 2 | insertion | 1 | 8.09 | 6.98 | 2.52 | 0.04 | 2.25 | 146.79 (109.12–147.26) |
| CDC | 4 | initial | 3317 | 11.13 | 44.14 | 5.55 | 0.04 | 2.24 | 23.20 (21.64–23.76) |

After the one-byte insertion, CDC reused 1,073,757,226 bytes and wrote one block. FIXED reused 152,320 bytes and wrote 4,097 blocks. Across five runs, median backup time for the insertion was 6.98 seconds for CDC and 53.99 seconds for FIXED. Compressed inputs or larger rewrites may exhibit different reuse patterns.

Under a 512 MiB heap limit, the largest samples during backup were 305.05 MiB of heap and 433.05 MiB of resident memory. The [full series](docs/evidence/1g-series.csv) ran on the project volume. Disk speed and the system cache affect the results.

## Memory and concurrency

To isolate worker count from incremental changes, the initial 100 MiB CDC backup ran with 1, 2 and 4 workers. Each configuration had one warm-up and five measured runs. All 18 restores passed hash comparison. The table reports medians after warm-up. Measurements sampled JVM heap and the Windows working set every 25 ms during backup and at both endpoints. Actual peaks between samples may be higher. A single JVM processed successive configurations. [Memory and CPU data](docs/evidence/workers.csv)

| Workers | Backup (s) | CPU (s) | MiB/s | Peak heap (MiB) | Peak resident (MiB) |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 6.82 | 0.58 | 14.69 | 290.07 | 380.23 |
| 2 | 5.31 | 0.69 | 18.84 | 302.16 | 390.53 |
| 4 | 5.37 | 0.52 | 18.65 | 315.11 | 406.71 |

## Microbenchmark

JMH 1.37 used one fork, one thread, one second of warm-up and five one-second measurements on a 1 MiB stream with seed 27. FIXED reached a median of 1,135.13 operations/s (1,131.61–1,458.79) and CDC reached 851.53 operations/s (822.11–858.39). This measures chunking and buffer allocation. [JMH results](docs/evidence/jmh.json)

## Engine regression checks on December 14, 2026

[Two CDC checks](docs/evidence/engine-smoke-2026-12-14.csv) with two workers covered the first backup, full restore, selection of 100 files and data integrity. Each dataset ran once while other tests were active. The comparative medians exclude these regression checks.

| Generated binary | New blocks | Backup | Full restore | Select 100 | Verify | Comparison |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| 100 MiB | 400 | 20.6022 s | 1.5738 s | 0.3414 s | 0.8348 s | OK |
| 1 GiB | 3317 | 94.4366 s | 10.2640 s | 0.1762 s | 4.8562 s | OK |

## Reproducing the runs

Run these commands from the project root after the [Maven build](README.md). The full benchmark series runs separately from routine Java tests. The English fixtures retain the original binary seed and text byte counts. Their filenames and text differ from the historical inputs, so use the archived data for the exact figures above.

```text
java -Xmx512m -jar backup-bench/target/bench.jar -rf json -rff jmh.json
java -Xmx512m -cp backup-bench/target/bench.jar dev.localvault.bench.Scenario 100 5
java -Xmx512m -cp backup-bench/target/bench.jar dev.localvault.bench.Scenario 100 5 workers
java -Xmx512m -cp backup-bench/target/bench.jar dev.localvault.bench.Scenario 100 1 smoke
java -Xmx512m -cp backup-bench/target/bench.jar dev.localvault.bench.Scenario 1024 1 smoke
java -Xmx512m -cp backup-bench/target/bench.jar dev.localvault.bench.Scenario 1024 5
```

The crash test in EngineTest.crashBeforeAndAfterPublication launches ten child JVMs. Each calls Runtime.halt at a specific write or deletion checkpoint. The parent reopens the vault and reads and restores every committed manifest. The test stops at temporary writes, validation, rename and directory synchronization for both blocks and manifests, then immediately before and after the first orphan deletion.

Interrupting cleanup before the first deletion left 687 orphan bytes. Stopping after the first deletion left 458. Resuming reduced both to zero and all three committed versions passed restore and verification. [Results for all ten interruptions](docs/evidence/crash-recovery.csv)
