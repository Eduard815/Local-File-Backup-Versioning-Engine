package dev.localvault.app;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class Schedule {
  private final Jobs jobs;
  private final WatchService watch;
  private final Map<Path, WatchKey> watched = new HashMap<>();
  private final Set<UUID> missed = new HashSet<>();

  Schedule(Jobs jobs) throws IOException {
    this.jobs = jobs;
    watch = FileSystems.getDefault().newWatchService();
  }

  @Scheduled(fixedDelay = 10000)
  void tick() {
    synchronized (jobs) {
      drainEvents();
      var plans = jobs.plans.findAll();
      Set<Path> roots = new HashSet<>();
      for (var p : plans) {
        if (!p.enabled) continue;
        Path root = Path.of(p.root);
        roots.add(root);
        if (jobs.isOpen() && !watched.containsKey(root))
          try {
            dev.localvault.core.PathsV1.safe(root);
            watched.put(
                root,
                root.register(
                    watch,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY,
                    StandardWatchEventKinds.ENTRY_DELETE));
          } catch (IOException ignored) {
          }
        if (p.dueAt.isAfter(Instant.now())) continue;
        if (!jobs.isOpen()) {
          if (missed.add(p.id)) jobs.cat.audit("SCHEDULE_LOCKED", p.id.toString());
          continue;
        }
        try {
          jobs.idle();
          jobs.backup(p.id, "schedule-" + p.id + "-" + p.dueAt.toEpochMilli());
          p.dueAt = Instant.now().plusSeconds(60L * p.intervalMinutes);
          jobs.plans.saveAndFlush(p);
          missed.remove(p.id);
        } catch (org.springframework.web.server.ResponseStatusException busy) {
          // Keep the plan due while another job holds the queue.
          continue;
        }
      }
      watched
          .entrySet()
          .removeIf(
              e -> {
                if (roots.contains(e.getKey()) && jobs.isOpen()) return false;
                e.getValue().cancel();
                return true;
              });
    }
  }

  private void drainEvents() {
    for (WatchKey key; (key = watch.poll()) != null; ) {
      Path root = (Path) key.watchable();
      var events = key.pollEvents();
      if (key.equals(watched.get(root))) recordEvents(root, events);
      if (!key.reset()) watched.remove(root, key);
    }
  }

  void recordEvents(Path root, List<WatchEvent<?>> events) {
    if (events.isEmpty()) return;
    if (events.stream().noneMatch(e -> e.kind() == StandardWatchEventKinds.OVERFLOW)) {
      jobs.cat.audit("WATCH_CHANGED", "Full scan at next due time");
      return;
    }
    // Persist the earlier deadline so a busy queue or a restart cannot lose this scan.
    Instant now = Instant.now();
    for (var plan : jobs.plans.findAll()) {
      if (!plan.enabled || !root.equals(Path.of(plan.root)) || !plan.dueAt.isAfter(now)) continue;
      plan.dueAt = now;
      jobs.plans.saveAndFlush(plan);
      jobs.cat.audit("WATCH_RESCAN", plan.id.toString());
    }
  }

  @PreDestroy
  void close() throws IOException {
    watch.close();
  }
}
