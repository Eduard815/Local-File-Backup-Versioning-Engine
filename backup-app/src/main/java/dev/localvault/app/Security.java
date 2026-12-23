package dev.localvault.app;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;

@Configuration
@RestController
class Security {
  private byte[] code;
  private final Map<String, Deque<Instant>> attempts = new HashMap<>();

  Security() {
    rotate();
  }

  @Bean
  HttpSessionListener sessionExpiry() {
    return new HttpSessionListener() {
      @Override
      public void sessionDestroyed(HttpSessionEvent event) {
        if (Boolean.TRUE.equals(event.getSession().getAttribute("vault.login"))) rotate();
      }
    };
  }

  private synchronized void rotate() {
    byte[] secret = new byte[18];
    new SecureRandom().nextBytes(secret);
    code = Base64.getUrlEncoder().withoutPadding().encode(secret);
    System.out.println(
        "Local Vault bootstrap code: " + new String(code, StandardCharsets.US_ASCII));
  }

  synchronized void attempt(String kind) {
    var history = attempts.computeIfAbsent(kind, k -> new ArrayDeque<>());
    Instant now = Instant.now();
    while (!history.isEmpty() && history.peek().isBefore(now.minusSeconds(60))) history.remove();
    if (history.size() >= 8)
      throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Try again in one minute");
    history.add(now);
  }

  @Bean
  SecurityFilterChain chain(HttpSecurity http) throws Exception {
    http.authorizeHttpRequests(
            a ->
                a.requestMatchers(
                        "/",
                        "/index.html",
                        "/assets/**",
                        "/favicon.ico",
                        "/api/v1/session",
                        "/api/v1/login",
                        "/error")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .requestCache(c -> c.disable())
        .formLogin(c -> c.disable())
        .httpBasic(c -> c.disable())
        .logout(c -> c.disable())
        .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> res.sendError(401)))
        .headers(
            h ->
                h.contentSecurityPolicy(
                    c ->
                        c.policyDirectives(
                            "default-src 'self'; script-src 'self'; style-src 'self'"
                                + " 'unsafe-inline'; connect-src 'self'; img-src 'self' data:;"
                                + " frame-ancestors 'none'; base-uri 'none'")))
        .addFilterBefore(
            new OncePerRequestFilter() {
              protected void doFilterInternal(
                  HttpServletRequest r, HttpServletResponse s, FilterChain chain)
                  throws IOException, ServletException {
                String host = r.getHeader("Host"), origin = r.getHeader("Origin");
                String expected =
                    "127.0.0.1" + (r.getLocalPort() == 80 ? "" : ":" + r.getLocalPort());
                if (!expected.equals(host)
                    || (origin != null && !origin.equals("http://" + expected))
                    || !"127.0.0.1".equals(r.getRemoteAddr())) {
                  s.sendError(403);
                  return;
                }
                if (r.getContentLengthLong() > 65536) {
                  s.sendError(413);
                  return;
                }
                chain.doFilter(r, s);
              }
            },
            UsernamePasswordAuthenticationFilter.class);
    return http.build();
  }

  @GetMapping("/api/v1/session")
  Object session(CsrfToken csrf, java.security.Principal principal) {
    return Map.of("csrf", csrf.getToken(), "authenticated", principal != null);
  }

  record Login(String code) {}

  @PostMapping("/api/v1/login")
  synchronized Object login(@RequestBody Login body, HttpServletRequest r, HttpServletResponse s) {
    attempt("login");
    if (code == null
        || body.code == null
        || !MessageDigest.isEqual(code, body.code.getBytes(StandardCharsets.UTF_8)))
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    Arrays.fill(code, (byte) 0);
    code = null;
    if (r.getSession(false) != null) r.changeSessionId();
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(
        UsernamePasswordAuthenticationToken.authenticated(
            "local-user", null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    new HttpSessionSecurityContextRepository().saveContext(context, r, s);
    r.getSession().setAttribute("vault.login", true);
    return Map.of("authenticated", true);
  }

  @PostMapping("/api/v1/logout")
  void logout(HttpServletRequest r) {
    r.getSession().invalidate();
  }
}
