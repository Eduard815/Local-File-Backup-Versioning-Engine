package dev.localvault.app;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
class ApiErrors {
  @ExceptionHandler(ResponseStatusException.class)
  ResponseEntity<?> status(ResponseStatusException e) {
    return ResponseEntity.status(e.getStatusCode())
        .body(
            Map.of(
                "error", Objects.requireNonNullElse(e.getReason(), e.getStatusCode().toString())));
  }

  @ExceptionHandler(IOException.class)
  ResponseEntity<?> io(IOException e) {
    return ResponseEntity.unprocessableEntity().body(Map.of("error", safe(e)));
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ResponseEntity<?> invalid() {
    return ResponseEntity.badRequest().body(Map.of("error", "Invalid request"));
  }

  private String safe(IOException e) {
    if (e instanceof FileSystemException
        || e instanceof com.fasterxml.jackson.core.JacksonException)
      return "Filesystem or vault format error";
    String s = e.getMessage();
    return s != null && s.matches("[A-Za-z0-9 ,–-]{1,100}") ? s : "Vault operation failed";
  }
}
