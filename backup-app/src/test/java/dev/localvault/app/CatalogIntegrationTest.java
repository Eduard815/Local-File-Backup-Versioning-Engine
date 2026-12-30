package dev.localvault.app;

import static org.junit.jupiter.api.Assertions.*;

import dev.localvault.core.*;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CatalogIntegrationTest {
  @TempDir static Path temp;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry r) {
    r.add("vault.data", () -> temp.resolve("data").toString());
  }

  @Autowired Jobs jobs;
  @Autowired PlanController plans;
  @Autowired Catalog catalog;
  @Autowired MaintenanceController maintenance;

  char[] password() {
    return "only-a-fixture".toCharArray();
  }

  Map<String, Object> await(UUID id) throws Exception {
    Instant until = Instant.now().plusSeconds(35);
    while (Instant.now().isBefore(until)) {
      var j = jobs.job(id);
      if (!Set.of("QUEUED", "RUNNING", "COMMITTING").contains(j.get("state"))) return j;
      Thread.sleep(100);
    }
    throw new AssertionError("Timed out");
  }

  @Test
  void idempotencyHealthRebuildAndPrune() throws Exception {
    Path src = Files.createDirectory(temp.resolve("src")),
        vault = Files.createDirectory(temp.resolve("vault"));
    Files.writeString(src.resolve("message"), "text");
    jobs.open(vault, password(), true, Chunker.CDC);
    var body =
        new PlanService.PlanBody("Fixture", src.toString(), List.of(), 0, 1, false, false, null);
    var plan = plans.create(body).id();
    UUID first = jobs.backup(plan, "idempotency-test");
    assertEquals(first, jobs.backup(plan, "idempotency-test"));
    assertEquals("SUCCEEDED", await(first).get("state"));
    assertThrows(
        ResponseStatusException.class,
        () ->
            jobs.start(
                "BACKUP", plan, null, "idempotency-test", "conflict", (v, j, p) -> "FAILED"));
    UUID snap = (UUID) jobs.job(first).get("snapshot_id");
    assertEquals("SUCCEEDED", await(jobs.backup(plan, "second")).get("state"));
    assertEquals(2, catalog.count("select count(*) from snapshot_index"));
    var preview = jobs.preview(plan);
    String token = preview.token();
    jobs.apply(token, false);
    assertThrows(ResponseStatusException.class, () -> jobs.apply(token, false));
    assertEquals(1, catalog.count("select count(*) from snapshot_index"));
    var gc = jobs.preview(null);
    jobs.apply(gc.token(), true);
    maintenance.recover(snap);
    assertEquals(2, catalog.count("select count(*) from snapshot_index"));
    Vault v = jobs.unlocked();
    var m = v.read(snap);
    var id = m.entries().getFirst().chunks().getFirst().id();
    jobs.verification.run(v, UUID.randomUUID(), v.list(), new Engine.Progress());
    assertEquals(2, catalog.count("select count(*) from snapshot_index where health='VERIFIED'"));
    byte[] cipher = Files.readAllBytes(v.blobPath(id));
    cipher[cipher.length - 1] ^= 1;
    Files.write(v.blobPath(id), cipher);
    assertThrows(
        IOException.class,
        () -> jobs.verification.run(v, UUID.randomUUID(), List.of(snap), new Engine.Progress()));
    assertEquals(2, catalog.count("select count(*) from snapshot_index where health='DAMAGED'"));
    assertThrows(IOException.class, () -> jobs.preview(null));
    Files.delete(v.blobPath(id));
    jobs.lock();
    jobs.open(vault, password(), false, null);
    assertEquals(2, catalog.count("select count(*) from snapshot_index where health='DAMAGED'"));
    jobs.lock();
  }
}
