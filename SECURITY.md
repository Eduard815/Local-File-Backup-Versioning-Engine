# Security and recovery

The vault encrypts blocks and manifests. Anyone with access to the directory can still observe object sizes, file timestamps and repeated use of blocks. AES-GCM authentication depends on the secrecy of the password and the integrity of the local process. Losing the password makes the data unrecoverable. Keep a safe copy of the password separate from the computer.

H2 stores paths, hashes and job metadata in plaintext. Restrict the application data directory to your local account. Enter passwords through the form or interactive console. The session code works once. Keep the startup log private. After restarting, unlock the vault manually.

Remaining risks include malware running under the same OS account, deletion of the entire vault, rollback to an older copy and drive failure. A backup on the same drive is lost with the drive. The storage format is educational and has not undergone an independent cryptographic audit. Keep an independent copy of critical files.

When reporting a problem, include the application version and a minimal example using synthetic data. Omit passwords, access codes, the original catalog and personal paths.
