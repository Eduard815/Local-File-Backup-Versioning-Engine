package dev.localvault.core;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

import com.sun.jna.platform.win32.Kernel32;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

public final class PathsV1 {
  public static final boolean WINDOWS = File.separatorChar == '\\';

  private PathsV1() {}

  // Package-private seam for the forked crash harness. Never configurable from the application.
  static java.util.function.Consumer<String> checkpoint = point -> {};

  public static boolean link(Path p) throws IOException {
    if (WINDOWS) {
      int flags = Kernel32.INSTANCE.GetFileAttributes(p.toString());
      if (flags == -1) throw new IOException("Cannot inspect path attributes");
      return (flags & 0x400) != 0;
    }
    return Files.isSymbolicLink(p);
  }

  public static Path safe(Path raw) throws IOException {
    Path p = raw.toAbsolutePath().normalize();
    if (WINDOWS && p.toString().startsWith("\\\\"))
      throw new IOException("Network paths unsupported");
    Path step = p.getRoot();
    if (WINDOWS && Kernel32.INSTANCE.GetDriveType(step.toString()) == 4)
      throw new IOException("Mapped network volume rejected");
    for (Path name : p) {
      step = step.resolve(name);
      if (Files.notExists(step, NOFOLLOW_LINKS)) break;
      if (link(step)) throw new IOException("Link or reparse point rejected");
    }
    return p;
  }

  public static Path canonical(Path raw) throws IOException {
    Path p = safe(raw), existing = p;
    while (existing != null && Files.notExists(existing, NOFOLLOW_LINKS))
      existing = existing.getParent();
    if (existing == null) throw new IOException("Unknown local volume");
    return existing.toRealPath().resolve(existing.relativize(p));
  }

  public static void disjoint(Path a, Path b) throws IOException {
    a = canonical(a);
    b = canonical(b);
    if (a.startsWith(b) || b.startsWith(a)) throw new IOException("Overlapping directories");
  }

  public static void relative(String p) throws IOException {
    if (p == null || p.isEmpty() || p.length() > 4096 || p.indexOf('\\') >= 0)
      throw new IOException("Unsafe relative path");
    for (String part : p.split("/", -1)) {
      if (part.isBlank()
          || part.endsWith(".")
          || part.endsWith(" ")
          || part.length() > 255
          || part.matches(".*[<>:\"|?*\\p{Cntrl}].*")
          || part.matches("(?i)(CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|(?:COM|LPT)[1-9¹²³])(?:\\..*)?"))
        throw new IOException("Unsafe path component");
    }
  }

  public static byte[] read(Path p, int max) throws IOException {
    safe(p);
    if (!Files.isRegularFile(p, NOFOLLOW_LINKS)) throw new IOException("Missing regular object");
    try (InputStream in = Files.newInputStream(p, NOFOLLOW_LINKS)) {
      long length = Files.size(p);
      if (length > max) throw new IOException("Object too large");
      byte[] data = in.readNBytes((int) length);
      if (data.length != length || in.read() != -1) throw new IOException("Object changed");
      return data;
    }
  }

  @FunctionalInterface
  interface Validator {
    void accept(Path p) throws IOException;
  }

  static void publish(Path dest, byte[] bytes, Validator validator) throws IOException {
    safe(dest);
    if (Files.exists(dest, NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(dest.toString());
    publishFrom(
        dest, bytes, validator, Files.createTempFile(dest.getParent(), ".publish-", ".tmp"));
  }

  static void publishFrom(Path dest, byte[] bytes, Validator validator, Path tmp)
      throws IOException {
    try {
      try (FileChannel channel = FileChannel.open(tmp, WRITE, NOFOLLOW_LINKS)) {
        var buffer = java.nio.ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) channel.write(buffer);
        channel.force(true);
      }
      checkpoint.accept(dest.getFileName() + ":temp");
      validator.accept(tmp);
      checkpoint.accept(dest.getFileName() + ":validated");
      if (Files.exists(safe(dest), NOFOLLOW_LINKS))
        throw new FileAlreadyExistsException(dest.toString());
      Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE);
      if (!tmp.getParent().equals(dest.getParent())) forceDir(tmp.getParent());
      checkpoint.accept(dest.getFileName() + ":renamed");
      forceDir(dest.getParent());
      checkpoint.accept(dest.getFileName() + ":directory");
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  static void forceDir(Path dir) {
    try (var fd = FileChannel.open(dir, READ)) {
      fd.force(true);
    } catch (IOException | UnsupportedOperationException ignored) {
      /* Platform best effort. */
    }
  }

  public static void removeStage(Path stage) throws IOException {
    safe(stage);
    Files.walkFileTree(
        stage,
        new SimpleFileVisitor<>() {
          public FileVisitResult preVisitDirectory(Path p, BasicFileAttributes a)
              throws IOException {
            if (link(p)) throw new IOException("Unexpected link in staging");
            return FileVisitResult.CONTINUE;
          }

          public FileVisitResult visitFile(Path p, BasicFileAttributes a) throws IOException {
            Files.delete(p);
            return FileVisitResult.CONTINUE;
          }

          public FileVisitResult postVisitDirectory(Path p, IOException failure)
              throws IOException {
            if (failure != null) throw failure;
            Files.delete(p);
            return FileVisitResult.CONTINUE;
          }
        });
  }
}
