# Local Vault format v1

All binary integers are big-endian. The engine writes a temporary file, flushes it to storage, verifies it and moves it atomically on the same file system. The JSON configuration is limited to 8 KiB. It records magic `LOCALVAULT`, version 1, a UUID, a CDC or FIXED profile, 600,000 iterations, salt (32 bytes), nonce (12 bytes) and wrapped key (48 bytes). Binary JSON fields use Base64. The associated data for wrapping the master key is the UTF-8 string `magic/version/id/profile/iterations/saltBase64`. SecureRandom generates the 32-byte master key.

- `vault.lock` holds the exclusive session lock.
- `blobs/ab/cd/abcdef….blob` contains an ID with 64 lowercase hexadecimal digits. The ID is HMAC-SHA256 over uncompressed data. HKDF-SHA256 derives the HMAC key with `id/UUID` as the info field and the default salt.
- `staging/<job-id>/<snapshot-id>.manifest.tmp` holds the encrypted manifest until publication. Temporary block files sit beside their final destinations.
- `snapshots/UUID.manifest` contains encrypted UTF-8 JSON Lines. Each record has `type` and `value` fields. The sequence is header, entries, errors and footer. Entries follow lexicographic UTF-8 byte order. Each records a path, type, size, mtime in milliseconds, SHA-256 and ordered blocks. Snapshots with errors are `PARTIAL`. The header's `errorSummary` counts records by `reasonCode`. A complete snapshot has an empty summary `{}`. The reader validates these counts against individual `error` records.
- `trash/UUID.manifest` permits recovery before cleanup. The `.pruned` suffix disables recovery before the first block deletion. H2 holds the original file entries for the operation.

## Compatibility

Early v1 manifests omit `errorSummary`. After authentication, the current reader calculates the missing summary in memory and leaves the original file intact. An explicit `null` or inconsistent summary invalidates the manifest. Use the current reader for new snapshots.

## Authenticated header and payload

| Field | Bytes | Value |
| --- | ---: | --- |
| Magic | 4 | 4c564531 |
| Version, type | 1 + 1 | Version 1, then 1 for a block or 2 for a manifest |
| ASCII ID | 64 or 36 | Hexadecimal HMAC or canonical UUID |
| Codec | 1 | 0 for RAW, 1 for Zstd level 3 |
| Original length, ciphertext length | 4 + 4 | The latter includes the tag |
| Salt, nonce | 32 + 12 | Fresh random values per write |
| AES-256-GCM payload | Variable | Ciphertext and a 16-byte tag |

HKDF-SHA256 takes the master key, object salt and UTF-8 info string `blob/UUID/ID` or `manifest/UUID/ID`. The associated data covers all fields before the payload. Decompressed blocks are limited to 1 MiB. A RAW manifest holds at most 64 MiB with 100,000 entries and 8 MiB per line. The reader validates the UUID, structure, lengths, types and totals.

## Gear

The table contains 256 unsigned 64-bit values. Starting at `0x4c564531`, each step adds `0x9e3779b97f4a7c15` and applies the SplitMix64 mixer in Chunker.java. Arithmetic wraps modulo 2^64. For each byte x, compute `h = (h << 1) + GEAR[x]`. Close the block at 1 MiB or from 64 KiB onward when the low 18 bits are zero. Reset h to zero for the next block. The published table is in gear-v1.txt. EngineTest contains the regression vector.
