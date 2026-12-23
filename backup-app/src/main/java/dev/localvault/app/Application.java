package dev.localvault.app;

import dev.localvault.core.Recovery;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(
    exclude =
        org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration
            .class)
@EnableScheduling
public class Application {
  @org.springframework.context.event.EventListener
  void ready(org.springframework.boot.web.context.WebServerInitializedEvent event) {
    System.out.printf("%nLocal Vault UI: http://127.0.0.1:%d/%n%n", event.getWebServer().getPort());
  }

  public static void main(String[] args) throws Exception {
    if (args.length > 0 && java.util.Set.of("import", "check", "restore").contains(args[0]))
      Recovery.run(args);
    else SpringApplication.run(Application.class, args);
  }
}
