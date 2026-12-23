package dev.localvault.app;

import dev.localvault.core.Maintenance;
import dev.localvault.core.PathsV1;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class MaintenanceController {
  private final Jobs jobs;
  private final Catalog cat;

  MaintenanceController(Jobs jobs, Catalog cat) {
    this.jobs = jobs;
    this.cat = cat;
  }

  record Target(UUID snapshotId, UUID planId, String token) {}

  @PostMapping("/verifications")
  @ResponseStatus(HttpStatus.ACCEPTED)
  JobAccepted verify(@RequestBody Target body) {
    return new JobAccepted(
        jobs.start(
            "VERIFY",
            null,
            body.snapshotId,
            null,
            "verify",
            (v, j, p) -> {
              jobs.verification.run(
                  v, j, body.snapshotId == null ? v.list() : List.of(body.snapshotId), p);
              return "SUCCEEDED";
            }));
  }

  @PostMapping("/retention/preview")
  Jobs.PreviewResponse retention(@RequestBody Target b) throws IOException {
    if (b.snapshotId() != null) return jobs.preview(null, b.snapshotId());
    if (b.planId == null) throw new IllegalArgumentException("Missing plan");
    return jobs.preview(b.planId);
  }

  @PostMapping("/gc/preview")
  Jobs.PreviewResponse gc() throws IOException {
    return jobs.preview(null);
  }

  @PostMapping("/retention/apply")
  void forget(@RequestBody Target b) throws IOException {
    jobs.apply(b.token, false);
  }

  @PostMapping("/gc/apply")
  void prune(@RequestBody Target b) throws IOException {
    jobs.apply(b.token, true);
  }

  @PostMapping("/trash/{id}/recover")
  void recover(@PathVariable UUID id) throws IOException {
    synchronized (jobs) {
      jobs.idle();
      var v = jobs.unlocked();
      Maintenance.recover(v, id);
      cat.rebuild(v);
      cat.audit("TRASH_RECOVER", id.toString());
    }
  }

  @GetMapping("/trash")
  List<String> trash() throws IOException {
    synchronized (jobs) {
      try (var paths = Files.list(PathsV1.safe(jobs.unlocked().root.resolve("trash")))) {
        return paths
            .map(p -> p.getFileName().toString())
            .filter(n -> n.endsWith(".manifest"))
            .sorted()
            .toList();
      }
    }
  }
}
