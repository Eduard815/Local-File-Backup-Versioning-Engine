package dev.localvault.core;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Runs independently of the Spring context and its catalog. */
public final class Recovery {
  public static void run(String[] args) throws Exception {
    if (args.length < 2 || !Set.of("import", "check", "restore").contains(args[0]))
      throw new IllegalArgumentException(
          "Usage: import VAULT | check VAULT | restore VAULT SNAPSHOT NEW_DEST [PATH ...]");
    Console console = System.console();
    if (console == null) throw new IOException("Use an interactive console");
    try (var v = Vault.open(Path.of(args[1]), console.readPassword("Vault password: "))) {
      if (args[0].equals("restore")) {
        if (args.length < 4) throw new IOException("Missing snapshot or destination");
        var m = v.read(UUID.fromString(args[2]));
        var warnings =
            Engine.restore(
                v,
                m,
                Arrays.asList(args).subList(4, args.length),
                Path.of(args[3]),
                List.of(),
                new Engine.Progress());
        System.out.printf("Restored. Timestamp warnings: %d%n", warnings.size());
      } else {
        for (var id : v.list()) {
          var m = v.read(id);
          if (args[0].equals("check")) Engine.verify(v, m, () -> {});
          System.out.printf(
              "%s %s %s %d bytes%n",
              id, m.header().createdAt(), m.header().completeness(), m.footer().logicalBytes());
        }
      }
    }
  }
}
