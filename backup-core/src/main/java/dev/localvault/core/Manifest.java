package dev.localvault.core;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.time.Instant;
import java.util.*;

public record Manifest(Header header, List<Entry> entries, List<Issue> errors, Footer footer) {
  public static final ObjectMapper JSON = new ObjectMapper();

  static {
    JSON.getFactory()
        .setStreamReadConstraints(
            StreamReadConstraints.builder().maxNestingDepth(12).maxStringLength(8192).build());
  }

  public static final Comparator<String> ORDER =
      (a, b) -> Arrays.compareUnsigned(Crypto.utf(a), Crypto.utf(b));

  public record Header(
      int formatVersion,
      UUID vaultId,
      UUID snapshotId,
      UUID planId,
      String createdAt,
      String sourceLabel,
      String sourceRootHint,
      String scanStart,
      String scanEnd,
      String completeness,
      String chunkerVersion,
      List<String> exclusionRules,
      Map<String, Integer> errorSummary) {
    Header withErrors(List<Issue> issues) {
      return new Header(
          formatVersion,
          vaultId,
          snapshotId,
          planId,
          createdAt,
          sourceLabel,
          sourceRootHint,
          scanStart,
          scanEnd,
          completeness,
          chunkerVersion,
          exclusionRules,
          summarize(issues));
    }
  }

  public static Map<String, Integer> summarize(List<Issue> issues) {
    var counts = new TreeMap<String, Integer>();
    for (Issue issue : issues) counts.merge(issue.reasonCode(), 1, Integer::sum);
    return Collections.unmodifiableMap(counts);
  }

  public record Ref(String id, int length) {}

  public record Entry(
      String relativePath,
      String kind,
      long sizeBytes,
      long modifiedAt,
      String fileSha256,
      List<Ref> chunks) {
    public boolean file() {
      return "FILE".equals(kind);
    }
  }

  public record Issue(String relativePath, String reasonCode, String safeMessage) {}

  public record Footer(long fileCount, long directoryCount, long logicalBytes) {}

  public static Footer totals(List<Entry> entries) {
    long files = 0, bytes = 0;
    for (var e : entries)
      if (e.file()) {
        files++;
        bytes = Math.addExact(bytes, e.sizeBytes);
      }
    return new Footer(files, entries.size() - files, bytes);
  }

  void validate(UUID vault, UUID id) throws IOException {
    if (header == null
        || !id.equals(header.snapshotId)
        || !vault.equals(header.vaultId)
        || header.formatVersion != 1
        || header.planId == null
        || !summarize(errors).equals(header.errorSummary)
        || !Objects.equals(header.completeness, errors.isEmpty() ? "COMPLETE" : "PARTIAL")
        || entries.size() + errors.size() > 100000
        || !totals(entries).equals(footer)) throw new IOException("Invalid manifest metadata");
    Instant.parse(header.createdAt);
    String previous = null;
    Set<String> dirs = new HashSet<>();
    for (var e : entries) {
      String p = e.relativePath;
      PathsV1.relative(p);
      if (previous != null && ORDER.compare(previous, p) >= 0)
        throw new IOException("Invalid entry order");
      int sep = p.lastIndexOf('/');
      if (sep >= 0 && !dirs.contains(p.substring(0, sep)))
        throw new IOException("Missing parent directory");
      previous = p;
      if (!e.file() && !"DIR".equals(e.kind)) throw new IOException("Invalid entry type");
      long length = 0;
      for (var ref : e.chunks) {
        if (!ref.id.matches("[0-9a-f]{64}") || ref.length < 1 || ref.length > Chunker.MAX)
          throw new IOException("Invalid chunk reference");
        length += ref.length;
      }
      if (length != e.sizeBytes
          || (e.file()
              ? e.fileSha256 == null || !e.fileSha256.matches("[0-9a-f]{64}")
              : length != 0 || e.fileSha256 != null))
        throw new IOException("Invalid entry metadata");
      if (!e.file()) dirs.add(p);
    }
  }

  private static void line(ByteArrayOutputStream out, String type, Object value)
      throws IOException {
    byte[] line = JSON.writeValueAsBytes(Map.of("type", type, "value", value));
    if ((long) out.size() + line.length + 1 > Crypto.MANIFEST_MAX || line.length > 8 << 20)
      throw new IOException("Manifest limit exceeded");
    out.write(line);
    out.write('\n');
  }

  byte[] encode() throws IOException {
    var out = new ByteArrayOutputStream();
    line(out, "header", header);
    for (var e : entries) line(out, "entry", e);
    for (var e : errors) line(out, "error", e);
    line(out, "footer", footer);
    return out.toByteArray();
  }

  static Manifest decode(byte[] plain, UUID vault, UUID id) throws IOException {
    try {
      Header header = null;
      boolean legacy = false;
      Footer footer = null;
      List<Entry> entries = new ArrayList<>();
      List<Issue> errors = new ArrayList<>();
      for (int start = 0, end = 0; end < plain.length; end++) {
        if (end - start > 8 << 20) throw new IOException("Line too long");
        if (plain[end] != '\n') {
          if (end == plain.length - 1) throw new IOException("Truncated manifest");
          continue;
        }
        JsonNode row = JSON.readTree(plain, start, end - start);
        start = end + 1;
        String type = row.path("type").asText();
        JsonNode v = row.required("value");
        if (footer != null || (header == null && !type.equals("header")))
          throw new IOException("Invalid manifest order");
        switch (type) {
          case "header" -> {
            if (header != null) throw new IOException("Repeated header");
            legacy = !v.has("errorSummary");
            header = JSON.treeToValue(v, Header.class);
          }
          case "entry" -> entries.add(JSON.treeToValue(v, Entry.class));
          case "error" -> errors.add(JSON.treeToValue(v, Issue.class));
          case "footer" -> footer = JSON.treeToValue(v, Footer.class);
          default -> throw new IOException("Unknown row");
        }
        if (entries.size() + errors.size() > 100000) throw new IOException("Entry limit exceeded");
      }
      // Early v1 manifests have no summary. Derive it only in memory after authentication.
      if (legacy && header != null) header = header.withErrors(errors);
      Manifest m = new Manifest(header, entries, errors, footer);
      m.validate(vault, id);
      return m;
    } catch (RuntimeException e) {
      throw new IOException("Invalid manifest", e);
    }
  }
}
