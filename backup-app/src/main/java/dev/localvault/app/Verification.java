package dev.localvault.app;

import dev.localvault.core.*;
import java.io.*;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.batch.core.*;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.item.database.Order;
import org.springframework.batch.item.database.builder.JdbcPagingItemReaderBuilder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

@Component
class Verification {
  private final JobRepository repo;
  private final JobLauncher launcher;
  private final DataSource ds;
  private final PlatformTransactionManager tx;
  private final Catalog catalog;

  Verification(
      JobRepository repo,
      JobLauncher launcher,
      DataSource ds,
      PlatformTransactionManager tx,
      Catalog catalog) {
    this.repo = repo;
    this.launcher = launcher;
    this.ds = ds;
    this.tx = tx;
    this.catalog = catalog;
  }

  void run(Vault vault, UUID requestId, List<UUID> ids, Engine.Progress progress) throws Exception {
    var digest = java.security.MessageDigest.getInstance("SHA-256");
    for (var id : ids) {
      Manifest m;
      try {
        m = vault.read(id);
      } catch (IOException e) {
        catalog.db.update("update snapshot_index set health='UNREADABLE' where id=?", id);
        throw e;
      }
      digest.update(PathsV1.read(vault.manifestPath(id), (64 << 20) + 256));
      for (var entry : m.entries()) {
        progress.check();
        catalog.db.batchUpdate(
            "merge into verify_input key(run_id,object_id) values(?,?)",
            entry.chunks(),
            100,
            (ps, ref) -> {
              ps.setObject(1, requestId);
              ps.setString(2, ref.id());
            });
      }
    }
    catalog.db.query(
        "select object_id from verify_input where run_id=? order by object_id",
        (org.springframework.jdbc.core.RowCallbackHandler) rs -> digest.update(rs.getBytes(1)),
        requestId);
    String fingerprint = HexFormat.of().formatHex(digest.digest());
    var previous =
        catalog.db.queryForList(
            "select run_id from verify_checkpoint where fingerprint=?", UUID.class, fingerprint);
    UUID run = previous.isEmpty() ? requestId : previous.getFirst();
    if (previous.isEmpty())
      catalog.db.update("insert into verify_checkpoint values(?,?)", fingerprint, run);
    else {
      catalog.db.update("delete from verify_input where run_id=?", requestId);
      catalog.audit("VERIFY_RESUME", run.toString());
    }
    var reader =
        new JdbcPagingItemReaderBuilder<String>()
            .name("distinctBlocks")
            .dataSource(ds)
            .pageSize(100)
            .selectClause("select object_id")
            .fromClause("from verify_input")
            .whereClause("where run_id=:run")
            .parameterValues(Map.of("run", run))
            .sortKeys(Map.of("object_id", Order.ASCENDING))
            .rowMapper((rs, n) -> rs.getString(1))
            .build();
    reader.afterPropertiesSet();
    var step =
        new StepBuilder("verifyBlocks", repo)
            .<String, String[]>chunk(100, tx)
            .reader(reader)
            .processor(
                id -> {
                  progress.check();
                  try {
                    progress.read.addAndGet(vault.readVerified(id).length);
                    return new String[] {id, "OK"};
                  } catch (IOException ex) {
                    return new String[] {id, "DAMAGED"};
                  }
                })
            .writer(
                chunk ->
                    catalog.db.batchUpdate(
                        "merge into verify_result key(job_id,object_id) values(?,?,?)",
                        new ArrayList<String[]>(chunk.getItems()),
                        100,
                        (ps, r) -> {
                          ps.setObject(1, run);
                          ps.setString(2, r[0]);
                          ps.setString(3, r[1]);
                        }))
            .build();
    var job = new JobBuilder("vaultVerification", repo).start(step).build();
    var params =
        new JobParametersBuilder()
            .addString("run", run.toString())
            .addString("manifests", fingerprint)
            .toJobParameters();
    var last = repo.getLastJobExecution(job.getName(), params);
    if (last == null || last.getStatus() != BatchStatus.COMPLETED) {
      var result = launcher.run(job, params);
      progress.check();
      if (result.getStatus() != BatchStatus.COMPLETED)
        throw new IOException("Block verification interrupted");
    }
    progress.phase = "VERIFY_FILES";
    Set<String> bad =
        new HashSet<>(
            catalog.db.queryForList(
                "select object_id from verify_result where job_id=? and status='DAMAGED'",
                String.class,
                run));
    boolean damaged = false;
    for (var id : vault.list()) {
      progress.check();
      boolean selected = ids.contains(id);
      if (!selected && bad.isEmpty()) continue;
      Manifest m;
      try {
        m = vault.read(id);
      } catch (IOException e) {
        catalog.db.update("update snapshot_index set health='UNREADABLE' where id=?", id);
        damaged = true;
        continue;
      }
      boolean broken =
          m.entries().stream()
              .flatMap(e -> e.chunks().stream())
              .anyMatch(r -> bad.contains(r.id()));
      if (selected && !broken) {
        try {
          Engine.verify(vault, m, progress::check);
        } catch (IOException e) {
          broken = true;
        }
      }
      if (selected || broken)
        catalog.db.update(
            "update snapshot_index set health=? where id=?", broken ? "DAMAGED" : "VERIFIED", id);
      damaged |= broken;
    }
    catalog.tx.executeWithoutResult(
        t -> {
          catalog.db.update("delete from verify_checkpoint where run_id=?", run);
          catalog.db.update("delete from verify_input where run_id=?", run);
        });
    if (damaged) throw new IOException("Verification detected damage");
  }
}
