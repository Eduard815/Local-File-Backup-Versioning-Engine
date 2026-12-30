package dev.localvault.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class EngineTest {
  @TempDir Path temp;
  static final UUID PLAN = UUID.fromString("11111111-2222-4333-8444-555555555555");

  static final char[] password() {
    return "temporary-test-password".toCharArray();
  }

  static Manifest backup(Vault v, Path src, Engine.Progress p) throws IOException {
    return Engine.backup(
        v,
        new Engine.Request(UUID.randomUUID(), PLAN, "fixture", src, List.of("*.skip"), 2),
        new Engine.Stage() {
          final List<Manifest.Entry> rows = Collections.synchronizedList(new ArrayList<>());

          public void add(Manifest.Entry e) {
            rows.add(e);
          }

          public List<Manifest.Entry> ordered() {
            rows.sort(Comparator.comparing(Manifest.Entry::relativePath, Manifest.ORDER));
            return rows;
          }
        },
        p);
  }

  Path source() throws IOException {
    Path s = Files.createDirectory(temp.resolve("src"));
    Files.createDirectory(s.resolve("empty-directory"));
    Files.createFile(s.resolve("empty"));
    byte[] b = new byte[3 << 20];
    new Random(237).nextBytes(b);
    Files.write(s.resolve("test-Δ.bin"), b);
    Files.write(s.resolve("duplicate.bin"), b);
    Files.writeString(s.resolve("ignore.skip"), "skip");
    return s;
  }

  @Test
  void roundTripAndDedupe() throws Exception {
    var src = source();
    Path repo = Files.createDirectory(temp.resolve("vault"));
    UUID first;
    try (var v = Vault.init(repo, password(), Chunker.CDC)) {
      var a = backup(v, src, new Engine.Progress());
      first = a.header().snapshotId();
      var progress = new Engine.Progress();
      var b = backup(v, src, progress);
      assertEquals(0, progress.written.get());
      assertEquals(3, b.footer().fileCount());
      assertEquals("COMPLETE", b.header().completeness());
      Files.writeString(src.resolve("duplicate.bin"), "new");
      var newer = backup(v, src, new Engine.Progress());
      assertTrue(
          Engine.diff(a, newer).stream().anyMatch(x -> x.change().equals("MODIFIED_CONTENT")));
      assertThrows(IOException.class, () -> Vault.open(repo, password()));
    }
    assertThrows(IOException.class, () -> Vault.open(repo, "wrong-pass".toCharArray()));
    try (var v = Vault.open(repo, password())) {
      var m = v.read(first);
      Path dest = temp.resolve("restored");
      Engine.restore(v, m, List.of(), dest, List.of(), new Engine.Progress());
      assertEquals(-1, Files.mismatch(src.resolve("test-Δ.bin"), dest.resolve("duplicate.bin")));
      assertEquals(-1, Files.mismatch(src.resolve("test-Δ.bin"), dest.resolve("test-Δ.bin")));
      assertTrue(Files.isDirectory(dest.resolve("empty-directory")));
      assertEquals(0, Files.size(dest.resolve("empty")));
      assertFalse(Files.exists(dest.resolve("ignore.skip")));
      assertThrows(
          IOException.class,
          () -> Engine.restore(v, m, List.of(), dest, List.of(), new Engine.Progress()));
      Path single = temp.resolve("selected");
      Engine.restore(v, m, List.of("empty"), single, List.of(), new Engine.Progress());
      try (var files = Files.list(single)) {
        assertEquals(1, files.count());
      }
    }
  }

  @Test
  void tamperBlocksCommitAndGC() throws Exception {
    var src = source();
    try (var v =
        Vault.init(Files.createDirectory(temp.resolve("vault")), password(), Chunker.FIXED)) {
      var m = backup(v, src, new Engine.Progress());
      var ref = m.entries().stream().flatMap(e -> e.chunks().stream()).findFirst().orElseThrow();
      Path b = v.blobPath(ref.id());
      byte[] enc = Files.readAllBytes(b);
      enc[enc.length - 1] ^= 1;
      Files.write(b, enc);
      assertThrows(IOException.class, () -> backup(v, src, new Engine.Progress()));
      assertEquals(1, v.list().size());
      assertThrows(
          IOException.class,
          () ->
              Engine.restore(
                  v, m, List.of(), temp.resolve("restore"), List.of(), new Engine.Progress()));
      assertFalse(Files.exists(temp.resolve("restore")));
      assertThrows(IOException.class, () -> Maintenance.inspect(v, null));
    }
  }

  @Test
  void retentionAndStaleApproval() throws Exception {
    var src = Files.createDirectory(temp.resolve("src"));
    try (var v = Vault.init(Files.createDirectory(temp.resolve("v")), password(), Chunker.CDC)) {
      Files.writeString(src.resolve("f"), "older");
      var old = backup(v, src, new Engine.Progress());
      Files.writeString(src.resolve("f"), "new");
      var keep = backup(v, src, new Engine.Progress());
      var policy = new Maintenance.Policy(PLAN, 1, false, Set.of());
      var preview = Maintenance.inspect(v, policy);
      assertEquals(List.of(old.header().snapshotId().toString()), preview.candidates());
      assertTrue(
          Maintenance.inspect(
                  v, new Maintenance.Policy(PLAN, 1, false, Set.of(old.header().snapshotId())))
              .candidates()
              .isEmpty());
      Maintenance.apply(v, policy, preview);
      var prune = Maintenance.inspect(v, null);
      assertEquals(List.of(old.header().snapshotId().toString()), prune.trashAffected());
      Maintenance.recover(v, old.header().snapshotId());
      assertThrows(IOException.class, () -> Maintenance.apply(v, null, prune));
      Maintenance.apply(v, policy, Maintenance.inspect(v, policy));
      Maintenance.apply(v, null, Maintenance.inspect(v, null));
      Engine.verify(v, keep, () -> {});
      assertEquals(1, v.list().size());
    }
  }

  @Test
  void cryptoVectorsAndBounds() throws Exception {
    byte[] ikm = new byte[22];
    Arrays.fill(ikm, (byte) 11);
    var hex = HexFormat.of();
    assertEquals(
        "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
        hex.formatHex(
            Crypto.derive(
                ikm,
                hex.parseHex("000102030405060708090a0b0c"),
                hex.parseHex("f0f1f2f3f4f5f6f7f8f9"),
                42)));
    byte[] key = Crypto.random(32), plain = new byte[1024];
    String id = "a".repeat(64);
    UUID v = UUID.randomUUID();
    byte[] enc = Crypto.seal(key, v, id, true, plain);
    assertArrayEquals(plain, Crypto.open(key, v, id, true, enc));
    assertFalse(Arrays.equals(enc, Crypto.seal(key, v, id, true, plain)));
    assertThrows(IOException.class, () -> Crypto.open(key, UUID.randomUUID(), id, true, enc));
    enc[71] = 127;
    assertThrows(IOException.class, () -> Crypto.open(key, v, id, true, enc));
    for (String bad : List.of("../x", "/x", "c:/x", "NUL.txt", "x.", "a\\b", "x//y"))
      assertThrows(IOException.class, () -> PathsV1.relative(bad));
  }

  @Test
  void authenticatedCompressionLimitAndAad() throws Exception {
    byte[] key = Crypto.random(32), plain = new byte[Chunker.MAX];
    String id = "a".repeat(64);
    UUID v = UUID.randomUUID();
    byte[] encoded = Crypto.seal(key, v, id, true, plain);
    byte[] header = Arrays.copyOf(encoded, 123);
    byte[] salt = Arrays.copyOfRange(header, 79, 111), nonce = Arrays.copyOfRange(header, 111, 123);
    // Produce an authenticated frame whose content expands beyond the declared size.
    java.nio.ByteBuffer.wrap(header).putInt(71, 32);
    byte[] payload =
        Crypto.aes(
            javax.crypto.Cipher.ENCRYPT_MODE,
            Crypto.objectKey(key, salt, v, id, true),
            nonce,
            header,
            com.github.luben.zstd.Zstd.compress(plain, 3));
    byte[] frame =
        java.nio.ByteBuffer.allocate(header.length + payload.length)
            .put(header)
            .put(payload)
            .array();
    assertThrows(IOException.class, () -> Crypto.open(key, v, id, true, frame));
    encoded[79] ^= 1;
    assertThrows(IOException.class, () -> Crypto.open(key, v, id, true, encoded));
    assertThrows(IOException.class, () -> Crypto.open(key, v, "b".repeat(64), true, encoded));
  }

  @Test
  void chunkBoundariesIndependentOfReadBuffer() throws Exception {
    byte[] data = new byte[5 << 20];
    new Random(71).nextBytes(data);
    for (Chunker chunker : Chunker.values()) {
      List<Integer> a = new ArrayList<>(), b = new ArrayList<>();
      var copy = new ByteArrayOutputStream();
      chunker.chunk(
          new ByteArrayInputStream(data),
          x -> {
            a.add(x.length);
            copy.write(x);
          });
      chunker.chunk(
          new ByteArrayInputStream(data) {
            public int read(byte[] out, int off, int len) {
              return super.read(out, off, Math.min(13, len));
            }
          },
          x -> b.add(x.length));
      assertEquals(a, b);
      assertArrayEquals(data, copy.toByteArray());
      if (chunker == Chunker.CDC)
        assertEquals(
            List.of(
                612811, 103277, 139256, 195190, 154679, 83205, 71637, 414523, 95227, 120720, 242733,
                658109, 149441, 664684, 889096, 146737, 244613, 256942),
            a);
      for (int n : a.subList(0, a.size() - 1)) assertTrue(n >= Chunker.MIN && n <= Chunker.MAX);
    }
  }

  @Test
  void insertionReusesMoreDataWithCdc() throws Exception {
    byte[] original = new byte[4 << 20];
    new Random(53).nextBytes(original);
    byte[] changed = new byte[original.length + 1];
    System.arraycopy(original, 0, changed, 1, original.length);
    Map<Chunker, Long> savings = new EnumMap<>(Chunker.class);
    for (Chunker profile : Chunker.values()) {
      Set<String> digests = new HashSet<>();
      profile.chunk(
          new ByteArrayInputStream(original), b -> digests.add(Crypto.hex(Crypto.sha().digest(b))));
      long[] bytes = {0};
      profile.chunk(
          new ByteArrayInputStream(changed),
          b -> {
            if (digests.contains(Crypto.hex(Crypto.sha().digest(b)))) bytes[0] += b.length;
          });
      savings.put(profile, bytes[0]);
    }
    assertTrue(savings.get(Chunker.CDC) > savings.get(Chunker.FIXED));
  }

  @Test
  @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
  void windowsReadDenialProducesRestorablePartial() throws Exception {
    Path src = Files.createDirectory(temp.resolve("source"));
    Path denied = Files.writeString(src.resolve("denied.txt"), "fixture only");
    Files.writeString(src.resolve("available.txt"), "available");
    var acl =
        Files.getFileAttributeView(denied, java.nio.file.attribute.AclFileAttributeView.class);
    var original = acl.getAcl();
    var deny =
        java.nio.file.attribute.AclEntry.newBuilder()
            .setType(java.nio.file.attribute.AclEntryType.DENY)
            .setPrincipal(acl.getOwner())
            .setPermissions(java.nio.file.attribute.AclEntryPermission.READ_DATA)
            .build();
    var restricted = new ArrayList<>(original);
    restricted.addFirst(deny);
    try (var v = Vault.init(Files.createDirectory(temp.resolve("repo")), password(), Chunker.CDC)) {
      try {
        acl.setAcl(restricted);
        assertThrows(AccessDeniedException.class, () -> Files.readString(denied));
        Manifest m = backup(v, src, new Engine.Progress());
        assertEquals("PARTIAL", m.header().completeness());
        assertEquals("denied.txt", m.errors().getFirst().relativePath());
        Path destination = temp.resolve("restored");
        Engine.restore(v, m, List.of(), destination, List.of(), new Engine.Progress());
        assertEquals("available", Files.readString(destination.resolve("available.txt")));
        assertFalse(Files.exists(destination.resolve("denied.txt")));
      } finally {
        acl.setAcl(original);
      }
    }
    assertEquals("fixture only", Files.readString(denied));
  }

  @Test
  void junctionOrSymbolicLinkIsOmitted() throws Exception {
    Path src = Files.createDirectory(temp.resolve("src")),
        target = Files.createDirectory(temp.resolve("outside")),
        link = src.resolve("alias");
    Files.writeString(target.resolve("private"), "outside");
    if (PathsV1.WINDOWS) {
      var process =
          new ProcessBuilder(
              "powershell.exe",
              "-NoProfile",
              "-NonInteractive",
              "-Command",
              "New-Item -ItemType Junction -Path $env:FIXTURE_ALIAS -Target $env:FIXTURE_TARGET |"
                  + " Out-Null");
      process.environment().put("FIXTURE_ALIAS", link.toString());
      process.environment().put("FIXTURE_TARGET", target.toString());
      assertEquals(0, process.inheritIO().start().waitFor());
    } else Files.createSymbolicLink(link, target);
    try (var v =
        Vault.init(Files.createDirectory(temp.resolve("vault")), password(), Chunker.CDC)) {
      assertThrows(IOException.class, () -> PathsV1.safe(link.resolve("private")));
      Manifest m = backup(v, src, new Engine.Progress());
      assertEquals("PARTIAL", m.header().completeness());
      assertEquals(0, m.entries().size());
      assertFalse(m.errors().isEmpty());
      assertEquals("outside", Files.readString(target.resolve("private")));
    } finally {
      Files.deleteIfExists(link);
    }
  }

  @Test
  void cancelAndStorageErrorPublishNothing() throws Exception {
    var src = source();
    try (var v =
        Vault.init(Files.createDirectory(temp.resolve("vault")), password(), Chunker.CDC)) {
      var pr = new Engine.Progress();
      PathsV1.checkpoint =
          point -> {
            if (point.endsWith(".blob:renamed")) pr.cancelled.set(true);
          };
      try {
        assertThrows(java.util.concurrent.CancellationException.class, () -> backup(v, src, pr));
      } finally {
        PathsV1.checkpoint = point -> {};
      }
      assertTrue(v.list().isEmpty());
      PathsV1.checkpoint =
          point -> {
            if (point.endsWith(".manifest:temp"))
              throw new UncheckedIOException(new IOException("Simulated disk full"));
          };
      try {
        assertThrows(UncheckedIOException.class, () -> backup(v, src, new Engine.Progress()));
      } finally {
        PathsV1.checkpoint = point -> {};
      }
      assertTrue(v.list().isEmpty());
      assertTrue(Files.exists(src.resolve("duplicate.bin")));
    }
  }

  @Test
  void changedSourceAndDamagedManifest() throws Exception {
    var src = Files.createDirectory(temp.resolve("source"));
    Path f = Files.writeString(src.resolve("f"), "text");
    try (var v =
        Vault.init(Files.createDirectory(temp.resolve("vault")), password(), Chunker.CDC)) {
      PathsV1.checkpoint =
          point -> {
            if (point.endsWith(".blob:renamed"))
              try {
                Files.writeString(f, "x", StandardOpenOption.APPEND);
              } catch (IOException e) {
                throw new UncheckedIOException(e);
              }
          };
      Manifest partial;
      try {
        partial = backup(v, src, new Engine.Progress());
      } finally {
        PathsV1.checkpoint = point -> {};
      }
      assertEquals("PARTIAL", partial.header().completeness());
      assertEquals(
          Map.of("UNREADABLE_OR_CHANGED", 1),
          v.read(partial.header().snapshotId()).header().errorSummary());
      assertTrue(
          Maintenance.inspect(v, new Maintenance.Policy(PLAN, 1, false, Set.of()))
              .candidates()
              .isEmpty());
      UUID partialId = partial.header().snapshotId();
      var explicit = new Maintenance.Policy(PLAN, 1, false, Set.of(), partialId);
      assertEquals(List.of(partialId.toString()), Maintenance.inspect(v, explicit).candidates());
      assertThrows(
          IOException.class,
          () ->
              Maintenance.inspect(
                  v, new Maintenance.Policy(PLAN, 1, false, Set.of(partialId), partialId)));
      var good = backup(v, src, new Engine.Progress());
      assertEquals("UNKNOWN", Engine.diff(good, partial).getFirst().change());
      var entry = good.entries().getFirst();
      var invalid =
          new Manifest.Entry(
              entry.relativePath(),
              entry.kind(),
              entry.sizeBytes(),
              entry.modifiedAt(),
              "0".repeat(64),
              entry.chunks());
      var bad = new Manifest(good.header(), List.of(invalid), List.of(), good.footer());
      assertThrows(IOException.class, () -> Engine.verify(v, bad, () -> {}));
      Path a = v.manifestPath(good.header().snapshotId()),
          b = v.manifestPath(partial.header().snapshotId());
      Files.copy(a, b, StandardCopyOption.REPLACE_EXISTING);
      assertThrows(IOException.class, () -> v.read(partial.header().snapshotId()));
      assertThrows(IOException.class, () -> Maintenance.inspect(v, null));
    }
  }

  @Test
  void crashBeforeAndAfterPublication() throws Exception {
    Path src = Files.createDirectory(temp.resolve("src")),
        repo = Files.createDirectory(temp.resolve("repo"));
    Files.writeString(src.resolve("f"), "baseline");
    try (var v = Vault.init(repo, password(), Chunker.CDC)) {
      backup(v, src, new Engine.Progress());
    }
    List<String> recovery = new ArrayList<>();
    recovery.add(
        "point,exitCode,before,committedAfterRestart,orphanBytesBeforePrune,orphanBytesAfterPrune,verifiedRestores");
    for (String phase :
        List.of(
            ".blob:temp",
            ".blob:validated",
            ".blob:renamed",
            ".blob:directory",
            ".manifest:temp",
            ".manifest:validated",
            ".manifest:renamed",
            ".manifest:directory",
            "gc:before-delete",
            "gc:after-delete")) {
      Files.writeString(src.resolve("f"), phase);
      int before;
      try (var v = Vault.open(repo, password())) {
        before = v.list().size();
      }
      var process =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                  "-cp",
                  System.getProperty("java.class.path"),
                  Crash.class.getName(),
                  repo.toString(),
                  src.toString(),
                  phase)
              .inheritIO()
              .start();
      assertTrue(process.waitFor(45, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(73, process.exitValue(), phase);
      try (var v = Vault.open(repo, password())) {
        assertEquals(
            before + (Set.of(".manifest:renamed", ".manifest:directory").contains(phase) ? 1 : 0),
            v.list().size());
        var gc = Maintenance.inspect(v, null);
        Maintenance.apply(v, null, gc);
        long afterGc = Maintenance.inspect(v, null).bytes();
        assertEquals(0, afterGc);
        int restoredCount = 0;
        for (UUID id : v.list()) {
          var m = v.read(id);
          Engine.verify(v, m, () -> {});
          Path restored = temp.resolve("restored-" + UUID.randomUUID());
          Engine.restore(v, m, List.of(), restored, List.of(), new Engine.Progress());
          assertTrue(
              Set.of("baseline", ".manifest:renamed", ".manifest:directory")
                  .contains(Files.readString(restored.resolve("f"))));
          restoredCount++;
        }
        recovery.add(
            String.join(
                ",",
                phase,
                Integer.toString(process.exitValue()),
                Integer.toString(before),
                Integer.toString(v.list().size()),
                Long.toString(gc.bytes()),
                Long.toString(afterGc),
                Integer.toString(restoredCount)));
      }
    }
    Files.write(Path.of("target", "crash-recovery.csv"), recovery);
  }

  public static class Crash {
    public static void main(String[] args) throws Exception {
      try (var v = Vault.open(Path.of(args[0]), password())) {
        PathsV1.checkpoint =
            point -> {
              if (point.endsWith(args[2])) Runtime.getRuntime().halt(73);
            };
        if (args[2].startsWith("gc:")) {
          for (int i = 0; i < 3; i++) {
            byte[] orphan = Crypto.random(90);
            v.put(v.blockId(orphan), orphan);
          }
          Maintenance.apply(v, null, Maintenance.inspect(v, null));
        } else backup(v, Path.of(args[1]), new Engine.Progress());
      }
    }
  }
}
