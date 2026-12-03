package io.mtms.domain.model;

import io.mtms.domain.StatusVocabulary;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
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
   * @param columnKeys the deliverable columns this stage follows. Empty means it is marked by
   *     hand. Otherwise nobody marks it: it is in progress once any of those cells has moved and
   *     done once all the required ones are done, on whatever date the last one got there.
   * @param optionalKeys the followed columns that are not required for this stage: they move it
   *     to in progress, but it can be done without them. A subset of {@code columnKeys}.
   */
  public record Stage(
      UUID id,
      UUID projectId,
      String name,
      String description,
      UUID roleId,
      int orderIndex,
      Instant archivedAt,
      Instant createdAt,
      List<String> columnKeys,
      List<String> optionalKeys) {

    public Stage {
      columnKeys = columnKeys == null ? List.of() : List.copyOf(columnKeys);
      List<String> followed = columnKeys;
      optionalKeys =
          optionalKeys == null ? List.of() : optionalKeys.stream().filter(followed::contains).toList();
    }

    public Stage(
        UUID id, UUID projectId, String name, String description, UUID roleId, int orderIndex,
        Instant archivedAt, Instant createdAt) {
      this(id, projectId, name, description, roleId, orderIndex, archivedAt, createdAt, List.of(), List.of());
    }

    public boolean isArchived() {
      return archivedAt != null;
    }

    public Stage edited(String newName, String newDescription, UUID newRoleId) {
      return new Stage(
          id, projectId, newName, newDescription, newRoleId, orderIndex, archivedAt, createdAt, columnKeys, optionalKeys);
    }

    public Stage at(int newOrder) {
      return new Stage(
          id, projectId, name, description, roleId, newOrder, archivedAt, createdAt, columnKeys, optionalKeys);
    }

    public Stage archived(Instant at) {
      return new Stage(
          id, projectId, name, description, roleId, orderIndex, at, createdAt, columnKeys, optionalKeys);
    }

    public Stage following(List<String> keys, List<String> optional) {
      return new Stage(
          id, projectId, name, description, roleId, orderIndex, archivedAt, createdAt, keys, optional);
    }

    /** Whether a followed column must be done (or not required) for the stage to be done. */
    public boolean requires(String key) {
      return !optionalKeys.contains(key);
    }

    /** The keys this stage follows that are still live columns; empty means marked by hand. */
    public List<String> trackedKeys(java.util.Set<String> liveColumnKeys) {
      return columnKeys.stream().filter(liveColumnKeys::contains).toList();
    }
  }

  /** What a tracked stage's cells say: its status, and when and by whom it got done. */
  public record Tracked(Status status, LocalDate doneDate, String doneBy) {}

  /**
   * Reads a tracked stage off its cells — every cell it follows, on the sub-module or on each of
   * its sub-activities.
   *
   * <p>Done once every required cell is done or marked not required (when every followed column
   * is optional, they all count as required — otherwise the stage could never finish); in
   * progress once any cell has moved off not-started (a lab load on a stage that follows lab,
   * preprod and prod, say); otherwise not started. The done date is the day the last cell got
   * there — the moment the stage was actually finished.
   */
  public static Tracked track(List<Modules.Cell> required, List<Modules.Cell> optional, ZoneId zone) {
    List<Modules.Cell> needed = required == null || required.isEmpty() ? optional : required;
    List<Modules.Cell> all = new java.util.ArrayList<>();
    if (required != null) {
      all.addAll(required);
    }
    if (optional != null) {
      all.addAll(optional);
    }
    if (needed == null || needed.isEmpty()) {
      return new Tracked(Status.NOT_STARTED, null, null);
    }
    if (needed.stream().allMatch(cell -> StatusVocabulary.isSettled(cell.status()))) {
      Modules.Cell last =
          needed.stream()
              .filter(cell -> cell.changedAt() != null)
              .max(Comparator.comparing(Modules.Cell::changedAt))
              .orElse(null);
      return new Tracked(
          Status.DONE,
          last == null ? null : LocalDate.ofInstant(last.changedAt(), zone),
          last == null ? null : last.changedBy());
    }
    boolean moved =
        all.stream()
            .map(cell -> StatusVocabulary.toneOf(cell.status()))
            .anyMatch(tone -> tone == StatusVocabulary.Tone.DONE || tone == StatusVocabulary.Tone.PART);
    return new Tracked(moved ? Status.IN_PROGRESS : Status.NOT_STARTED, null, null);
  }

  /** Every followed cell required. */
  public static Tracked track(List<Modules.Cell> cells, ZoneId zone) {
    return track(cells, List.of(), zone);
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

    /**
     * This row with a tracked stage's status laid over it. Planned date and note stay as they
     * were set by hand; a stage marked skipped stays skipped, because "this does not apply here"
     * is a decision no cell can make.
     */
    public Progress tracked(Tracked from) {
      if (status == Status.SKIPPED) {
        return this;
      }
      return new Progress(
          id, projectId, subModuleId, stageId, from.status(), plannedDate, from.doneDate(),
          from.doneBy(), note, updatedBy, updatedAt);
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
