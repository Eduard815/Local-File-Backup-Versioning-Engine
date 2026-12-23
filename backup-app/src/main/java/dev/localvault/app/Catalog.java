package dev.localvault.app;

import dev.localvault.core.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class Catalog {
  final JdbcTemplate db;
  final TransactionTemplate tx;

  Catalog(JdbcTemplate db, TransactionTemplate tx) {
    this.db = db;
    this.tx = tx;
  }

  private static final com.fasterxml.jackson.databind.ObjectMapper HTTP_JSON =
      new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();

  static String json(Object o) {
    try {
      return HTTP_JSON.writeValueAsString(o);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  long count(String sql, Object... args) {
    return db.queryForObject(sql, Long.class, args);
  }

  List<Map<String, Object>> rows(String sql, Object... args) {
    return db.query(
        sql,
        (rs, n) -> {
          var row = new LinkedHashMap<String, Object>();
          for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
            Object v = rs.getObject(i);
            row.put(
                rs.getMetaData().getColumnLabel(i).toLowerCase(Locale.ROOT),
                v instanceof java.sql.Clob ? rs.getString(i) : v);
          }
          return row;
        },
        args);
  }

  void audit(String action, String details) {
    db.update("insert into audit_event(action,details) values(?,?)", action, details);
  }

  String setting(String name) {
    return db.query(
        "select val from setting where name=?", r -> r.next() ? r.getString(1) : null, name);
  }

  void setting(String name, String val) {
    db.update("merge into setting(name,val) key(name) values(?,?)", name, val);
  }

  Maintenance.MarkSet gcMarks() {
    return new Maintenance.MarkSet() {
      public void reset() {
        db.update("delete from gc_live");
      }

      public boolean contains(String id) {
        return count("select count(*) from gc_live where id=?", id) > 0;
      }

      public boolean add(String id) {
        if (contains(id)) return false;
        db.update("insert into gc_live values(?)", id);
        return true;
      }
    };
  }

  Engine.Stage stage(UUID job) {
    return new BatchStage(job, this);
  }

  private enum Tables {
    LIVE("snapshot_index", "entry_index", "issue_index"),
    PENDING("pending_snapshot", "pending_entry", "pending_issue");
    final String snapshots, entries, issues;

    Tables(String snapshots, String entries, String issues) {
      this.snapshots = snapshots;
      this.entries = entries;
      this.issues = issues;
    }
  }

  void index(Vault.IndexedManifest indexed, boolean pinned, String health) {
    tx.executeWithoutResult(status -> insert(Tables.LIVE, indexed, pinned, health));
  }

  private void insert(Tables tables, Vault.IndexedManifest indexed, boolean pinned, String health) {
    var m = indexed.manifest();
    var h = m.header();
    UUID id = h.snapshotId();
    db.update(
        "insert into "
            + tables.snapshots
            + "(id,plan_id,created_at,completeness,health,logical_bytes,file_count,label,pinned,format_version,manifest_name,manifest_hash)"
            + " values(?,?,?,?,?,?,?,?,?,?,?,?)",
        id,
        h.planId(),
        java.time.OffsetDateTime.parse(h.createdAt()),
        h.completeness(),
        health,
        m.footer().logicalBytes(),
        m.footer().fileCount(),
        h.sourceLabel(),
        pinned,
        h.formatVersion(),
        id + ".manifest",
        indexed.digest());
    db.batchUpdate(
        "insert into "
            + tables.entries
            + "(snapshot_id,relative_path,kind,size_bytes,modified_at,sha256,path_key,chunks_json)"
            + " values(?,?,?,?,?,?,?,?)",
        m.entries(),
        100,
        (ps, e) -> {
          ps.setObject(1, id);
          ps.setString(2, e.relativePath());
          ps.setString(3, e.kind());
          ps.setLong(4, e.sizeBytes());
          ps.setLong(5, e.modifiedAt());
          ps.setString(6, e.fileSha256());
          ps.setBytes(7, e.relativePath().getBytes(java.nio.charset.StandardCharsets.UTF_8));
          ps.setString(8, e.chunks().isEmpty() ? null : json(e.chunks()));
        });
    db.batchUpdate(
        "insert into "
            + tables.issues
            + "(snapshot_id,ordinal_no,relative_path,reason_code,safe_message) values(?,?,?,?,?)",
        m.errors(),
        100,
        new org.springframework.jdbc.core.ParameterizedPreparedStatementSetter<Manifest.Issue>() {
          int ordinal;

          public void setValues(java.sql.PreparedStatement ps, Manifest.Issue issue)
              throws java.sql.SQLException {
            ps.setObject(1, id);
            ps.setInt(2, ordinal++);
            ps.setString(3, issue.relativePath());
            ps.setString(4, issue.reasonCode());
            ps.setString(5, issue.safeMessage());
          }
        });
  }

  private void clearPending() {
    db.update("delete from pending_entry");
    db.update("delete from pending_issue");
    db.update("delete from pending_snapshot");
  }

  // Read and authenticate one snapshot at a time outside the publication transaction.
  // The vault lock and idle queue guarantee that only this rebuild uses the work tables.
  void rebuild(Vault vault) throws IOException {
    var active = vault.list();
    clearPending();
    try {
      for (UUID id : active) {
        Vault.IndexedManifest indexed;
        try {
          indexed = vault.readForIndex(id);
        } catch (IOException badManifest) {
          db.update(
              "insert into pending_snapshot(id,health,pinned) values(?,'UNREADABLE',true)", id);
          continue;
        }
        boolean pinned =
            db.query(
                "select pinned from snapshot_index where id=?",
                rs -> !rs.next() || rs.getBoolean(1),
                id);
        boolean damaged =
            count("select count(*) from snapshot_index where id=? and health='DAMAGED'", id) > 0;
        outer:
        for (var entry : indexed.manifest().entries())
          for (var ref : entry.chunks())
            if (!Files.isRegularFile(vault.blobPath(ref.id()), LinkOption.NOFOLLOW_LINKS)) {
              damaged = true;
              break outer;
            }
        String health = damaged ? "DAMAGED" : "UNCHECKED";
        tx.executeWithoutResult(status -> insert(Tables.PENDING, indexed, pinned, health));
      }
      tx.executeWithoutResult(status -> publishIndex());
    } finally {
      clearPending();
    }
    // Never delete files belonging to an unidentified job or a different catalog.
    if (vault.id().toString().equals(setting("vault_id"))) {
      try (var dirs = Files.newDirectoryStream(PathsV1.safe(vault.root.resolve("staging")))) {
        for (Path dir : dirs) {
          String name = dir.getFileName().toString();
          if (!name.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) continue;
          UUID job = UUID.fromString(name);
          var ids =
              db.queryForList(
                  "select snapshot_id from job where id=? and kind='BACKUP' and snapshot_id is not"
                      + " null and state in"
                      + " ('INTERRUPTED','SUCCEEDED','PARTIAL','CANCELLED','FAILED')",
                  UUID.class,
                  job);
          if (!ids.isEmpty()) vault.discardPending(job, ids.getFirst());
        }
      }
    }
  }

  private void publishIndex() {
    db.update("delete from entry_index");
    db.update("delete from issue_index");
    db.update("delete from snapshot_index");
    db.update("insert into snapshot_index select * from pending_snapshot");
    db.update("insert into entry_index select * from pending_entry");
    db.update("insert into issue_index select * from pending_issue");
    for (String completeness : List.of("COMPLETE", "PARTIAL")) {
      String state = completeness.equals("COMPLETE") ? "SUCCEEDED" : "PARTIAL";
      db.update(
          """
update job set state=?,phase=?,updated_at=current_timestamp,version=version+1,error_code=null
where kind='BACKUP' and state in ('RUNNING','QUEUED','RECOVERING','INTERRUPTED','COMMITTING')
  and snapshot_id in (select id from snapshot_index where health<>'UNREADABLE' and completeness=?)
""",
          state,
          state,
          completeness);
    }
    db.update(
        """
update job set state='INTERRUPTED',phase='INTERRUPTED',updated_at=current_timestamp,version=version+1
where state in ('RUNNING','QUEUED','COMMITTING','RECOVERING')
""");
    db.update("delete from stage_entry");
    for (String table : List.of("BATCH_STEP_EXECUTION", "BATCH_JOB_EXECUTION"))
      db.update(
          "update "
              + table
              + " set status='FAILED',exit_code='FAILED',end_time=current_timestamp,version=version+1"
              + " where status in ('STARTED','STARTING','STOPPING')");
    db.update(
        "delete from verify_input where run_id not in (select run_id from verify_checkpoint)");
  }
}
