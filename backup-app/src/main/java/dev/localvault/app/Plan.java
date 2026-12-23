package dev.localvault.app;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

@Entity
@Table(name = "backup_plan")
class Plan {
  @Id UUID id;
  String root, label;
  @Lob String rulesJson;
  int intervalMinutes, keepLast;
  boolean enabled, calendarKeep;
  Instant dueAt;
  @Version Long version;
}

interface Plans extends JpaRepository<Plan, UUID> {}
