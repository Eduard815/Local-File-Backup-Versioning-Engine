# Operation and recovery

## Startup and session

Follow the [build instructions](../README.md) with JDK 21. Start the application from `Application.main` or run `java -jar backup-app/target/local-backup.jar`. Open the URL printed in the console, normally http://127.0.0.1:8787/. Use the one-time access code printed at startup. The next screen requests the vault password to unlock its key. If the session expires, look for a fresh code in the console. To change the port, set `VAULT_PORT` before launch.

## Standard restore

1. Open **Snapshots** and select a version. Check for COMPLETE or PARTIAL. Inspect the error list on a partial snapshot.
2. Select a file or subdirectory. Leaving the selection empty restores the entire snapshot. The restored files keep their relative paths.
3. Choose a new destination under an existing local directory. Check available space, file count and logical size in the preview.
4. Confirm and follow the job in **Activity**. On success, the final directory becomes visible. Check the audit log for mtime warnings.
5. For an independent check, run `Get-FileHash -Algorithm SHA256 -LiteralPath 'path-to-file'` on each copy in PowerShell.

## Recovery without the original catalog

Stop the instance holding `vault.lock`. Preserve the existing catalog for diagnosis. Set `VAULT_DATA` to a fresh directory and start the application. Select **Existing vault**, enter the directory containing `config.json` and supply the password. Import authenticates manifests, checks for blocks and rebuilds the catalog. Imported snapshots are pinned. Run a full verification, restore a sample of files and review the local settings and plans.

The recovery CLI prompts for the password interactively. `import` builds an inventory in memory and prints the manifests. `check` recalculates hashes. `restore` reads the vault directly. Use the local UI to rebuild a persistent H2 catalog.

```powershell
java -jar backup-app/target/local-backup.jar import 'D:\Demo\vault'
java -jar backup-app/target/local-backup.jar check 'D:\Demo\vault'
java -jar backup-app/target/local-backup.jar restore 'D:\Demo\vault' SNAPSHOT_UUID 'D:\Demo\restored' 'report.txt'
```

Replace SNAPSHOT_UUID with the ID from import. Omit the last argument to restore the full snapshot. The CLI knows the manifest's source and the vault path. Keep the destination separate from other sources and the catalog as well.

## Low disk space or interrupted operations

When storage fills up, stop starting new jobs and free space outside the vault. After an interruption, unlock the vault again. An authenticated final manifest identifies a committed snapshot. Jobs interrupted before commit become INTERRUPTED. A retry rereads the source and can reuse existing blocks. A new request for the same manifest set can resume verification. A changed digest starts a fresh verification.

On reopening, the application removes the candidate manifest under `staging/<job-id>` only when the catalog links the inactive job and snapshot to this vault. It preserves unknown files. A fresh catalog has no job history.

A forced exit can leave `.publish-*.tmp` files and `.restore-*` directories. Check their origin and any active processes before cleanup. Keep `vault.lock`. The OS releases the lock when the process exits.

## Corruption

If an entry or comparison page reports a stale index, lock and reopen the vault to revalidate the manifests. Stop maintenance on DAMAGED or UNREADABLE. Preserve a copy of the affected vault. Run verification and try selectively restoring intact files to a new directory. Recover missing or damaged blocks from an independent copy of the same vault. If `config.json` is lost, you need the original configuration that wraps the master key.

## Retention, trash and cleanup

The policy keeps the latest ten complete snapshots by default and always retains at least the last complete snapshot when one exists. Calendar retention adds the latest complete snapshot for each of the past seven UTC days and four ISO weeks. Pinned snapshots cannot expire. Under **Snapshots**, you can explicitly select an unpinned partial snapshot to move to trash.

In **Maintenance**, preview expiration, review the IDs and confirm the move to trash. A retired manifest remains recoverable before cleanup while all required blocks are valid. Preview cleanup separately. Review the blocks to be removed and the snapshots that will become unrecoverable before confirming. Approval expires in ten minutes. After an interruption, reopen the vault and request a new preview. The engine recomputes the live set before deleting orphans.
