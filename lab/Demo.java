import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Random;

/** Run with java lab/Demo.java. All output goes into a fresh temporary directory. */
public class Demo {
  public static void main(String[] args) throws Exception {
    Path root = Files.createTempDirectory("vault-demo-").toAbsolutePath();
    Path source = Files.createDirectory(root.resolve("source"));
    Path vault = Files.createDirectory(root.resolve("vault"));
    Files.createDirectory(source.resolve("empty"));
    Files.createFile(source.resolve("zero"));
    Path report = Files.writeString(source.resolve("report.txt"), "First revision\n".repeat(256));
    Files.copy(report, source.resolve("copy.txt"));
    Files.writeString(source.resolve("notes-Δ.txt"), "Sample lab report\n");
    byte[] binary = new byte[1024 * 1024];
    new Random(20261210L).nextBytes(binary);
    Files.write(source.resolve("data.bin"), binary);
    writeChecksums(source, root.resolve("SHA256SUMS"));
    System.out.println("VAULT_DATA  " + root.resolve("catalog"));
    System.out.println("Vault       " + vault);
    System.out.println("Source      " + source);
    System.out.println("Edit after first backup  " + report);
    System.out.println("Restore to  " + root.resolve("restored"));
    System.out.println("Checksums   " + root.resolve("SHA256SUMS"));
  }

  private static void writeChecksums(Path source, Path output) throws Exception {
    var lines = new ArrayList<String>();
    var sha = MessageDigest.getInstance("SHA-256");
    try (var files = Files.list(source)) {
      for (Path path : files.filter(Files::isRegularFile).sorted().toList()) {
        String hash = HexFormat.of().formatHex(sha.digest(Files.readAllBytes(path)));
        lines.add(hash + "  " + path.getFileName());
      }
    }
    Files.write(output, lines);
  }
}
