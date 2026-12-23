package dev.localvault.app;

import dev.localvault.core.Engine;
import dev.localvault.core.Manifest;
import dev.localvault.core.Vault;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Browse only the authenticated catalog. Recovery and restore always use the source manifest. */
final class SnapshotBrowser {
  private final Catalog catalog;

  SnapshotBrowser(Catalog catalog) {
    this.catalog = catalog;
  }

  record Page<T>(List<T> items, String next) {}

  private void check(Vault vault, UUID id) throws IOException {
    if (!Files.exists(vault.manifestPath(id), LinkOption.NOFOLLOW_LINKS))
      throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    var digests =
        catalog.db.queryForList(
            "select manifest_hash from snapshot_index where id=? and health<>'UNREADABLE'",
            String.class,
            id);
    if (digests.isEmpty() || !vault.manifestDigest(id).equals(digests.getFirst()))
      throw new IOException("Snapshot index requires rebuild");
  }

  private static byte[] after(String cursor, int limit) {
    if (limit < 1 || limit > 100 || cursor.length() > 22000)
      throw new IllegalArgumentException("Invalid page");
    return Base64.getUrlDecoder().decode(cursor);
  }

  private static <T> Page<T> page(List<T> rows, int limit, Function<T, String> path) {
    if (rows.size() <= limit) return new Page<>(rows, null);
    String last = path.apply(rows.get(limit - 1));
    return new Page<>(
        List.copyOf(rows.subList(0, limit)),
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(last.getBytes(StandardCharsets.UTF_8)));
  }

  private List<Manifest.Entry> readPage(
      UUID id, byte[] key, int count, String prefix, boolean includeChunks) throws IOException {
    String fields =
        "relative_path,kind,size_bytes,modified_at,sha256" + (includeChunks ? ",chunks_json" : "");
    String filter = prefix.isEmpty() ? "" : " and locate(?,relative_path)=1";
    Object[] args =
        prefix.isEmpty() ? new Object[] {id, key, count} : new Object[] {id, key, prefix, count};
    try {
      return catalog.db.query(
          "select "
              + fields
              + " from entry_index where snapshot_id=? and path_key>?"
              + filter
              + " order by path_key limit ?",
          (rs, n) -> {
            String raw = includeChunks ? rs.getString(6) : null;
            try {
              List<Manifest.Ref> refs =
                  raw == null
                      ? List.of()
                      : Arrays.asList(Manifest.JSON.readValue(raw, Manifest.Ref[].class));
              return new Manifest.Entry(
                  rs.getString(1),
                  rs.getString(2),
                  rs.getLong(3),
                  rs.getLong(4),
                  rs.getString(5),
                  refs);
            } catch (IOException e) {
              throw new UncheckedIOException(e);
            }
          },
          args);
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
  }

  Page<Manifest.Entry> entries(Vault v, UUID id, String cursor, int limit, String prefix)
      throws IOException {
    byte[] key = after(cursor, limit);
    check(v, id);
    return page(readPage(id, key, limit + 1, prefix, true), limit, Manifest.Entry::relativePath);
  }

  List<Manifest.Issue> errors(Vault v, UUID id) throws IOException {
    check(v, id);
    return catalog.db.query(
        "select relative_path,reason_code,safe_message from issue_index where snapshot_id=? order"
            + " by ordinal_no",
        (rs, n) -> new Manifest.Issue(rs.getString(1), rs.getString(2), rs.getString(3)),
        id);
  }

  private Predicate<String> unknown(UUID id) {
    Set<String> missing =
        new HashSet<>(
            catalog.db.queryForList(
                "select relative_path from issue_index where snapshot_id=?", String.class, id));
    return path -> {
      if (missing.isEmpty()) return false;
      if (missing.contains("") || missing.contains(path)) return true;
      for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1))
        if (missing.contains(path.substring(0, slash))) return true;
      return false;
    };
  }

  Page<Engine.Change> diff(Vault v, UUID from, UUID to, String cursor, int limit)
      throws IOException {
    byte[] key = after(cursor, limit);
    check(v, from);
    check(v, to);
    var rows =
        Engine.diffPage(
            readPage(from, key, limit + 1, "", false),
            readPage(to, key, limit + 1, "", false),
            unknown(from),
            unknown(to),
            limit + 1);
    return page(rows, limit, Engine.Change::path);
  }
}
