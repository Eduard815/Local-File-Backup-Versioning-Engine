package dev.localvault.app;

import dev.localvault.core.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class SnapshotController {
  private final Jobs jobs;
  private final Catalog cat;
  private final SnapshotBrowser browser;

  SnapshotController(Jobs jobs, Catalog cat) {
    this.jobs = jobs;
    this.cat = cat;
    this.browser = new SnapshotBrowser(cat);
  }

  record Restore(
      @NotNull UUID snapshotId,
      @NotBlank String destination,
      @NotNull @Size(max = 1000) List<String> paths) {}

  record Pin(boolean pinned) {}

  private static int offset(String cursor, int limit) {
    if (limit < 1 || limit > 100) throw new IllegalArgumentException("Page size must be 1–100");
    if (cursor == null || cursor.isEmpty()) return 0;
    byte[] raw = Base64.getUrlDecoder().decode(cursor);
    if (raw.length != 4) throw new IllegalArgumentException("Invalid cursor");
    int n = ByteBuffer.wrap(raw).getInt();
    if (n < 0 || n > Integer.MAX_VALUE - limit)
      throw new IllegalArgumentException("Invalid cursor");
    return n;
  }

  private static <T> SnapshotBrowser.Page<T> page(List<T> list, int start, int limit) {
    String next =
        list.size() > limit
            ? Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(ByteBuffer.allocate(4).putInt(Math.addExact(start, limit)).array())
            : null;
    return new SnapshotBrowser.Page<>(list.stream().limit(limit).toList(), next);
  }

  @GetMapping("/snapshots")
  SnapshotBrowser.Page<Map<String, Object>> snapshots(
      @RequestParam(defaultValue = "") String cursor,
      @RequestParam(defaultValue = "50") int limit) {
    jobs.unlocked();
    int n = offset(cursor, limit);
    return page(
        cat.rows(
            "select"
                + " id,plan_id,created_at,completeness,health,logical_bytes,file_count,label,pinned,format_version,manifest_name"
                + " from snapshot_index order by created_at desc,id limit ? offset ?",
            limit + 1,
            n),
        n,
        limit);
  }

  @GetMapping("/snapshots/{id}/entries")
  SnapshotBrowser.Page<Manifest.Entry> entries(
      @PathVariable UUID id,
      @RequestParam(defaultValue = "") String cursor,
      @RequestParam(defaultValue = "50") int limit,
      @RequestParam(defaultValue = "") String prefix)
      throws IOException {
    synchronized (jobs) {
      return browser.entries(jobs.unlocked(), id, cursor, limit, prefix);
    }
  }

  @GetMapping("/snapshots/{id}/errors")
  List<Manifest.Issue> issues(@PathVariable UUID id) throws IOException {
    synchronized (jobs) {
      return browser.errors(jobs.unlocked(), id);
    }
  }

  Manifest manifest(UUID id) throws IOException {
    var v = jobs.unlocked();
    if (!Files.exists(v.manifestPath(id))) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    return v.read(id);
  }

  @PatchMapping("/snapshots/{id}")
  void pin(@PathVariable UUID id, @RequestBody Pin p) throws IOException {
    synchronized (jobs) {
      jobs.idle();
      manifest(id);
      cat.db.update("update snapshot_index set pinned=? where id=?", p.pinned, id);
      cat.audit("PIN", id.toString());
    }
  }

  @GetMapping("/snapshots/diff")
  SnapshotBrowser.Page<Engine.Change> diff(
      @RequestParam UUID from,
      @RequestParam UUID to,
      @RequestParam(defaultValue = "") String cursor,
      @RequestParam(defaultValue = "50") int limit)
      throws IOException {
    synchronized (jobs) {
      return browser.diff(jobs.unlocked(), from, to, cursor, limit);
    }
  }

  @PostMapping("/restores/preview")
  Manifest.Footer previewRestore(@Valid @RequestBody Restore r) throws IOException {
    synchronized (jobs) {
      return Engine.preview(
              jobs.unlocked(),
              manifest(r.snapshotId),
              r.paths,
              Path.of(r.destination),
              jobs.forbidden())
          .totals();
    }
  }

  @PostMapping("/restores")
  @ResponseStatus(HttpStatus.ACCEPTED)
  JobAccepted restore(@Valid @RequestBody Restore r) throws IOException {
    synchronized (jobs) {
      previewRestore(r);
      return new JobAccepted(
          jobs.start(
              "RESTORE",
              null,
              r.snapshotId,
              null,
              Catalog.json(r),
              (v, j, p) -> {
                Path dest = PathsV1.safe(Path.of(r.destination));
                var warnings =
                    Engine.restore(v, v.read(r.snapshotId), r.paths, dest, jobs.forbidden(), p);
                cat.db.update("merge into restore_root key(path) values(?)", dest.toString());
                if (!warnings.isEmpty())
                  cat.audit("MTIME_WARNINGS", Integer.toString(warnings.size()));
                return "SUCCEEDED";
              }));
    }
  }
}
