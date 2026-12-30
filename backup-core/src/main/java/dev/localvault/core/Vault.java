package dev.localvault.core;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import javax.crypto.Cipher;

public final class Vault implements AutoCloseable {
  private record Config(
      String magic,
      int version,
      UUID id,
      Chunker profile,
      int iterations,
      byte[] salt,
      byte[] nonce,
      byte[] wrapped) {
    byte[] aad() {
      return Crypto.utf(
          magic
              + "/"
              + version
              + "/"
              + id
              + "/"
              + profile
              + "/"
              + iterations
              + "/"
              + Base64.getEncoder().encodeToString(salt));
    }
  }

  private final Config config;
  public final Path root;
  private final FileChannel channel;
  private final byte[] master, idKey;
  private final Object[] locks = new Object[64];
  private final java.util.concurrent.atomic.AtomicLong writes =
      new java.util.concurrent.atomic.AtomicLong();

  private Vault(Path p, FileChannel ch, Config c, byte[] key) {
    root = p;
    channel = ch;
    config = c;
    master = key;
    idKey = Crypto.derive(key, null, Crypto.utf("id/" + c.id), 32);
    Arrays.setAll(locks, i -> new Object());
  }

  public UUID id() {
    return config.id;
  }

  public Chunker profile() {
    return config.profile;
  }

  public static Vault init(Path path, char[] password, Chunker profile) throws IOException {
    return access(path, password, Objects.requireNonNull(profile));
  }

  public static Vault open(Path path, char[] password) throws IOException {
    return access(path, password, null);
  }

  private static Vault access(Path path, char[] password, Chunker profile) throws IOException {
    Path p = PathsV1.safe(path);
    if (!Files.isDirectory(p, NOFOLLOW_LINKS) || p.getParent() == null)
      throw new IOException("Select an existing directory");
    if (profile != null) {
      if (password.length < 8) throw new IOException("Use at least eight characters");
      try (var s = Files.list(p)) {
        if (s.findAny().isPresent()) throw new IOException("Vault directory must be empty");
      }
    }
    Path lock = PathsV1.safe(p.resolve("vault.lock"));
    FileChannel ch =
        profile == null
            ? FileChannel.open(lock, WRITE, NOFOLLOW_LINKS)
            : FileChannel.open(lock, CREATE_NEW, WRITE, NOFOLLOW_LINKS);
    try {
      if (ch.tryLock() == null) throw new IOException("Vault already open");
      var cfg = PathsV1.safe(p.resolve("config.json"));
      Config c;
      byte[] key;
      if (profile != null) {
        c =
            new Config(
                "LOCALVAULT",
                1,
                UUID.randomUUID(),
                profile,
                Crypto.KDF,
                Crypto.random(32),
                Crypto.random(12),
                null);
        key = Crypto.random(32);
        byte[] wrapped =
            Crypto.aes(
                Cipher.ENCRYPT_MODE, Crypto.password(password, c.salt), c.nonce, c.aad(), key);
        c = new Config(c.magic, c.version, c.id, c.profile, c.iterations, c.salt, c.nonce, wrapped);
        Path probe = Files.createTempFile(p, ".probe-", ".tmp");
        Path moved = probe.resolveSibling(probe.getFileName() + ".moved");
        try {
          Files.move(probe, moved, StandardCopyOption.ATOMIC_MOVE);
        } finally {
          Files.deleteIfExists(probe);
          Files.deleteIfExists(moved);
        }
        for (String dir : List.of("blobs", "snapshots", "staging", "trash"))
          Files.createDirectory(p.resolve(dir));
        PathsV1.publish(
            cfg,
            Manifest.JSON.writeValueAsBytes(c),
            tmp -> Manifest.JSON.readValue(PathsV1.read(tmp, 8192), Config.class));
      } else {
        c = Manifest.JSON.readValue(PathsV1.read(cfg, 8192), Config.class);
        if (!"LOCALVAULT".equals(c.magic)
            || c.version != 1
            || c.profile == null
            || c.id == null
            || c.iterations != Crypto.KDF
            || c.salt.length != 32
            || c.nonce.length != 12
            || c.wrapped.length != 48) throw new IOException("Invalid config");
        key =
            Crypto.aes(
                Cipher.DECRYPT_MODE,
                Crypto.password(password, c.salt),
                c.nonce,
                c.aad(),
                c.wrapped);
        for (String dir : List.of("blobs", "snapshots", "staging", "trash"))
          if (!Files.isDirectory(PathsV1.safe(p.resolve(dir)), NOFOLLOW_LINKS))
            throw new IOException("Missing vault directory");
      }
      return new Vault(p, ch, c, key);
    } catch (OverlappingFileLockException e) {
      ch.close();
      throw new IOException("Vault already open", e);
    } catch (Throwable e) {
      ch.close();
      throw e;
    } finally {
      Arrays.fill(password, '\0');
    }
  }

  public String blockId(byte[] b) {
    return Crypto.id(idKey, b);
  }

  public Path blobPath(String id) throws IOException {
    if (!id.matches("[0-9a-f]{64}")) throw new IOException("Invalid block ID");
    return PathsV1.safe(
        root.resolve("blobs")
            .resolve(id.substring(0, 2))
            .resolve(id.substring(2, 4))
            .resolve(id + ".blob"));
  }

  public boolean put(String id, byte[] b) throws IOException {
    if (b.length == 0 || b.length > Chunker.MAX || !id.equals(blockId(b)))
      throw new IOException("Invalid block");
    synchronized (locks[id.hashCode() & 63]) {
      Path p = blobPath(id);
      if (Files.exists(p, NOFOLLOW_LINKS)) {
        readVerified(id);
        return false;
      }
      if ((writes.getAndIncrement() & 31) == 0
          && Files.getFileStore(root).getUsableSpace() < b.length + 256L)
        throw new IOException("Insufficient free space");
      Files.createDirectories(p.getParent());
      PathsV1.publish(p, Crypto.seal(master, id(), id, true, b), tmp -> readBlob(tmp, id));
      return true;
    }
  }

  private byte[] readBlob(Path p, String id) throws IOException {
    byte[] b = Crypto.open(master, id(), id, true, PathsV1.read(p, Chunker.MAX + 256));
    if (!id.equals(blockId(b))) throw new IOException("Invalid block digest");
    return b;
  }

  public byte[] readVerified(String id) throws IOException {
    return readBlob(blobPath(id), id);
  }

  public Path manifestPath(UUID id) throws IOException {
    return PathsV1.safe(root.resolve("snapshots").resolve(id + ".manifest"));
  }

  public Manifest read(UUID id) throws IOException {
    return readManifest(manifestPath(id), id);
  }

  public Manifest readManifest(Path path, UUID id) throws IOException {
    return Manifest.decode(
        Crypto.open(
            master, id(), id.toString(), false, PathsV1.read(path, Crypto.MANIFEST_MAX + 256)),
        id(),
        id);
  }

  public record IndexedManifest(Manifest manifest, String digest) {}

  public IndexedManifest readForIndex(UUID id) throws IOException {
    byte[] bytes = PathsV1.read(manifestPath(id), Crypto.MANIFEST_MAX + 256);
    var m = Manifest.decode(Crypto.open(master, id(), id.toString(), false, bytes), id(), id);
    return new IndexedManifest(m, Crypto.hex(Crypto.sha().digest(bytes)));
  }

  // Verify the identity of the encrypted file in bounded memory before serving cached metadata.
  public String manifestDigest(UUID id) throws IOException {
    Path file = manifestPath(id);
    if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > Crypto.MANIFEST_MAX + 256)
      throw new IOException("Invalid snapshot object");
    var hash = Crypto.sha();
    try (var input =
        new java.security.DigestInputStream(Files.newInputStream(file, NOFOLLOW_LINKS), hash)) {
      input.transferTo(OutputStream.nullOutputStream());
    }
    return Crypto.hex(hash.digest());
  }

  public void commit(Manifest manifest, Runnable check) throws IOException {
    commit(manifest, check, manifest.header().snapshotId());
  }

  private Path staging(UUID job) throws IOException {
    return PathsV1.safe(root.resolve("staging").resolve(job.toString()));
  }

  /** Called only for a known, inactive job while this process holds the exclusive vault lock. */
  public void discardPending(UUID job, UUID snapshot) throws IOException {
    Path dir = staging(job);
    if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) return;
    Path file = PathsV1.safe(dir.resolve(snapshot + ".manifest.tmp"));
    if (Files.isRegularFile(file, NOFOLLOW_LINKS)) Files.deleteIfExists(file);
    try {
      Files.deleteIfExists(dir);
    } catch (DirectoryNotEmptyException foreign) {
      /* Leave unrecognized files untouched. */
    }
  }

  void commit(Manifest manifest, Runnable check, UUID jobId) throws IOException {
    UUID id = manifest.header().snapshotId();
    manifest.validate(id(), id);
    Engine.verify(this, manifest, check);
    byte[] sealed = Crypto.seal(master, id(), id.toString(), false, manifest.encode());
    Path dest = manifestPath(id);
    if (Files.exists(dest, NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(dest.toString());
    Path dir = Files.createDirectory(staging(jobId));
    try {
      Path pending = Files.createFile(dir.resolve(id + ".manifest.tmp"));
      PathsV1.publishFrom(
          dest,
          sealed,
          tmp -> {
            readManifest(tmp, id);
            check.run();
          },
          pending);
    } finally {
      try {
        Files.deleteIfExists(dir);
      } catch (DirectoryNotEmptyException foreign) {
        /* Never recurse into an unknown directory. */
      }
    }
  }

  public List<UUID> list() throws IOException {
    try (var files = Files.list(PathsV1.safe(root.resolve("snapshots")))) {
      List<UUID> ids = new ArrayList<>();
      for (Path p : files.toList()) {
        String name = p.getFileName().toString();
        if (name.startsWith(".publish-") && name.endsWith(".tmp")) continue;
        if (!name.matches("[0-9a-f-]{36}\\.manifest"))
          throw new IOException("Unexpected snapshot object");
        ids.add(UUID.fromString(name.substring(0, 36)));
      }
      ids.sort(null);
      return ids;
    }
  }

  public void close() throws IOException {
    try {
      channel.close();
    } finally {
      Arrays.fill(master, (byte) 0);
      Arrays.fill(idKey, (byte) 0);
    }
  }
}
