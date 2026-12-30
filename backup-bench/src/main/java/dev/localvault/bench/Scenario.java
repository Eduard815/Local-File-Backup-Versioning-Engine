package dev.localvault.bench;

import dev.localvault.core.*;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.security.*;
import java.util.*;

public final class Scenario {
  static final int SEED = 20261210;
  static final UUID PLAN =
      UUID.nameUUIDFromBytes("lab".getBytes(java.nio.charset.StandardCharsets.UTF_8));

  static class Stage implements Engine.Stage {
    final List<Manifest.Entry> rows = Collections.synchronizedList(new ArrayList<>());

    public void add(Manifest.Entry e) {
      rows.add(e);
    }

    public List<Manifest.Entry> ordered() {
      rows.sort(Comparator.comparing(Manifest.Entry::relativePath, Manifest.ORDER));
      return rows;
    }
  }

  static String sha(Path p) throws Exception {
    var hash = MessageDigest.getInstance("SHA-256");
    try (var in = new DigestInputStream(Files.newInputStream(p), hash)) {
      in.transferTo(OutputStream.nullOutputStream());
    }
    return HexFormat.of().formatHex(hash.digest());
  }

  static Map<String, String> tree(Path dir) throws Exception {
    Map<String, String> expected = new TreeMap<>();
    try (var walk = Files.walk(dir)) {
      for (Path p : walk.toList()) {
        String name = dir.relativize(p).toString().replace(File.separatorChar, '/');
        expected.put(name, Files.isDirectory(p) ? "DIR" : Files.size(p) + ":" + sha(p));
      }
    }
    return expected;
  }

  static double seconds(long start) {
    return (System.nanoTime() - start) / 1e9;
  }

  static void generate(Path source, int mib) throws IOException {
    var rng = new Random(SEED);
    byte[] block = new byte[1 << 20];
    try (var out = Files.newOutputStream(source.resolve("data.bin"))) {
      for (int i = 0; i < mib; i++) {
        rng.nextBytes(block);
        out.write(block);
      }
    }
    Path sub = Files.createDirectory(source.resolve("project-Δ"));
    Files.createDirectory(sub.resolve("empty"));
    Files.createFile(sub.resolve("zero"));
    for (int i = 0; i < 100; i++)
      Files.writeString(sub.resolve(i + ".txt"), ("revision " + i + " ").repeat(128));
  }

  static void run(int mib, Chunker profile, int workers, int repeat, boolean single)
      throws Exception {
    Path lab = Files.createTempDirectory("vault-scenario-");
    try {
      Path src = Files.createDirectory(lab.resolve("source"));
      generate(src, mib);
      try (var v =
          Vault.init(
              Files.createDirectory(lab.resolve("vault")),
              UUID.randomUUID().toString().toCharArray(),
              profile)) {
        Path file = src.resolve("data.bin");
        for (int revision = 0; revision < (single ? 1 : 4); revision++) {
          if (revision == 2)
            try (var out = new RandomAccessFile(file.toFile(), "rw")) {
              out.seek(Files.size(file) / 2);
              out.writeLong(77);
            }
          if (revision == 3) {
            Path next = lab.resolve("inserted");
            try (var out = Files.newOutputStream(next)) {
              out.write(77);
              Files.copy(file, out);
            }
            Files.move(next, file, StandardCopyOption.REPLACE_EXISTING);
          }
          var expected = tree(src);
          Manifest.JSON.writeValue(lab.resolve("expected.json").toFile(), expected);
          long clock = System.nanoTime();
          Path copy = Files.createDirectory(lab.resolve("copy-" + revision));
          try (var walk = Files.walk(src)) {
            for (Path p : walk.toList())
              if (!p.equals(src)) Files.copy(p, copy.resolve(src.relativize(p)));
          }
          double raw = seconds(clock);
          if (!expected.equals(tree(copy))) throw new AssertionError("Raw copy mismatch");
          PathsV1.removeStage(copy);
          var p = new Engine.Progress();
          var bean =
              (com.sun.management.OperatingSystemMXBean)
                  ManagementFactory.getOperatingSystemMXBean();
          var memory = new MemorySampler();
          long cpu = bean.getProcessCpuTime();
          clock = System.nanoTime();
          Manifest m;
          double backup;
          try (memory) {
            m =
                Engine.backup(
                    v,
                    new Engine.Request(UUID.randomUUID(), PLAN, "lab", src, List.of(), workers),
                    new Stage(),
                    p);
            backup = seconds(clock);
          }
          double cpuTime = (bean.getProcessCpuTime() - cpu) / 1e9;
          if (!m.errors().isEmpty() || (revision == 1 && p.written.get() != 0))
            throw new AssertionError("Backup invariants");
          Path dest = lab.resolve("restore-" + revision);
          clock = System.nanoTime();
          Engine.restore(
              v,
              v.read(m.header().snapshotId()),
              List.of(),
              dest,
              List.of(),
              new Engine.Progress());
          double restore = seconds(clock);
          if (!expected.equals(tree(dest))) throw new AssertionError("Restored tree mismatch");
          PathsV1.removeStage(dest);
          List<String> paths = expected.keySet().stream().filter(n -> n.endsWith(".txt")).toList();
          clock = System.nanoTime();
          Engine.restore(v, m, paths, dest, List.of(), new Engine.Progress());
          double partial = seconds(clock);
          for (String name : paths)
            if (Files.mismatch(src.resolve(name), dest.resolve(name)) != -1)
              throw new AssertionError("Selection mismatch");
          PathsV1.removeStage(dest);
          clock = System.nanoTime();
          Engine.verify(v, m, () -> {});
          double verify = seconds(clock);
          System.out.printf(
              Locale.ROOT,
              "%d,%s,%d,%d,%d,%d,%d,%d,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.3f,OK,%d,%d%n",
              mib,
              profile,
              workers,
              repeat,
              revision,
              p.read.get(),
              p.reused.get(),
              p.written.get(),
              raw,
              backup,
              restore,
              partial,
              verify,
              cpuTime,
              p.read.get() / 1048576.0 / backup,
              memory.heap(),
              memory.rss());
        }
      }
    } finally {
      PathsV1.removeStage(lab);
    }
  }

  public static void main(String[] args) throws Exception {
    int mib = Integer.parseInt(args[0]), runs = Integer.parseInt(args[1]);
    System.out.println(
        "MiB,profile,workers,run,revision,readBytes,reusedBytes,newBlocks,rawCopySec,backupSec,restoreSec,select100Sec,verifySec,cpuBackupSec,MiBps,hashes,peakHeapBytes,peakRssBytes");
    if (args.length > 2 && args[2].equals("workers")) {
      for (int r = 0; r <= runs; r++)
        for (int w : new int[] {1, 2, 4}) run(mib, Chunker.CDC, w, r, true);
      return;
    }
    if (args.length > 2 && args[2].equals("smoke")) {
      run(mib, Chunker.CDC, 2, 1, true);
      return;
    }
    for (int r = 0; r <= runs; r++) {
      run(mib, Chunker.FIXED, 2, r, false);
      for (int w : new int[] {1, 2, 4}) run(mib, Chunker.CDC, w, r, w != 2);
    }
  }
}
