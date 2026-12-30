package dev.localvault.app;

import static org.junit.jupiter.api.Assertions.*;

import dev.localvault.core.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SchedulingIntegrationTest {
  @TempDir static Path temp;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry r) {
    r.add("vault.data", () -> temp.resolve("h2").toString());
  }

  @Autowired Jobs jobs;
  @Autowired PlanController plans;
  @Autowired Schedule scheduler;
  @Autowired Catalog cat;

  @Test
  void missedScheduleAndVerifyRestart() throws Exception {
    Path root = Files.createDirectory(temp.resolve("input")),
        repo = Files.createDirectory(temp.resolve("vault"));
    for (int i = 0; i < 350; i++) Files.writeString(root.resolve("part" + i), "chunk " + i);
    jobs.open(repo, "fixture-pass".toCharArray(), true, Chunker.CDC);
    var plan =
        new PlanService.PlanBody(
            "Batch test", root.toString(), List.of(), 60, 10, false, true, null);
    UUID id = plans.create(plan).id();
    jobs.lock();
    cat.db.update(
        "update backup_plan set due_at=dateadd('hour',-12,current_timestamp) where id=?", id);
    scheduler.tick();
    scheduler.tick();
    assertEquals(1, cat.count("select count(*) from audit_event where action='SCHEDULE_LOCKED'"));
    assertEquals(0, cat.count("select count(*) from job"));
    jobs.open(repo, "fixture-pass".toCharArray(), false, null);
    scheduler.tick();
    scheduler.tick();
    Instant timeout = Instant.now().plusSeconds(90);
    while (jobs.state().get("active") != null && Instant.now().isBefore(timeout)) Thread.sleep(100);
    assertEquals(1, cat.count("select count(*) from job"));
    assertEquals(1, cat.count("select count(*) from job where state='SUCCEEDED'"));
    var v = jobs.unlocked();
    var progress = new Engine.Progress();
    UUID run = UUID.randomUUID();
    try (var executor = Executors.newSingleThreadExecutor()) {
      var operation =
          executor.submit(
              () -> {
                jobs.verification.run(v, run, v.list(), progress);
                return null;
              });
      while (!operation.isDone()
          && cat.count("select count(*) from verify_result where job_id=?", run) < 100)
        Thread.sleep(2);
      progress.cancelled.set(true);
      var e = assertThrows(ExecutionException.class, () -> operation.get(30, TimeUnit.SECONDS));
      assertInstanceOf(CancellationException.class, e.getCause());
    }
    assertEquals(1, cat.count("select count(*) from verify_checkpoint"));
    jobs.lock();
    jobs.open(repo, "fixture-pass".toCharArray(), false, null);
    var reopened = jobs.unlocked();
    jobs.verification.run(reopened, UUID.randomUUID(), reopened.list(), new Engine.Progress());
    assertEquals(
        350, cat.count("select count(*) from verify_result where job_id=? and status='OK'", run));
    assertEquals(0, cat.count("select count(*) from verify_checkpoint"));
    assertEquals(1, cat.count("select count(*) from audit_event where action='VERIFY_RESUME'"));
    assertEquals(1, cat.count("select count(*) from snapshot_index where health='VERIFIED'"));
    var overflow =
        new WatchEvent<Object>() {
          public Kind<Object> kind() {
            return StandardWatchEventKinds.OVERFLOW;
          }

          public int count() {
            return 1;
          }

          public Object context() {
            return null;
          }
        };
    synchronized (jobs) {
      assertTrue(jobs.plans.findById(id).orElseThrow().dueAt.isAfter(Instant.now()));
      scheduler.recordEvents(temp.resolve("other"), List.of(overflow));
      assertTrue(jobs.plans.findById(id).orElseThrow().dueAt.isAfter(Instant.now()));
      scheduler.recordEvents(root, List.of(overflow));
      scheduler.recordEvents(root, List.of(overflow));
      assertFalse(jobs.plans.findById(id).orElseThrow().dueAt.isAfter(Instant.now()));
      assertEquals(1, cat.count("select count(*) from audit_event where action='WATCH_RESCAN'"));
      scheduler.tick();
      scheduler.tick();
    }
    timeout = Instant.now().plusSeconds(90);
    while (jobs.state().get("active") != null && Instant.now().isBefore(timeout)) Thread.sleep(100);
    scheduler.tick();
    assertEquals(2, cat.count("select count(*) from job"));
    assertEquals(2, cat.count("select count(*) from job where state='SUCCEEDED'"));
    assertEquals(2, reopened.list().size());
    jobs.lock();
  }
}
