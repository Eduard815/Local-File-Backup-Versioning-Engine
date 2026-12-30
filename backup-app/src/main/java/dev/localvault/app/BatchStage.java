package dev.localvault.app;

import dev.localvault.core.Engine;
import dev.localvault.core.Manifest;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Serialized writes from concurrent scanner workers, bounded by both row count and size. */
final class BatchStage implements Engine.Stage {
  private record Row(String path, String json) {}

  private final UUID job;
  private final Catalog catalog;
  private final List<Row> buffer = new ArrayList<>();
  private int bufferedChars;
  private long bytes;
  private int count;

  BatchStage(UUID job, Catalog catalog) {
    this.job = job;
    this.catalog = catalog;
  }

  @Override
  public synchronized void add(Manifest.Entry entry) throws IOException {
    String value = Catalog.json(entry);
    int size = value.getBytes(StandardCharsets.UTF_8).length;
    bytes += size + 1L;
    if (++count > 100000 || size > (8 << 20) || bytes > (64 << 20))
      throw new IOException("Manifest limit exceeded");
    if (bufferedChars + value.length() > 524288) flush();
    buffer.add(new Row(entry.relativePath(), value));
    bufferedChars += value.length();
    if (buffer.size() == 100 || bufferedChars >= 524288) flush();
  }

  private void flush() {
    if (buffer.isEmpty()) return;
    catalog.tx.executeWithoutResult(
        status ->
            catalog.db.batchUpdate(
                "insert into stage_entry(job_id,path,entry_json,path_key) values(?,?,?,?)",
                buffer,
                100,
                (ps, row) -> {
                  ps.setObject(1, job);
                  ps.setString(2, row.path());
                  ps.setString(3, row.json());
                  ps.setBytes(4, row.path().getBytes(StandardCharsets.UTF_8));
                }));
    buffer.clear();
    bufferedChars = 0;
  }

  @Override
  public synchronized List<Manifest.Entry> ordered() throws IOException {
    flush();
    try {
      return catalog.db.query(
          "select entry_json from stage_entry where job_id=? order by path_key",
          (rs, n) -> {
            try {
              return Manifest.JSON.readValue(rs.getString(1), Manifest.Entry.class);
            } catch (IOException e) {
              throw new UncheckedIOException(e);
            }
          },
          job);
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
  }
}
