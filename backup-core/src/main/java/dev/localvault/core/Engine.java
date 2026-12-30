package dev.localvault.core;

import static dev.localvault.core.Manifest.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class Engine {
  private Engine() {}

  public interface Stage {
    void add(Entry entry) throws IOException;

    List<Entry> ordered() throws IOException;
  }

  public static final class Progress {
    public final AtomicLong read = new AtomicLong(),
        reused = new AtomicLong(),
        written = new AtomicLong(),
        files = new AtomicLong(),
        excluded = new AtomicLong();
    public final AtomicBoolean cancelled = new AtomicBoolean();
    public volatile String phase = "SCANNING";
    public Runnable committing = () -> {};

    public void check() {
      if (cancelled.get() || Thread.currentThread().isInterrupted())
        throw new CancellationException();
    }
  }

  public record Request(
      UUID snapshotId,
      UUID planId,
      String label,
      Path source,
      List<String> exclusions,
      int workers,
      UUID jobId) {
    public Request(
        UUID snapshotId,
        UUID planId,
        String label,
        Path source,
        List<String> exclusions,
        int workers) {
      this(snapshotId, planId, label, source, exclusions, workers, snapshotId);
    }
  }

  private static BasicFileAttributes attrs(Path p) throws IOException {
    return Files.readAttributes(p, BasicFileAttributes.class, NOFOLLOW_LINKS);
  }

  private static final class SourceFailure extends IOException {
    SourceFailure(IOException e) {
      super(e);
    }
  }

  private static Entry file(Vault vault, Path p, String rel, Progress progress) throws IOException {
    for (int attempt = 0; attempt < 3; attempt++) {
      BasicFileAttributes before;
      InputStream raw;
      try {
        PathsV1.safe(p);
        before = attrs(p);
        if (!before.isRegularFile()) throw new IOException("Changed file type");
        raw = Files.newInputStream(p, NOFOLLOW_LINKS);
      } catch (IOException e) {
        throw new SourceFailure(e);
      }
      MessageDigest hash = Crypto.sha();
      List<Ref> chunks = new ArrayList<>();
      long[] size = {0};
      try (var in =
          new FilterInputStream(raw) {
            @Override
            public int read(byte[] b, int off, int n) throws IOException {
              try {
                return super.read(b, off, n);
              } catch (IOException e) {
                throw new SourceFailure(e);
              }
            }
          }) {
        vault
            .profile()
            .chunk(
                in,
                b -> {
                  progress.check();
                  progress.read.addAndGet(b.length);
                  hash.update(b);
                  size[0] += b.length;
                  String id = vault.blockId(b);
                  if (vault.put(id, b)) progress.written.incrementAndGet();
                  else progress.reused.addAndGet(b.length);
                  if (chunks.size() >= 65000)
                    throw new IOException("Per-file manifest limit exceeded");
                  chunks.add(new Ref(id, b.length));
                });
      }
      BasicFileAttributes after;
      try {
        after = attrs(p);
      } catch (IOException e) {
        throw new SourceFailure(e);
      }
      if (Objects.equals(before.fileKey(), after.fileKey())
          && before.size() == size[0]
          && size[0] == after.size()
          && before.lastModifiedTime().equals(after.lastModifiedTime()))
        return new Entry(
            rel,
            "FILE",
            size[0],
            after.lastModifiedTime().toMillis(),
            Crypto.hex(hash.digest()),
            chunks);
    }
    throw new SourceFailure(new IOException("Unstable file"));
  }

  public static Manifest backup(Vault vault, Request r, Stage stage, Progress progress)
      throws IOException {
    Path root = PathsV1.canonical(r.source);
    PathsV1.disjoint(root, vault.root);
    if (!Files.isDirectory(root, NOFOLLOW_LINKS) || r.workers < 1 || r.workers > 4)
      throw new IOException("Invalid backup configuration");
    List<PathMatcher> rules =
        r.exclusions.stream().map(s -> root.getFileSystem().getPathMatcher("glob:" + s)).toList();
    var pool =
        new ThreadPoolExecutor(
            r.workers,
            r.workers,
            0,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16),
            new ThreadPoolExecutor.CallerRunsPolicy());
    var buffers = new Semaphore(r.workers);
    List<Issue> errors = Collections.synchronizedList(new ArrayList<>());
    var failure = new AtomicReference<Throwable>();
    String start = Instant.now().toString();
    class Scan extends SimpleFileVisitor<Path> {
      int count;

      String name(Path p) {
        return root.relativize(p).toString().replace(File.separatorChar, '/');
      }

      boolean skip(Path p) throws IOException {
        progress.check();
        if (failure.get() != null) throw new IOException("Worker failed", failure.get());
        if (rules.stream().anyMatch(m -> m.matches(root.relativize(p)))) {
          progress.excluded.incrementAndGet();
          return true;
        }
        if (++count > 100000) throw new IOException("Entry limit exceeded");
        try {
          PathsV1.relative(name(p));
          if (PathsV1.link(p)) throw new IOException("Link");
        } catch (IOException ex) {
          issue(p, "UNSUPPORTED_PATH");
          return true;
        }
        return false;
      }

      void issue(Path p, String reason) {
        errors.add(new Issue(name(p), reason, "Entry omitted"));
      }

      public FileVisitResult preVisitDirectory(Path p, BasicFileAttributes a) throws IOException {
        if (p.equals(root)) return FileVisitResult.CONTINUE;
        if (skip(p)) return FileVisitResult.SKIP_SUBTREE;
        stage.add(new Entry(name(p), "DIR", 0, a.lastModifiedTime().toMillis(), null, List.of()));
        return FileVisitResult.CONTINUE;
      }

      public FileVisitResult visitFile(Path p, BasicFileAttributes a) throws IOException {
        if (!skip(p)) {
          if (!a.isRegularFile()) issue(p, "SPECIAL_FILE");
          else
            pool.execute(
                () -> {
                  try {
                    buffers.acquire();
                    try {
                      if (failure.get() == null) {
                        stage.add(file(vault, p, name(p), progress));
                        progress.files.incrementAndGet();
                      }
                    } finally {
                      buffers.release();
                    }
                  } catch (SourceFailure e) {
                    issue(p, "UNREADABLE_OR_CHANGED");
                  } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                  }
                });
        }
        return FileVisitResult.CONTINUE;
      }

      public FileVisitResult visitFileFailed(Path p, IOException e) throws IOException {
        if (++count > 100000) throw new IOException("Entry limit exceeded");
        issue(p, "INACCESSIBLE");
        return FileVisitResult.CONTINUE;
      }

      public FileVisitResult postVisitDirectory(Path p, IOException e) {
        if (e != null) issue(p, "INCOMPLETE_DIRECTORY");
        return FileVisitResult.CONTINUE;
      }
    }
    try {
      Files.walkFileTree(root, new Scan());
      pool.shutdown();
    } finally {
      if (!pool.isShutdown()) pool.shutdownNow();
      try {
        while (!pool.awaitTermination(1, TimeUnit.SECONDS)) {
          if (progress.cancelled.get()) pool.shutdownNow();
        }
      } catch (InterruptedException e) {
        pool.shutdownNow();
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted", e);
      }
    }
    progress.check();
    if (failure.get() != null) throw new IOException("Backup worker failed", failure.get());
    List<Entry> entries = stage.ordered();
    errors.sort(Comparator.comparing(Issue::relativePath, ORDER));
    String end = Instant.now().toString();
    var h =
        new Header(
            1,
            vault.id(),
            r.snapshotId,
            r.planId,
            end,
            r.label,
            root.toString(),
            start,
            end,
            errors.isEmpty() ? "COMPLETE" : "PARTIAL",
            vault.profile().name() + "-1",
            r.exclusions,
            Manifest.summarize(errors));
    Manifest m = new Manifest(h, entries, errors, totals(entries));
    progress.phase = "COMMITTING";
    progress.committing.run();
    vault.commit(m, progress::check, r.jobId);
    return m;
  }

  private static void reconstruct(Vault v, Entry e, OutputStream out, Runnable check)
      throws IOException {
    var hash = Crypto.sha();
    long bytes = 0;
    for (var ref : e.chunks()) {
      check.run();
      byte[] b = v.readVerified(ref.id());
      if (b.length != ref.length()) throw new IOException("Block length mismatch");
      hash.update(b);
      out.write(b);
      bytes += b.length;
    }
    if (bytes != e.sizeBytes() || !e.fileSha256().equals(Crypto.hex(hash.digest())))
      throw new IOException("File digest mismatch");
  }

  public static void verify(Vault v, Manifest m, Runnable check) throws IOException {
    for (var e : m.entries()) {
      check.run();
      if (e.file()) reconstruct(v, e, OutputStream.nullOutputStream(), check);
    }
  }

  public record Selection(List<Entry> entries, Footer totals) {}

  public static Selection preview(
      Vault v, Manifest m, List<String> paths, Path destination, List<Path> forbidden)
      throws IOException {
    Path dest = PathsV1.safe(destination);
    if (dest.getParent() == null
        || !Files.isDirectory(dest.getParent(), NOFOLLOW_LINKS)
        || Files.exists(dest, NOFOLLOW_LINKS))
      throw new IOException("Select a new destination under an existing directory");
    PathsV1.relative(dest.getFileName().toString());
    PathsV1.disjoint(dest, v.root);
    PathsV1.disjoint(dest, Path.of(m.header().sourceRootHint()));
    for (Path p : forbidden) PathsV1.disjoint(p, dest);

    for (String p : paths) PathsV1.relative(p);
    Set<String> found = new HashSet<>(), names = new HashSet<>();
    List<Entry> selected = new ArrayList<>();
    for (Entry e : m.entries()) {
      String p = e.relativePath();
      if (paths.contains(p)) found.add(p);
      if (!paths.isEmpty()
          && paths.stream()
              .noneMatch(s -> p.equals(s) || p.startsWith(s + "/") || s.startsWith(p + "/")))
        continue;
      String normalized = PathsV1.WINDOWS ? p.toUpperCase(Locale.ROOT) : p;
      if (!names.add(normalized)) throw new IOException("Destination name collision");
      selected.add(e);
    }
    if (!found.containsAll(paths)) throw new IOException("Unknown selection");
    Footer totals = totals(selected);
    if (Files.getFileStore(dest.getParent()).getUsableSpace() < totals.logicalBytes())
      throw new IOException("Insufficient free space");
    return new Selection(selected, totals);
  }

  public static List<String> restore(
      Vault v,
      Manifest m,
      List<String> paths,
      Path destination,
      List<Path> forbidden,
      Progress progress)
      throws IOException {
    var selected = preview(v, m, paths, destination, forbidden);
    Path dest = PathsV1.safe(destination),
        stage = Files.createTempDirectory(dest.getParent(), ".restore-");
    List<String> warnings = new ArrayList<>();
    boolean published = false;
    try {
      for (var e : selected.entries) {
        progress.check();
        Path out = PathsV1.safe(stage.resolve(e.relativePath()));
        if (!out.startsWith(stage)) throw new IOException("Unsafe restore entry");
        if (e.file()) {
          try (var stream =
              Files.newOutputStream(
                  out, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
            reconstruct(v, e, stream, progress::check);
          }
          progress.read.addAndGet(e.sizeBytes());
          progress.files.incrementAndGet();
        } else Files.createDirectory(out);
      }
      for (var e : selected.entries.reversed()) {
        try {
          Files.setLastModifiedTime(
              stage.resolve(e.relativePath()), FileTime.fromMillis(e.modifiedAt()));
        } catch (IOException ex) {
          warnings.add(e.relativePath());
        }
      }
      progress.check();
      if (Files.exists(PathsV1.safe(dest), NOFOLLOW_LINKS))
        throw new FileAlreadyExistsException("Destination exists");
      Files.move(stage, dest, StandardCopyOption.ATOMIC_MOVE);
      published = true;
      PathsV1.forceDir(dest.getParent());
      return warnings;
    } finally {
      if (!published) PathsV1.removeStage(stage);
    }
  }

  public record Change(String path, String change) {}

  public static List<Change> diff(Manifest a, Manifest b) {
    return diffPage(
        a.entries(), b.entries(), p -> unknown(a, p), p -> unknown(b, p), Integer.MAX_VALUE);
  }

  /** For paged comparisons each sorted input must supply up to limit rows after the same key. */
  public static List<Change> diffPage(
      List<Entry> a,
      List<Entry> b,
      java.util.function.Predicate<String> unknownA,
      java.util.function.Predicate<String> unknownB,
      int limit) {
    List<Change> result = new ArrayList<>();
    int i = 0, j = 0;
    while (result.size() < limit && (i < a.size() || j < b.size())) {
      Entry x = i < a.size() ? a.get(i) : null, y = j < b.size() ? b.get(j) : null;
      int cmp = x == null ? 1 : y == null ? -1 : ORDER.compare(x.relativePath(), y.relativePath());
      String path, change;
      if (cmp < 0) {
        path = x.relativePath();
        change = unknownB.test(path) ? "UNKNOWN" : "REMOVED";
        i++;
      } else if (cmp > 0) {
        path = y.relativePath();
        change = unknownA.test(path) ? "UNKNOWN" : "ADDED";
        j++;
      } else {
        path = x.relativePath();
        change =
            !x.kind().equals(y.kind()) || !Objects.equals(x.fileSha256(), y.fileSha256())
                ? "MODIFIED_CONTENT"
                : x.modifiedAt() != y.modifiedAt() ? "METADATA_ONLY" : "UNCHANGED";
        i++;
        j++;
      }
      result.add(new Change(path, change));
    }
    return result;
  }

  private static boolean unknown(Manifest m, String p) {
    return m.errors().stream()
        .anyMatch(
            e ->
                e.relativePath().isEmpty()
                    || e.relativePath().equals(p)
                    || p.startsWith(e.relativePath() + "/"));
  }
}
