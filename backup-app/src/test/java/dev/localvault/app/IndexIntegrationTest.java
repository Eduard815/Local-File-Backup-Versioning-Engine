package dev.localvault.app;

import static org.junit.jupiter.api.Assertions.*;

import com.zaxxer.hikari.HikariDataSource;
import dev.localvault.core.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class IndexIntegrationTest {
  @TempDir Path temp;
  private final HikariDataSource source = new HikariDataSource();
  private Catalog catalog;
  private SnapshotBrowser browser;
  private Vault vault;

  @BeforeEach
  void start() throws Exception {
    source.setJdbcUrl("jdbc:h2:file:" + temp.resolve("catalog") + ";WRITE_DELAY=0");
    source.setMaximumPoolSize(2);
    Flyway.configure().dataSource(source).target("3").load().migrate();
    catalog =
        new Catalog(
            new JdbcTemplate(source),
            new TransactionTemplate(new DataSourceTransactionManager(source)));
    browser = new SnapshotBrowser(catalog);
    vault =
        Vault.init(
            Files.createDirectory(temp.resolve("vault")),
            "test-password".toCharArray(),
            Chunker.CDC);
    catalog.setting("vault_id", vault.id().toString());
  }

  private void migrate() {
    Flyway.configure().dataSource(source).load().migrate();
  }

  @Test
  void upgradeRebuildsExistingRowsWithoutChangingPublishedBytes() throws Exception {
    byte[] data = {1, 2, 3, 4};
    String block = vault.blockId(data);
    vault.put(block, data);
    String hash =
        HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
    var file =
        new Manifest.Entry(
            "100%_report",
            "FILE", data.length, 1000, hash, List.of(new Manifest.Ref(block, data.length)));
    // Supplementary characters sort differently in UTF-16 and UTF-8.
    var entries =
        List.of(file, directory("10000report"), directory("\uE000"), directory("\uD83C\uDF33"));
    UUID id = publish(entries, List.of()).header().snapshotId();
    var before = Files.readAllBytes(vault.manifestPath(id));
    catalog.db.update(
        "insert into snapshot_index(id,pinned,health) values(?,false,'UNCHECKED')", id);
    catalog.db.update(
        "insert into entry_index(snapshot_id,relative_path) values(?,'old-path')", id);
    migrate();
    catalog.rebuild(vault);
    assertEquals(
        1, catalog.count("select count(*) from snapshot_index where id=? and not pinned", id));
    assertEquals(entries, browser.entries(vault, id, "", 10, "").items());
    assertEquals(List.of(file), browser.entries(vault, id, "", 10, "100%_").items());
    assertArrayEquals(before, Files.readAllBytes(vault.manifestPath(id)));
    Engine.verify(vault, vault.read(id), () -> {});
  }

  @AfterEach
  void stop() throws Exception {
    try (source) {
      if (vault != null) vault.close();
    }
  }

  private static Manifest.Entry directory(String name) {
    return new Manifest.Entry(name, "DIR", 0, 0, null, List.of());
  }

  private Manifest publish(List<Manifest.Entry> entries, List<Manifest.Issue> errors)
      throws IOException {
    String now = Instant.now().toString();
    var h =
        new Manifest.Header(
            1,
            vault.id(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            now,
            "fixture",
            temp.resolve("src").toString(),
            now,
            now,
            errors.isEmpty() ? "COMPLETE" : "PARTIAL",
            "CDC-1",
            List.of(),
            Manifest.summarize(errors));
    var m = new Manifest(h, entries, errors, Manifest.totals(entries));
    vault.commit(m, () -> {});
    return m;
  }

  @Test
  void publicationRollsBackOnFailureAndRecoversOnlyKnownJobs() throws Exception {
    migrate();
    var a =
        publish(
            List.of(directory("a"), directory("b"), directory("b/child"), directory("ș")),
            List.of());
    UUID from = a.header().snapshotId();
    catalog.index(vault.readForIndex(from), false, "VERIFIED");
    var b =
        publish(
            List.of(directory("a"), directory("stop"), directory("ț")),
            List.of(new Manifest.Issue("b", "INACCESSIBLE", "Entry omitted")));
    UUID to = b.header().snapshotId(),
        job = UUID.randomUUID(),
        incomplete = UUID.randomUUID(),
        missing = UUID.randomUUID();
    Path staging = vault.root.resolve("staging");
    Path complete = Files.createDirectory(staging.resolve(job.toString()));
    Path dir = Files.createDirectory(staging.resolve(incomplete.toString()));
    Path pending = Files.writeString(dir.resolve(missing + ".manifest.tmp"), "fixture");
    Path foreign = Files.writeString(dir.resolve("other.tmp"), "preserve");
    Path unknown = Files.createDirectory(staging.resolve(UUID.randomUUID().toString()));
    catalog.db.update(
        "insert into job(id,kind,snapshot_id,state)"
            + " values(?,'BACKUP',?,'COMMITTING'),(?,'BACKUP',?,'RUNNING')",
        job,
        to,
        incomplete,
        missing);
    catalog.db.execute(
        "alter table entry_index add constraint reject_fixture check(relative_path <> 'stop')");
    try {
      assertThrows(DataAccessException.class, () -> catalog.rebuild(vault));
      assertEquals(
          1,
          catalog.count(
              "select count(*) from snapshot_index where id=? and health='VERIFIED' and not pinned",
              from));
      assertEquals(1, catalog.count("select count(*) from snapshot_index"));
      assertEquals(4, catalog.count("select count(*) from entry_index where snapshot_id=?", from));
      assertEquals(0, catalog.count("select count(*) from pending_entry"));
      assertEquals(1, catalog.count("select count(*) from job where state='COMMITTING'"));
      assertTrue(Files.exists(pending));
    } finally {
      catalog.db.execute("alter table entry_index drop constraint reject_fixture");
    }
    catalog.rebuild(vault);
    assertEquals(2, catalog.count("select count(*) from snapshot_index"));
    assertEquals(1, catalog.count("select count(*) from snapshot_index where id=? and pinned", to));
    assertEquals(
        1,
        catalog.count(
            "select count(*) from job where id=? and state='PARTIAL' and phase=state", job));
    assertEquals(
        1,
        catalog.count(
            "select count(*) from job where id=? and state='INTERRUPTED' and phase=state",
            incomplete));
    assertFalse(Files.exists(complete));
    assertFalse(Files.exists(pending));
    assertEquals("preserve", Files.readString(foreign));
    assertTrue(Files.exists(unknown));
    assertEquals(b.errors(), browser.errors(vault, to));
    var diff = new ArrayList<Engine.Change>();
    String cursor = "";
    do {
      var page = browser.diff(vault, from, to, cursor, 2);
      diff.addAll(page.items());
      cursor = page.next();
      assertTrue(diff.size() <= 6);
    } while (cursor != null);
    assertEquals(Engine.diff(a, b), diff);
    assertEquals(2, diff.stream().filter(e -> "UNKNOWN".equals(e.change())).count());
    assertEquals(a.entries().subList(1, 3), browser.entries(vault, from, "", 2, "b").items());
    assertThrows(IllegalArgumentException.class, () -> browser.entries(vault, from, "%", 2, ""));
    assertThrows(IllegalArgumentException.class, () -> browser.entries(vault, from, "", 101, ""));
    catalog.db.update("update snapshot_index set manifest_hash='invalid' where id=?", from);
    assertThrows(IOException.class, () -> browser.entries(vault, from, "", 2, ""));
  }

  @Test
  void stagesAndPagesOneHundredThousandMetadataEntries() throws Exception {
    migrate();
    long start = System.nanoTime();
    UUID job = UUID.randomUUID();
    var stage = catalog.stage(job);
    for (int i = 99999; i >= 0; i--) {
      stage.add(directory("d" + (100000 + i)));
      if (i == 99901 || i == 99900)
        assertEquals(
            i == 99901 ? 0 : 100,
            catalog.count("select count(*) from stage_entry where job_id=?", job));
    }
    assertThrows(IOException.class, () -> stage.add(directory("overflow")));
    var ordered = stage.ordered();
    assertEquals(100000, ordered.size());
    assertEquals("d100000", ordered.getFirst().relativePath());
    assertEquals("d199999", ordered.getLast().relativePath());
    UUID id = publish(ordered, List.of()).header().snapshotId();
    catalog.rebuild(vault);
    assertEquals(0, catalog.count("select count(*) from stage_entry"));
    assertEquals(100000, catalog.count("select count(*) from entry_index where snapshot_id=?", id));
    var first = browser.entries(vault, id, "", 100, "");
    assertEquals(ordered.subList(0, 100), first.items());
    var second = browser.entries(vault, id, first.next(), 100, "");
    assertEquals(ordered.subList(100, 200), second.items());
    var last = browser.entries(vault, id, "", 100, "d1999");
    assertEquals(ordered.subList(99900, 100000), last.items());
    assertNull(last.next());
    System.out.printf(
        "Catalog scale: 100000 entries, %d ms, heap limit %d MiB%n",
        (System.nanoTime() - start) / 1000000, Runtime.getRuntime().maxMemory() >> 20);
  }
}
