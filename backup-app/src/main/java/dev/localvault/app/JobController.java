package dev.localvault.app;

import jakarta.servlet.http.HttpServletResponse;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class JobController {
  private final Jobs jobs;
  private final Catalog cat;

  JobController(Jobs jobs, Catalog cat) {
    this.jobs = jobs;
    this.cat = cat;
  }

  private static final AtomicLong EVENTS = new AtomicLong();

  @GetMapping("/jobs")
  List<Map<String, Object>> history() {
    jobs.unlocked();
    return cat.rows("select * from job order by created_at desc limit 100");
  }

  @GetMapping("/jobs/{id}")
  Map<String, Object> job(@PathVariable UUID id) {
    jobs.unlocked();
    return jobs.job(id);
  }

  @PostMapping("/jobs/{id}/cancel")
  void cancel(@PathVariable UUID id) {
    jobs.cancel(id);
  }

  @GetMapping(value = "/jobs/{id}/events", produces = "text/event-stream")
  org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody events(
      @PathVariable UUID id, HttpServletResponse response) {
    jobs.unlocked();
    jobs.job(id);
    response.setHeader("Cache-Control", "no-store");
    response.setContentType("text/event-stream");
    response.setCharacterEncoding("UTF-8");
    return out -> {
      for (int n = 0; n < 12; n++) {
        var row = jobs.job(id);
        String message =
            "id: "
                + EVENTS.incrementAndGet()
                + "\nevent: progress\ndata: "
                + Catalog.json(row)
                + "\n\n";
        out.write(message.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        out.flush();
        if (!Set.of("QUEUED", "RUNNING", "COMMITTING").contains(row.get("state"))) break;
        try {
          Thread.sleep(1500);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }
    };
  }
}
