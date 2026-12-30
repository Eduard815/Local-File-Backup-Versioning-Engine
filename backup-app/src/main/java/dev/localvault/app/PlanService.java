package dev.localvault.app;

import dev.localvault.core.PathsV1;
import jakarta.validation.constraints.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class PlanService {
  private final Jobs jobs;
  private final Catalog cat;

  PlanService(Jobs jobs, Catalog cat) {
    this.jobs = jobs;
    this.cat = cat;
  }

  record PlanBody(
      @NotBlank @Size(max = 128) String label,
      @NotBlank String root,
      List<@NotNull String> exclusions,
      @Min(0) @Max(525600) int intervalMinutes,
      @Min(1) @Max(10000) int keepLast,
      boolean calendarKeep,
      boolean enabled,
      Long version) {}

  List<Map<String, Object>> plans() {
    jobs.unlocked();
    return cat.rows(
        "select *, case when enabled=false then 'MANUAL' when due_at<current_timestamp then"
            + " 'MISSED' else 'SCHEDULED' end as schedule_state from backup_plan order by label");
  }

  UUID save(UUID id, PlanBody body) throws IOException {
    synchronized (jobs) {
      jobs.idle();
      var v = jobs.unlocked();
      Path src = PathsV1.safe(Path.of(body.root));
      if (!Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS) || src.getParent() == null)
        throw new IOException("Choose a local source directory");
      PathsV1.disjoint(src, v.root);
      PathsV1.disjoint(src, jobs.data);
      for (String dest : cat.db.queryForList("select path from restore_root", String.class))
        PathsV1.disjoint(src, Path.of(dest));
      for (Plan p : jobs.plans.findAll())
        if (!p.id.equals(id)) PathsV1.disjoint(src, Path.of(p.root));
      List<String> rules = body.exclusions == null ? List.of() : body.exclusions;
      if (rules.size() > 100
          || rules.stream()
              .anyMatch(
                  s -> s == null || s.length() > 256 || s.startsWith("/") || s.contains("..")))
        throw new IllegalArgumentException("Invalid relative glob");
      for (String rule : rules) src.getFileSystem().getPathMatcher("glob:" + rule);
      Plan p =
          id == null
              ? new Plan()
              : jobs.plans
                  .findById(id)
                  .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
      if (id != null && !Objects.equals(p.version, body.version))
        throw Jobs.conflict("Plan changed");
      if (body.enabled && body.intervalMinutes < 1)
        throw new IllegalArgumentException("Set a schedule interval");
      p.id = id == null ? UUID.randomUUID() : id;
      p.root = src.toString();
      p.label = body.label;
      p.rulesJson = Catalog.json(rules);
      p.intervalMinutes = body.intervalMinutes;
      p.enabled = body.enabled;
      p.keepLast = body.keepLast;
      p.calendarKeep = body.calendarKeep;
      p.dueAt = Instant.now().plusSeconds(60L * p.intervalMinutes);
      jobs.plans.saveAndFlush(p);
      cat.audit("PLAN_SAVE", p.id.toString());
      return p.id;
    }
  }

  void deletePlan(UUID id) {
    synchronized (jobs) {
      jobs.unlocked();
      jobs.idle();
      jobs.plans.deleteById(id);
      cat.audit("PLAN_DELETE", id.toString());
    }
  }
}
