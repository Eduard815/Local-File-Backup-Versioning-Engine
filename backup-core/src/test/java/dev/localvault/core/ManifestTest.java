package dev.localvault.core;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

class ManifestTest {
  @TempDir Path temp;

  private Manifest fixture(UUID vault, List<Manifest.Entry> entries, List<Manifest.Issue> errors) {
    String now = Instant.now().toString();
    var header =
        new Manifest.Header(
            1,
            vault,
            UUID.randomUUID(),
            UUID.randomUUID(),
            now,
            "fixture",
            temp.resolve("source").toString(),
            now,
            now,
            errors.isEmpty() ? "COMPLETE" : "PARTIAL",
            "CDC-1",
            List.of(),
            Manifest.summarize(errors));
    return new Manifest(header, entries, errors, Manifest.totals(entries));
  }

  @Test
  void legacySummaryIsDerivedAndExplicitSummaryIsChecked() throws Exception {
    UUID vault = UUID.randomUUID();
    var m =
        fixture(
            vault,
            List.of(),
            List.of(
                new Manifest.Issue("a", "OMITTED", "Skipped"),
                new Manifest.Issue("b", "OMITTED", "Skipped"),
                new Manifest.Issue("c", "DENIED", "Denied")));
    UUID id = m.header().snapshotId();
    var text = new String(m.encode(), StandardCharsets.UTF_8);
    int end = text.indexOf('\n');
    var row = Manifest.JSON.readTree(text.substring(0, end));
    var value = (ObjectNode) row.get("value");
    assertEquals(Map.of("OMITTED", 2, "DENIED", 1), m.header().errorSummary());
    assertEquals(2, value.required("errorSummary").required("OMITTED").asInt());
    value.remove("errorSummary");
    byte[] legacy = (row.toString() + text.substring(end)).getBytes(StandardCharsets.UTF_8);
    assertEquals(m, Manifest.decode(legacy, vault, id));
    value.putNull("errorSummary");
    assertThrows(
        IOException.class,
        () ->
            Manifest.decode(
                (row.toString() + text.substring(end)).getBytes(StandardCharsets.UTF_8),
                vault,
                id));
    value.putObject("errorSummary").put("OMITTED", 1);
    assertThrows(
        IOException.class,
        () ->
            Manifest.decode(
                (row.toString() + text.substring(end)).getBytes(StandardCharsets.UTF_8),
                vault,
                id));
  }

  @Test
  void onlyEncryptedCandidateIsStagedForItsJob() throws Exception {
    Path repo = Files.createDirectory(temp.resolve("vault"));
    try (var v = Vault.init(repo, EngineTest.password(), Chunker.CDC)) {
      var m = fixture(v.id(), List.of(), List.of());
      UUID id = m.header().snapshotId(), job = UUID.randomUUID();
      Path dir = repo.resolve("staging").resolve(job.toString());
      Path candidate = dir.resolve(id + ".manifest.tmp");
      var previous = PathsV1.checkpoint;
      try {
        PathsV1.checkpoint =
            point -> {
              if (point.equals(id + ".manifest:temp")) {
                try {
                  assertFalse(Files.exists(v.manifestPath(id)));
                  assertFalse(
                      Files.readString(candidate, StandardCharsets.ISO_8859_1)
                          .contains("sourceRootHint"));
                  assertEquals(m, v.readManifest(candidate, id));
                } catch (IOException e) {
                  throw new UncheckedIOException(e);
                }
                throw new java.util.concurrent.CancellationException();
              }
            };
        assertThrows(
            java.util.concurrent.CancellationException.class, () -> v.commit(m, () -> {}, job));
      } finally {
        PathsV1.checkpoint = previous;
      }
      assertFalse(Files.exists(dir));
      assertTrue(v.list().isEmpty());
      v.commit(m, () -> {}, job);
      assertFalse(Files.exists(dir));
      byte[] before = Files.readAllBytes(v.manifestPath(id));
      assertThrows(FileAlreadyExistsException.class, () -> v.commit(m, () -> {}, job));
      assertArrayEquals(before, Files.readAllBytes(v.manifestPath(id)));
      assertEquals(m, v.read(id));
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  void windowsCaseCollisionFailsBeforeCreatingDestination() throws Exception {
    try (var v =
        Vault.init(
            Files.createDirectory(temp.resolve("vault")), EngineTest.password(), Chunker.CDC)) {
      var entries =
          List.of(
              new Manifest.Entry("Report", "DIR", 0, 0, null, List.of()),
              new Manifest.Entry("report", "DIR", 0, 0, null, List.of()));
      var m = fixture(v.id(), entries, List.of());
      v.commit(m, () -> {});
      var restored = v.read(m.header().snapshotId());
      Path dest = temp.resolve("restore");
      var error =
          assertThrows(
              IOException.class,
              () -> Engine.restore(v, restored, List.of(), dest, List.of(), new Engine.Progress()));
      assertEquals("Destination name collision", error.getMessage());
      assertFalse(Files.exists(dest));
      Engine.restore(v, restored, List.of("Report"), dest, List.of(), new Engine.Progress());
      assertTrue(Files.isDirectory(dest.resolve("Report")));
    }
  }
}
