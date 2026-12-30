package dev.localvault.app;

import dev.localvault.app.PlanService.PlanBody;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class PlanController {
  private final PlanService service;
  private final Jobs jobs;

  PlanController(PlanService service, Jobs jobs) {
    this.service = service;
    this.jobs = jobs;
  }

  record PlanId(UUID id) {}

  @GetMapping("/plans")
  List<Map<String, Object>> plans() {
    return service.plans();
  }

  @PostMapping("/plans")
  PlanId create(@RequestBody @Valid PlanBody body) throws IOException {
    return new PlanId(service.save(null, body));
  }

  @PatchMapping("/plans/{id}")
  PlanId edit(@PathVariable UUID id, @RequestBody @Valid PlanBody body) throws IOException {
    return new PlanId(service.save(id, body));
  }

  @DeleteMapping("/plans/{id}")
  void deletePlan(@PathVariable UUID id) {
    service.deletePlan(id);
  }

  @PostMapping("/plans/{id}/backups")
  @ResponseStatus(HttpStatus.ACCEPTED)
  JobAccepted backup(@PathVariable UUID id, @RequestHeader("Idempotency-Key") String key) {
    return new JobAccepted(jobs.backup(id, key));
  }
}
