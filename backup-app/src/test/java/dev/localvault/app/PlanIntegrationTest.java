package dev.localvault.app;

import static org.junit.jupiter.api.Assertions.*;

import dev.localvault.app.PlanService.PlanBody;
import dev.localvault.core.Chunker;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlanIntegrationTest {
  @TempDir static Path temp;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("vault.data", () -> temp.resolve("catalog").toString());
  }

  @Autowired Jobs jobs;
  @Autowired PlanController controller;
  @Autowired Plans plans;
  private Path source;

  @BeforeEach
  void openFixture() throws IOException {
    source = Files.createTempDirectory(temp, "source-");
    Path vault = temp.resolve("vault");
    boolean create = Files.notExists(vault);
    if (create) Files.createDirectory(vault);
    jobs.open(vault, "test-fixture-only".toCharArray(), create, Chunker.CDC);
  }

  @AfterEach
  void closeFixture() throws IOException {
    plans.deleteAll();
    jobs.lock();
  }

  private PlanBody plan(String label, Path path, Long version) {
    return new PlanBody(label, path.toString(), List.of(), 0, 5, false, false, version);
  }

  @Test
  void staleEditCannotOverwriteNewerPlan() throws IOException {
    var id = controller.create(plan("First", source, null)).id();
    var original = plans.findById(id).orElseThrow().version;
    controller.edit(id, plan("Second", source, original));
    var conflict =
        assertThrows(
            ResponseStatusException.class,
            () -> controller.edit(id, plan("Stale", source, original)));
    assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
    assertEquals("Second", plans.findById(id).orElseThrow().label);
  }

  @Test
  void nestedSourcesAreRejectedWithoutChangingTheCatalog() throws IOException {
    controller.create(plan("Root", source, null));
    var child = Files.createDirectory(source.resolve("child"));
    assertThrows(IOException.class, () -> controller.create(plan("Child", child, null)));
    assertEquals(1, plans.count());
  }
}
