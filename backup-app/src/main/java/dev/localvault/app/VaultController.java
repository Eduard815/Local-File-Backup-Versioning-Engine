package dev.localvault.app;

import dev.localvault.core.Chunker;
import dev.localvault.core.PathsV1;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class VaultController {
  private final Jobs jobs;
  private final Catalog cat;
  private final Security security;

  VaultController(Jobs jobs, Catalog cat, Security security) {
    this.jobs = jobs;
    this.cat = cat;
    this.security = security;
  }

  record Credentials(
      String path, @NotNull @Size(min = 1, max = 1024) char[] password, Chunker profile) {}

  record Limits(@Min(1) @Max(4) int workers) {}

  @GetMapping("/vault")
  Map<String, Object> status() {
    return jobs.state();
  }

  @PostMapping({"/vault/init", "/vault/open", "/vault/unlock"})
  Map<String, Object> access(
      @RequestBody @Valid Credentials c, jakarta.servlet.http.HttpServletRequest req)
      throws IOException {
    try {
      security.attempt("unlock");
      String mode = req.getRequestURI();
      String path = mode.endsWith("unlock") ? cat.setting("vault_path") : c.path;
      if (path == null || path.isBlank())
        throw new IllegalArgumentException("Select a vault directory");
      jobs.open(
          Path.of(path),
          c.password,
          mode.endsWith("init"),
          c.profile == null ? Chunker.CDC : c.profile);
      return jobs.state();
    } finally {
      Arrays.fill(c.password, '\0');
    }
  }

  @PostMapping("/vault/lock")
  void lock() throws IOException {
    jobs.lock();
  }

  @GetMapping("/audit")
  List<Map<String, Object>> audit() {
    jobs.unlocked();
    return cat.rows("select * from audit_event order by id desc limit 200");
  }

  @PostMapping("/settings")
  void settings(@Valid @RequestBody Limits l) {
    synchronized (jobs) {
      jobs.unlocked();
      jobs.idle();
      cat.setting("workers", Integer.toString(l.workers));
      cat.audit("WORKERS", Integer.toString(l.workers));
    }
  }

  @GetMapping("/metrics")
  Map<String, Object> metrics() throws IOException {
    synchronized (jobs) {
      var v = jobs.unlocked();
      long logical = 0, physical = Files.size(v.root.resolve("config.json"));
      Set<String> seen = new HashSet<>();
      for (UUID id : v.list()) {
        var m = v.read(id);
        physical += Files.size(v.manifestPath(id));
        logical += m.footer().logicalBytes();
        for (var entry : m.entries())
          for (var ref : entry.chunks())
            if (seen.add(ref.id())) physical += Files.size(v.blobPath(ref.id()));
      }
      Map<String, Long> sizes = new HashMap<>();
      Files.walkFileTree(
          v.root,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(
                Path p, java.nio.file.attribute.BasicFileAttributes a) throws IOException {
              if (PathsV1.link(p)) throw new IOException("Unexpected link in vault");
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path p, java.nio.file.attribute.BasicFileAttributes a)
                throws IOException {
              if (!a.isRegularFile() || PathsV1.link(p))
                throw new IOException("Unexpected object in vault");
              sizes.merge("total", a.size(), Long::sum);
              String name = p.getFileName().toString();
              String folder = v.root.relativize(p).getName(0).toString();
              if (name.startsWith(".publish-") || folder.equals("staging"))
                sizes.merge("staging", a.size(), Long::sum);
              else if (folder.equals("trash")) sizes.merge("trash", a.size(), Long::sum);
              else if (folder.equals("blobs")
                  && name.matches("[a-f0-9]{64}\\.blob")
                  && !seen.contains(name.substring(0, 64)))
                sizes.merge("orphan", a.size(), Long::sum);
              return FileVisitResult.CONTINUE;
            }
          });
      var result = new LinkedHashMap<String, Object>();
      result.put("logical", logical);
      result.put("physical", physical);
      result.put("saving", logical == 0 ? null : 1.0 - (double) physical / logical);
      result.put("storage", sizes);
      result.put("snapshots", cat.count("select count(*) from snapshot_index"));
      result.put(
          "verified", cat.count("select count(*) from snapshot_index where health='VERIFIED'"));
      result.put(
          "damaged",
          cat.count(
              "select count(*) from snapshot_index where health in ('DAMAGED','UNREADABLE')"));
      return result;
    }
  }
}
