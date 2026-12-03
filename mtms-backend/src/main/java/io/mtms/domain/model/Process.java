package io.mtms.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;

/**
 * The milestones every sub-module of a project goes through, with dates.
 *
 * <p>Defined once per project by its admin ("Requirement done by SME", "CIQ generation done",
 * …) and present on every sub-module without anybody attaching them. Each sub-module records,
 * per stage, where it stands, when it is planned and when it was actually done — so lateness is
 * a fact on the record rather than a feeling.
 */
public final class Process {

  private Process() {}

  public enum Status {
    NOT_STARTED("not_started"),
    IN_PROGRESS("in_progress"),
    DONE("done"),
    /** Does not apply to this sub-module. Counts as finished, and is never late. */
    SKIPPED("skipped");

    private final String wire;

    Status(String wire) {
      this.wire = wire;
    }

    public String wire() {
      return wire;
    }

    public boolean isFinished() {
      return this == DONE || this == SKIPPED;
    }

    public static Status fromWire(String wire) {
      String value = wire == null ? "" : wire.trim().toLowerCase(Locale.ROOT);
      for (Status status : values()) {
        if (status.wire.equals(value)) {
          return status;
        }
      }
      throw new IllegalArgumentException("Unknown process status: " + wire);
    }
  }

  /**
   * @param roleId the team that marks this stage; null for anybody working on the sub-module.
   */
  public record Stage(
      UUID id,
      UUID projectId,
      String name,
      String description,
      UUID roleId,
      int orderIndex,
      Instant archivedAt,
      Instant createdAt) {

    public boolean isArchived() {
      return archivedAt != null;
    }

    public Stage edited(String newName, String newDescription, UUID newRoleId) {
      return new Stage(id, projectId, newName, newDescription, newRoleId, orderIndex, archivedAt, createdAt);
    }

    public Stage at(int newOrder) {
      return new Stage(id, projectId, name, description, roleId, newOrder, archivedAt, createdAt);
    }

    public Stage archived(Instant at) {
      return new Stage(id, projectId, name, description, roleId, orderIndex, at, createdAt);
    }
  }

  /** Where one sub-module stands on one stage. */
  public record Progress(
      UUID id,
      UUID projectId,
      UUID subModuleId,
      UUID stageId,
      Status status,
      LocalDate plannedDate,
      LocalDate doneDate,
      String doneBy,
      String note,
      String updatedBy,
      Instant updatedAt) {

    public static Progress blank(UUID projectId, UUID subModuleId, UUID stageId) {
      return new Progress(
          UUID.randomUUID(), projectId, subModuleId, stageId, Status.NOT_STARTED, null, null, null,
          "", null, null);
    }

    public Progress with(
        Status nextStatus, LocalDate nextPlanned, LocalDate nextDone, String nextDoneBy,
        String nextNote, String by, Instant at) {
      return new Progress(
          id, projectId, subModuleId, stageId, nextStatus, nextPlanned, nextDone, nextDoneBy,
          nextNote, by, at);
    }

    /** Days late: done after the plan, or still open past it. Zero when on time or unplanned. */
    public long daysLate(LocalDate today) {
      if (plannedDate == null || status == Status.SKIPPED) {
        return 0;
      }
      LocalDate measured = status == Status.DONE && doneDate != null ? doneDate : today;
      if (status != Status.DONE && !today.isAfter(plannedDate)) {
        return 0;
      }
      return Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(plannedDate, measured));
    }
  }
}
