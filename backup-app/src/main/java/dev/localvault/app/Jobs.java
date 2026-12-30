package dev.localvault.app;

import dev.localvault.core.*;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class Jobs {
  final Catalog cat;
  final Plans plans;
  final Verification verification;
  final Path data;
  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private UUID active;
  private Engine.Progress progress;
  private Vault vault;
  private final Map<String, Approval> approvals = new HashMap<>();

  record Approval(Instant expires, UUID plan, UUID partial, Maintenance.Preview preview) {}

  Jobs(Catalog cat, Plans plans, Verification verification, @Value("${vault.data}") String dir)
      throws IOException {
    this.cat = cat;
    this.plans = plans;
    this.verification = verification;
    data = PathsV1.safe(Path.of(dir));
  }

  static ResponseStatusException conflict(String reason) {
    return new ResponseStatusException(HttpStatus.CONFLICT, reason);
  }

  synchronized Vault unlocked() {
    if (vault == null) throw conflict("Unlock the vault");
    return vault;
  }

  synchronized boolean isOpen() {
    return vault != null;
  }

  synchronized void idle() {
    if (active != null) throw conflict("A job is active");
  }

  synchronized void open(Path p, char[] pass, boolean init, Chunker profile) throws IOException {
    idle();
    if (vault != null) throw conflict("Lock the current vault first");
    PathsV1.disjoint(data, p);
    for (Plan plan : plans.findAll()) PathsV1.disjoint(Path.of(plan.root), p);
    if (init && cat.setting("vault_id") != null) throw conflict("This catalog already has a vault");
    Vault next = init ? Vault.init(p, pass, profile) : Vault.open(p, pass);
    try {
      String known = cat.setting("vault_id");
      if (known != null && !known.equals(next.id().toString()))
        throw conflict("Use a separate application data directory for a different vault");
      cat.rebuild(next);
      cat.setting("vault_id", next.id().toString());
      cat.setting("vault_path", next.root.toString());
      cat.audit(init ? "VAULT_INIT" : "VAULT_OPEN", next.id().toString());
      vault = next;
    } catch (Throwable e) {
      next.close();
      throw e;
    }
  }

  synchronized void lock() throws IOException {
    idle();
    if (vault != null) {
      vault.close();
      vault = null;
    }
    approvals.clear();
    cat.audit("LOCK", "local");
  }

  synchronized Map<String, Object> state() {
    var s = new LinkedHashMap<String, Object>();
    s.put("open", vault != null);
    s.put("path", cat.setting("vault_path"));
    s.put("active", active);
    s.put("workers", workers());
    s.put(
        "missed",
        cat.count(
            "select count(*) from backup_plan where enabled=true and due_at<=current_timestamp"));
    return s;
  }

  int workers() {
    var w = cat.setting("workers");
    return w == null ? 2 : Integer.parseInt(w);
  }

  List<Path> forbidden() {
    var roots = new ArrayList<Path>();
    roots.add(data);
    plans.findAll().forEach(p -> roots.add(Path.of(p.root)));
    return roots;
  }

  interface Work {
    String run(Vault v, UUID job, Engine.Progress p) throws Exception;
  }

  synchronized UUID start(
      String kind, UUID plan, UUID snapshot, String key, String payload, Work work) {
    Vault v = unlocked();
    String digest;
    try {
      digest =
          HexFormat.of()
              .formatHex(
                  java.security.MessageDigest.getInstance("SHA-256")
                      .digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    if (key != null) {
      if (key.isBlank() || key.length() > 128)
        throw new IllegalArgumentException("Invalid idempotency key");
      var previous =
          cat.rows("select id,payload_digest from job where kind=? and idem=?", kind, key);
      if (!previous.isEmpty()) {
        if (!digest.equals(previous.getFirst().get("payload_digest")))
          throw conflict("Key already used for a different request");
        return (UUID) previous.getFirst().get("id");
      }
    }
    idle();
    UUID id = UUID.randomUUID();
    var pr = new Engine.Progress();
    cat.db.update(
        "insert into job(id,kind,plan_id,snapshot_id,state,phase,idem,payload_digest)"
            + " values(?,?,?,?,'QUEUED','QUEUED',?,?)",
        id,
        kind,
        plan,
        snapshot,
        key,
        digest);
    cat.audit(kind + "_QUEUED", id.toString());
    active = id;
    progress = pr;
    executor.submit(
        () -> {
          String state = "FAILED", error = null;
          try {
            cat.db.update("update job set state='RUNNING',version=version+1 where id=?", id);
            pr.phase = kind;
            state = work.run(v, id, pr);
          } catch (Exception e) {
            state = pr.cancelled.get() ? "CANCELLED" : "FAILED";
            error = errorCode(e);
            if ("BACKUP".equals(kind))
              try {
                if (Files.isRegularFile(v.manifestPath(snapshot))) state = "RECOVERING";
              } catch (IOException ignored) {
              }
          } finally {
            synchronized (this) {
              try {
                cat.db.update(
                    "update job set"
                        + " state=?,phase=?,updated_at=current_timestamp,counters=?,error_code=?,version=version+1"
                        + " where id=?",
                    state,
                    state,
                    Catalog.json(counters(pr)),
                    error,
                    id);
                cat.audit(kind + "_" + state, id.toString());
                cat.db.update("delete from stage_entry where job_id=?", id);
              } finally {
                active = null;
                progress = null;
              }
            }
          }
        });
    return id;
  }

  static String errorCode(Exception error) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      String message = Objects.toString(cause.getMessage(), "").toLowerCase(Locale.ROOT);
      if (message.contains("space") || message.contains("disk full")) return "DISK_FULL";
      if (cause instanceof AccessDeniedException) return "ACCESS_DENIED";
      if (cause instanceof AtomicMoveNotSupportedException) return "ATOMIC_MOVE_UNAVAILABLE";
    }
    return error instanceof IOException ? "IO_OR_INTEGRITY_ERROR" : "OPERATION_FAILED";
  }

  static Map<String, Long> counters(Engine.Progress p) {
    return Map.of(
        "read",
        p.read.get(),
        "reused",
        p.reused.get(),
        "newBlocks",
        p.written.get(),
        "files",
        p.files.get(),
        "excluded",
        p.excluded.get());
  }

  synchronized Map<String, Object> job(UUID id) {
    var rows = cat.rows("select * from job where id=?", id);
    if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    var row = rows.getFirst();
    if (id.equals(active)) {
      row.put("phase", progress.phase);
      row.put("live", counters(progress));
    }
    return row;
  }

  synchronized void cancel(UUID id) {
    if (!id.equals(active)) throw conflict("Job already finished");
    progress.cancelled.set(true);
    cat.audit("CANCEL", id.toString());
  }

  synchronized UUID backup(UUID id, String key) {
    var plan =
        plans.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    UUID snap = UUID.randomUUID();
    return start(
        "BACKUP",
        id,
        snap,
        key,
        id + "/" + plan.version,
        (v, j, p) -> {
          List<String> rules =
              Arrays.asList(Manifest.JSON.readValue(plan.rulesJson, String[].class));
          p.committing =
              () ->
                  cat.db.update(
                      "update job set"
                          + " state='COMMITTING',phase='COMMITTING',updated_at=current_timestamp,version=version+1"
                          + " where id=?",
                      j);
          Engine.backup(
              v,
              new Engine.Request(snap, id, plan.label, Path.of(plan.root), rules, workers(), j),
              cat.stage(j),
              p);
          var snapshot = v.readForIndex(snap);
          cat.index(snapshot, false, "UNCHECKED");
          return snapshot.manifest().errors().isEmpty() ? "SUCCEEDED" : "PARTIAL";
        });
  }

  synchronized Maintenance.Policy policy(UUID plan, UUID partial) {
    if (partial != null)
      return new Maintenance.Policy(
          plan,
          1,
          false,
          new HashSet<>(
              cat.db.queryForList("select id from snapshot_index where pinned=true", UUID.class)),
          partial);
    if (plan == null) return null;
    Plan p =
        plans.findById(plan).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    return new Maintenance.Policy(
        plan,
        p.keepLast,
        p.calendarKeep,
        new HashSet<>(
            cat.db.queryForList("select id from snapshot_index where pinned=true", UUID.class)));
  }

  record PreviewResponse(String token, Maintenance.Preview preview) {}

  synchronized PreviewResponse preview(UUID plan) throws IOException {
    idle();
    return preview(plan, null);
  }

  synchronized PreviewResponse preview(UUID plan, UUID partial) throws IOException {
    idle();
    if (partial != null) plan = unlocked().read(partial).header().planId();
    var result = Maintenance.inspect(unlocked(), policy(plan, partial), cat.gcMarks());
    String token = UUID.randomUUID().toString();
    approvals.entrySet().removeIf(e -> e.getValue().expires.isBefore(Instant.now()));
    approvals.put(token, new Approval(Instant.now().plusSeconds(600), plan, partial, result));
    return new PreviewResponse(token, result);
  }

  synchronized void apply(String token, boolean gc) throws IOException {
    idle();
    var v = unlocked();
    var a = approvals.remove(token);
    if (a == null || a.expires.isBefore(Instant.now()) || (a.plan == null) != gc)
      throw conflict("Invalid or expired confirmation");
    cat.audit(gc ? "PRUNE_STARTED" : "FORGET_STARTED", a.preview.digest());
    try {
      Maintenance.apply(v, policy(a.plan, a.partial), a.preview, cat.gcMarks());
    } finally {
      cat.rebuild(v);
    }
    cat.audit(gc ? "PRUNE" : "FORGET", a.preview.digest());
  }

  @PreDestroy
  void stop() throws Exception {
    synchronized (this) {
      if (progress != null) progress.cancelled.set(true);
    }
    executor.shutdown();
    if (executor.awaitTermination(60, TimeUnit.SECONDS) && vault != null) vault.close();
  }
}
