package dev.localvault.core;

import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.time.temporal.*;
import java.util.*;

public final class Maintenance {
  public record Policy(UUID plan, int keep, boolean calendar, Set<UUID> pinned, UUID partial) {
    public Policy(UUID plan, int keep, boolean calendar, Set<UUID> pinned) {
      this(plan, keep, calendar, pinned, null);
    }
  }

  public record Preview(
      String kind,
      String digest,
      List<String> candidates,
      List<String> trashAffected,
      long bytes,
      String reason) {}

  public interface MarkSet {
    void reset();

    boolean add(String id);

    boolean contains(String id);
  }

  private static MarkSet memoryMarks() {
    return new MarkSet() {
      private final Set<String> ids = new HashSet<>();

      public void reset() {
        ids.clear();
      }

      public boolean add(String id) {
        return ids.add(id);
      }

      public boolean contains(String id) {
        return ids.contains(id);
      }
    };
  }

  public static Preview inspect(Vault v, Policy policy) throws IOException {
    return inspect(v, policy, memoryMarks());
  }

  public static Preview inspect(Vault v, Policy policy, MarkSet live) throws IOException {
    live.reset();
    boolean prune = policy == null;
    if (!prune && policy.keep < 1) throw new IOException("Keep at least one complete snapshot");
    var hash = Crypto.sha();
    List<Manifest.Header> eligible = new ArrayList<>();
    for (UUID id : v.list()) {
      Manifest m = v.read(id);
      hash.update(Crypto.utf(id.toString()));
      hash.update(PathsV1.read(v.manifestPath(id), Crypto.MANIFEST_MAX + 256));
      for (var e : m.entries())
        for (var r : e.chunks()) if (live.add(r.id())) v.readVerified(r.id());
      if (!prune
          && m.header().planId().equals(policy.plan)
          && m.header().completeness().equals("COMPLETE")) eligible.add(m.header());
    }
    List<String> victims = new ArrayList<>(), affected = new ArrayList<>();
    long bytes = 0;
    if (!prune && policy.partial() != null) {
      var h = v.read(policy.partial()).header();
      if (!h.planId().equals(policy.plan())
          || !h.completeness().equals("PARTIAL")
          || policy.pinned().contains(policy.partial()))
        throw new IOException("Only an unpinned partial snapshot may be selected");
      victims.add(policy.partial().toString());
    } else if (!prune) {
      eligible.sort(
          Comparator.comparing((Manifest.Header h) -> Instant.parse(h.createdAt())).reversed());
      Set<LocalDate> days = new HashSet<>(), weeks = new HashSet<>();
      LocalDate today = LocalDate.now(ZoneOffset.UTC),
          monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
      for (int i = 0; i < eligible.size(); i++) {
        var h = eligible.get(i);
        LocalDate date = Instant.parse(h.createdAt()).atZone(ZoneOffset.UTC).toLocalDate();
        var week = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        boolean daily = !date.isBefore(today.minusDays(6)) && days.add(date);
        boolean weekly = !week.isBefore(monday.minusWeeks(3)) && weeks.add(week);
        if (i >= policy.keep
            && !policy.pinned.contains(h.snapshotId())
            && !(policy.calendar && (daily || weekly))) victims.add(h.snapshotId().toString());
      }
    } else {
      Path base = PathsV1.safe(v.root.resolve("blobs"));
      Files.walkFileTree(
          base,
          new SimpleFileVisitor<>() {
            public FileVisitResult preVisitDirectory(
                Path p, java.nio.file.attribute.BasicFileAttributes a) throws IOException {
              if (PathsV1.link(p)) throw new IOException("Unexpected link in blob layout");
              return FileVisitResult.CONTINUE;
            }

            public FileVisitResult visitFile(Path p, java.nio.file.attribute.BasicFileAttributes a)
                throws IOException {
              String name = p.getFileName().toString();
              if (PathsV1.link(p)) throw new IOException("Unexpected link");
              if (name.matches("[a-f0-9]{64}\\.blob")) {
                String id = name.substring(0, 64);
                if (!p.equals(v.blobPath(id)) || !a.isRegularFile())
                  throw new IOException("Invalid blob layout");
                if (!live.contains(id)) victims.add(id);
              }
              return FileVisitResult.CONTINUE;
            }
          });
      Set<String> gone = new HashSet<>(victims);
      try (var trash = Files.list(PathsV1.safe(v.root.resolve("trash")))) {
        for (Path p : trash.toList()) {
          String name = p.getFileName().toString();
          if (!name.endsWith(".manifest")) continue;
          UUID id = UUID.fromString(name.substring(0, name.length() - 9));
          var m = v.readManifest(p, id);
          if (m.entries().stream()
              .flatMap(e -> e.chunks().stream())
              .anyMatch(r -> gone.contains(r.id()))) affected.add(id.toString());
        }
      }
    }
    Collections.sort(victims);
    Collections.sort(affected);
    for (String id : victims) {
      hash.update(Crypto.utf(id));
      bytes += Files.size(prune ? v.blobPath(id) : v.manifestPath(UUID.fromString(id)));
    }
    for (String id : affected) hash.update(Crypto.utf(id));
    if (!prune)
      hash.update(
          Crypto.utf(
              policy.plan
                  + "/"
                  + policy.keep
                  + "/"
                  + policy.calendar
                  + "/"
                  + new TreeSet<>(policy.pinned)));
    return new Preview(
        prune ? "PRUNE" : policy.partial() != null ? "FORGET_PARTIAL" : "FORGET",
        Crypto.hex(hash.digest()),
        victims,
        affected,
        bytes,
        prune
            ? "Unreferenced by every active manifest"
            : policy.partial() != null
                ? "Explicitly selected partial snapshot"
                : "Outside the configured retention periods and unpinned");
  }

  public static void apply(Vault v, Policy policy, Preview approved) throws IOException {
    apply(v, policy, approved, memoryMarks());
  }

  public static void apply(Vault v, Policy policy, Preview approved, MarkSet live)
      throws IOException {
    Preview now = inspect(v, policy, live);
    if (!now.equals(approved)) throw new IOException("Preview expired or changed");
    Path trash = PathsV1.safe(v.root.resolve("trash"));
    if (policy != null) {
      for (String s : now.candidates())
        move(v.manifestPath(UUID.fromString(s)), trash.resolve(s + ".manifest"));
    } else {
      for (String s : now.trashAffected())
        move(trash.resolve(s + ".manifest"), trash.resolve(s + ".pruned"));
      for (String id : now.candidates()) {
        PathsV1.checkpoint.accept("gc:before-delete");
        Files.delete(v.blobPath(id));
        PathsV1.checkpoint.accept("gc:after-delete");
      }
    }
  }

  public static void recover(Vault v, UUID id) throws IOException {
    Path old = PathsV1.safe(v.root.resolve("trash").resolve(id + ".manifest"));
    Engine.verify(v, v.readManifest(old, id), () -> {});
    move(old, v.manifestPath(id));
  }

  private static void move(Path a, Path b) throws IOException {
    PathsV1.safe(a);
    PathsV1.safe(b);
    if (Files.exists(b, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Object already exists");
    Files.move(a, b, StandardCopyOption.ATOMIC_MOVE);
    PathsV1.forceDir(a.getParent());
    PathsV1.forceDir(b.getParent());
  }
}
